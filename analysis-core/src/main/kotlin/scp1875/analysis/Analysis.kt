package scp1875.analysis

import chess.FenPosition
import chess.Move
import chess.Position
import chess.parseFen
import chess.san
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

const val ANALYSIS_API_VERSION = 1

@Serializable
sealed interface Score {
    @Serializable @SerialName("centipawns")
    data class Centipawns(val white: Int) : Score {
        init { require(white in -1_000_000..1_000_000) }
    }

    /** UCI mate distance in moves. Zero records an already mated side. */
    @Serializable @SerialName("mate")
    data class Mate(val moves: Int, val whiteWins: Boolean) : Score {
        init { require(moves in 0..1_000_000) }
    }
}

@Serializable
enum class ScoreBound { EXACT, LOWER, UPPER }

@Serializable
data class Evaluation(val score: Score, val bound: ScoreBound = ScoreBound.EXACT)

@Serializable
sealed interface SearchLimit {
    @Serializable @SerialName("depth")
    data class Depth(val plies: Int) : SearchLimit {
        init { require(plies in 1..128) }
    }

    @Serializable @SerialName("time")
    data class Time(val millis: Long) : SearchLimit {
        init { require(millis in 1..600_000) }
    }

    @Serializable @SerialName("nodes")
    data class Nodes(val count: Long) : SearchLimit {
        init { require(count in 1..1_000_000_000) }
    }

    @Serializable @SerialName("infinite")
    data object Infinite : SearchLimit
}

@Serializable
data class EngineConfiguration(val threads: Int? = null, val hashMiB: Int? = null, val syzygyPath: String? = null) {
    init {
        require(threads == null || threads in 1..32)
        require(hashMiB == null || hashMiB in 1..2048)
        require(syzygyPath == null || (syzygyPath.isNotBlank() && syzygyPath.none(Char::isISOControl)))
    }
}

@Serializable
data class EngineOption(val name: String, val type: String, val defaultValue: String?, val minimum: Int?, val maximum: Int?)

@Serializable
data class EngineCapabilities(val name: String, val author: String? = null, val options: List<EngineOption> = emptyList(),
                              val executableSha256: String? = null)

@Serializable
data class PositionHistory(val startingFen: String, val moves: List<String>)

@Serializable
data class PositionAnalysisRequest(
    val fen: String,
    val limit: SearchLimit = SearchLimit.Depth(16),
    val multiPv: Int = 3,
    val configuration: EngineConfiguration = EngineConfiguration(),
    val searchMoves: List<String> = emptyList(),
    val history: PositionHistory? = null,
    val timeoutMillis: Long = 120_000,
) {
    init {
        require(multiPv in 1..16)
        require(timeoutMillis in 1..900_000)
    }

    /** Validates FEN, legal root moves and any supplied repetition history. */
    fun validate(): FenPosition {
        val target = analysisFen(fen)
        require(searchMoves.size <= 256 && searchMoves.distinct().size == searchMoves.size)
        searchMoves.forEach(target.position::legalUci)
        if (history != null) {
            require(history.moves.size <= 2000)
            val start = analysisFen(history.startingFen)
            var board = start.position
            var number = start.fullmove
            for (move in history.moves) {
                if (!board.white) number = Math.incrementExact(number)
                board = board.play(board.legalUci(move))
            }
            require(FenPosition(board, number) == target) { "The move history does not reach the requested FEN." }
        }
        return target
    }
}

@Serializable
data class AnalysedMove(val uci: String, val san: String)

@Serializable
data class PrincipalVariation(
    val rank: Int,
    val moves: List<AnalysedMove>,
    val evaluation: Evaluation,
    val depth: Int?,
    val selectiveDepth: Int? = null,
    val nodes: Long? = null,
    val nodesPerSecond: Long? = null,
    val timeMillis: Long? = null,
    val tablebaseHits: Long? = null,
)

@Serializable
enum class TerminalPosition { CHECKMATE, STALEMATE, INSUFFICIENT_MATERIAL }

@Serializable
data class PositionAnalysisResult(
    val fen: String,
    val engine: EngineCapabilities,
    val bestMove: AnalysedMove?,
    val variations: List<PrincipalVariation>,
    val elapsedMillis: Long,
    val effectiveMultiPv: Int,
    val terminal: TerminalPosition? = null,
    val terminalEvaluation: Evaluation? = null,
    val stopped: Boolean = false,
    val limit: SearchLimit? = null,
    val configuration: EngineConfiguration = EngineConfiguration(),
) {
    val evaluation get() = terminalEvaluation ?: variations.firstOrNull()?.evaluation
}

interface AnalysisBackend : AutoCloseable {
    suspend fun capabilities(): EngineCapabilities
    suspend fun newGame() {}
    suspend fun analysePosition(request: PositionAnalysisRequest): PositionAnalysisResult
    suspend fun stopAnalysis()
    override fun close()
}

/** Returns a canonical standard-chess position suitable for sending to an external engine. */
fun analysisFen(fen: String): FenPosition {
    require(fen.length <= 256 && fen.none(Char::isISOControl)) { "Expected a single line of FEN." }
    val parsed = try {
        parseFen(fen)
    } catch (e: IllegalStateException) {
        throw IllegalArgumentException(e.message ?: "Invalid FEN.", e)
    }
    val board = parsed.position.board
    for (white in listOf(true, false)) {
        val pieces = board.filter { it != '.' && it.isUpperCase() == white }.lowercase()
        require(pieces.length <= 16 && pieces.count { it == 'p' } <= 8) { "Too many pieces for one side." }
    }
    val pos = parsed.position
    if (pos.ep >= 0) {
        val origin = pos.ep + if (pos.white) -8 else 8
        require(pos.board[origin] == '.' && pos.halfmoves == 0) { "Inconsistent en passant metadata." }
    }
    require(pos.halfmoves <= 100_000 && parsed.fullmove <= 100_000) { "FEN clocks exceed the supported range." }
    return parsed
}

fun Position.legalUci(uci: String): Move =
    legalMoves().firstOrNull { it.toString() == uci } ?: throw IllegalArgumentException("Illegal UCI move: $uci.")

fun Position.variation(uciMoves: List<String>): List<AnalysedMove> = buildList {
    var position = this@variation
    for (uci in uciMoves) {
        val move = position.legalUci(uci)
        val next = position.play(move)
        add(AnalysedMove(uci, san(position, move, next)))
        position = next
    }
}
