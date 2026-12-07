package scp1875.analysis

import chess.FenPosition
import chess.Position
import chess.fen
import chess.readStandardPgn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable

@Serializable
data class ClassificationThresholds(
    val excellent: Int = 15,
    val inaccuracy: Int = 80,
    val mistake: Int = 160,
    val blunder: Int = 300,
    val minimumDepth: Int = 8,
) {
    init { require(excellent >= 0 && excellent < inaccuracy && inaccuracy < mistake &&
        mistake < blunder && blunder <= 1000 && minimumDepth in 1..128) }
}

@Serializable
data class AnalysisProfile(
    val limit: SearchLimit,
    val multiPv: Int = 3,
    val configuration: EngineConfiguration = EngineConfiguration(),
    val thresholds: ClassificationThresholds = ClassificationThresholds(),
    val timeoutMillis: Long = 120_000,
) {
    init {
        require(limit != SearchLimit.Infinite) { "Game review requires a finite search limit." }
        require(multiPv in 1..16 && timeoutMillis in 1..900_000)
    }

    companion object {
        val Quick = AnalysisProfile(SearchLimit.Depth(10), 2)
        val Standard = AnalysisProfile(SearchLimit.Depth(16))
        val Deep = AnalysisProfile(SearchLimit.Depth(22), 4)
    }
}

@Serializable
enum class MoveClassification {
    FORCED, BEST, EXCELLENT, GOOD, INACCURACY, MISTAKE, BLUNDER, MISSED_OPPORTUNITY, UNASSESSED,
}

@Serializable
data class MoveAssessment(
    val classification: MoveClassification,
    val centipawnLoss: Int? = null,
    val normalizedLoss: Int? = null,
    val explanation: String,
)

@Serializable
data class GameAnalysisRequest(val pgn: String, val gameIndex: Int = 0, val profile: AnalysisProfile = AnalysisProfile.Standard) {
    init { require(pgn.length in 1..2_000_000 && gameIndex >= 0) }
}

@Serializable
data class ReviewedPly(
    val ply: Int,
    val fenBefore: String,
    val fenAfter: String,
    val played: AnalysedMove,
    val analysis: PositionAnalysisResult,
    val playedLine: PrincipalVariation?,
    val assessment: MoveAssessment,
    val phase: GamePhase,
    val positionFacts: List<PositionFact>,
    val alternatives: List<PositionFact>,
)

@Serializable
data class GameAnalysisResult(
    val request: GameAnalysisRequest,
    val tags: Map<String, String>,
    val initialFen: String,
    val result: String,
    val mainLine: List<AnalysedMove>,
    val engine: EngineCapabilities,
    val plies: List<ReviewedPly>,
    val opening: OpeningMatch? = null,
    val apiVersion: Int = ANALYSIS_API_VERSION,
    val perspective: String = "white",
) {
    val complete get() = plies.size == mainLine.size
}

class ChessAnalysis(private val backend: AnalysisBackend) {
    suspend fun analysePosition(request: PositionAnalysisRequest): PositionAnalysisResult = backend.analysePosition(request)

    /** Publishes each completed ply. Save the latest snapshot to resume after cancellation. */
    suspend fun analyseGame(
        request: GameAnalysisRequest,
        resume: GameAnalysisResult? = null,
        onProgress: suspend (GameAnalysisResult) -> Unit = {},
    ): GameAnalysisResult {
        val game = withContext(Dispatchers.Default) { readStandardPgn(request.pgn).getOrNull(request.gameIndex) }
            ?: throw IllegalArgumentException("PGN game index is out of range.")
        require(game.moves.size <= 2000) { "Game review supports up to 2000 plies." }
        val engine = backend.capabilities()
        val initial = analysisFen(game.initial.fen())
        val allMoves = game.moves.map { it.toString() }
        val mainLine = withContext(Dispatchers.Default) { initial.position.variation(allMoves) }
        val opening = withContext(Dispatchers.Default) { if (initial.fen() == Position().fen(0)) findOpening(mainLine) else null }
        val positions = game.moves.runningFold(initial.position, Position::play)
        var fullmove = initial.fullmove
        val fens = positions.map { position ->
            FenPosition(position, fullmove).fen().also { if (!position.white) fullmove++ }
        }
        if (resume != null) {
            require(resume.apiVersion == ANALYSIS_API_VERSION && resume.request == request &&
                resume.engine == engine && resume.mainLine == mainLine &&
                resume.plies.size <= mainLine.size &&
                resume.plies.withIndex().all { (i, ply) ->
                    ply.ply == i + 1 && ply.played == mainLine[i] && ply.fenBefore == fens[i] && ply.fenAfter == fens[i + 1]
                }) { "The saved analysis does not match this game, engine, or profile." }
        }
        val reviewed = resume?.plies.orEmpty().toMutableList()
        if (reviewed.size < game.moves.size) backend.newGame()
        fun snapshot() = GameAnalysisResult(request, game.tags, initial.fen(), game.result,
            mainLine, engine, reviewed.toList(), opening)
        for (index in reviewed.size until game.moves.size) {
            currentCoroutineContext().ensureActive()
            val before = positions[index]
            val played = mainLine[index]
            val profile = request.profile
            val input = PositionAnalysisRequest(fens[index], profile.limit, profile.multiPv, profile.configuration,
                history = PositionHistory(initial.fen(), allMoves.subList(0, index)), timeoutMillis = profile.timeoutMillis)
            val result = backend.analysePosition(input)
            if (result.stopped) throw CancellationException("Game review stopped.")
            val best = result.variations.firstOrNull()
            var playedLine = result.variations.firstOrNull { it.moves.firstOrNull() == played &&
                it.depth == best?.depth && it.evaluation.bound == ScoreBound.EXACT }
            if (playedLine == null && best != null && before.legalMoves().size > 1) {
                val restricted = backend.analysePosition(input.copy(multiPv = 1, searchMoves = listOf(played.uci)))
                if (restricted.stopped) throw CancellationException("Game review stopped.")
                playedLine = restricted.variations.firstOrNull { it.moves.firstOrNull() == played }
            }
            val assessment = assessMove(before.white, before.legalMoves().size, result.bestMove, played,
                best, playedLine, profile.thresholds)
            val next = positions[index + 1]
            val (playedFacts, alternatives) = withContext(Dispatchers.Default) {
                val alternatives = result.bestMove?.takeIf { it != played }?.let {
                    val move = before.legalUci(it.uci)
                    moveFacts(before, move, before.play(move), best?.evaluation)
                }.orEmpty()
                moveFacts(before, game.moves[index], next, playedLine?.evaluation) to alternatives
            }
            reviewed += ReviewedPly(index + 1, fens[index], fens[index + 1], played, result, playedLine,
                assessment, gamePhase(next, initial.fullmove + index / 2),
                playedFacts, alternatives)
            onProgress(snapshot())
        }
        return snapshot()
    }
}
