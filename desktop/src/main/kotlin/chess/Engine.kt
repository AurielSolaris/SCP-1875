package chess

import kotlin.math.abs

internal enum class Difficulty(val label: String, val depth: Int, val moveTimeMs: Int, val uciSkill: Int) {
    EASY("Easy", 1, 150, 2),
    STANDARD("Standard", 3, 800, 10),
    HARD("Hard", 4, 2000, 20),
}

internal class Training(games: TrainingGames, onImportedProgress: (Int) -> Unit = {}) : MovePreference {
    constructor(games: List<Game>, datasetUsername: String = "") :
        this(trainingGames(games, TrainingSettings(datasetUsername = datasetUsername)).limitedBy(TrainingSettings()))

    private data class ImportedSide(val white: String, val black: String, val moves: List<Move>, val side: Boolean)

    val model = MoveModel()
    var samples = 0
        private set
    var importedSamples = 0
        private set
    var humanSamples = 0
        private set
    val referenceSamples get() = samples - importedSamples - humanSamples

    init {
        val importedSides = mutableSetOf<ImportedSide>()
        fun includeImportedSide(game: Game, white: Boolean): Boolean {
            val whiteName = normalizedUsername(if (game.humanWhite) game.humanSource else game.opponent)
            val blackName = normalizedUsername(if (game.humanWhite) game.opponent else game.humanSource)
            val player = if (white) whiteName else blackName
            // The default pool omits our own engine's moves when a replay is re-imported.
            if (game.datasetUsername.isEmpty() && player == normalizedUsername(CUSTOM)) return false
            return (game.datasetUsername.isEmpty() || game.datasetUsername == player) &&
                importedSides.add(ImportedSide(whiteName, blackName, game.moves, white))
        }

        games.imported.forEachIndexed { index, game ->
            importedSamples += learn(game, includeImportedSide(game, true), includeImportedSide(game, false))
            onImportedProgress(index + 1)
        }
        for (game in games.human) {
            humanSamples += learn(game, game.humanWhite, !game.humanWhite)
        }
        for (game in games.reference) {
            learn(game, !game.humanWhite, game.humanWhite)
        }
    }

    private fun learn(game: Game, whiteMoves: Boolean, blackMoves: Boolean): Int {
        if (Thread.currentThread().isInterrupted) throw InterruptedException("Training stopped")
        if (!whiteMoves && !blackMoves) return 0
        var learned = 0
        var position = Position()
        for (move in game.moves) {
            if (if (position.white) whiteMoves else blackMoves) {
                model.observe(position, move)
                learned++
            }
            position = position.play(move)
        }
        samples += learned
        return learned
    }

    override fun bonus(position: Position, move: Move, key: String) = model.bonus(position, move, key)
}

internal object ChessEngine {
    private const val MATE = 100_000
    private val values = mapOf('p' to 100, 'n' to 320, 'b' to 335, 'r' to 500, 'q' to 900)

    fun choose(position: Position, depth: Int, training: MovePreference? = null, rules: RuleSet = StandardRules,
               shouldStop: () -> Boolean = { false }): Move =
        chooseAmong(position, rules.candidates(position), depth, training, rules, shouldStop)

    fun chooseAmong(position: Position, candidates: List<Move>, depth: Int, training: MovePreference?,
                    rules: RuleSet = StandardRules, shouldStop: () -> Boolean): Move {
        require(depth > 0) { "Search depth must be positive." }
        require(candidates.isNotEmpty()) { "Position has no legal move to search." }
        val key = if (training == null) "" else position.key()
        val orderedMoves = ordered(position, candidates)
        var bestMove = orderedMoves.first()
        var bestScore = -MATE
        for (move in orderedMoves) {
            // A trained root bonus can change the ordering independently of the search score.
            val alpha = if (training == null) bestScore else -MATE
            val score = -search(rules.apply(position, move), depth - 1, -MATE, -alpha, 1, rules, shouldStop)
            val adjusted = if (abs(score) > MATE / 2) score else score + (training?.bonus(position, move, key) ?: 0)
            if (adjusted > bestScore) {
                bestMove = move
                bestScore = adjusted
            }
        }
        return bestMove
    }

    private fun search(position: Position, depth: Int, alpha: Int, beta: Int, ply: Int, rules: RuleSet,
                       shouldStop: () -> Boolean): Int {
        if (shouldStop()) throw InterruptedException("Search stopped")
        if (depth == 0) {
            val hasMove = if (rules === StandardRules) position.hasLegalMove() else rules.candidates(position).isNotEmpty()
            if (!hasMove) return if (position.inCheck()) -MATE + ply else 0
            return if (position.halfmoves >= 100 || position.insufficientMaterial()) 0 else evaluate(position)
        }
        val moves = rules.candidates(position)
        if (moves.isEmpty()) return if (position.inCheck()) -MATE + ply else 0
        if (position.halfmoves >= 100 || position.insufficientMaterial()) return 0
        var best = -MATE
        for (move in ordered(position, moves)) {
            best = maxOf(best, -search(rules.apply(position, move), depth - 1, -beta, -maxOf(alpha, best), ply + 1, rules, shouldStop))
            if (best >= beta) break
        }
        return best
    }

    private fun ordered(position: Position, moves: List<Move>) = moves.sortedByDescending { move ->
        (values[position.capturedPiece(move).lowercaseChar()] ?: 0) * 10 +
            (values[move.promotion] ?: 0) - (values[position.board[move.from].lowercaseChar()] ?: 0)
    }

    private fun evaluate(position: Position): Int {
        var score = 0
        for ((index, piece) in position.board.withIndex()) {
            if (piece == '.') continue
            val side = piece.isUpperCase()
            val rank = if (side) 7 - index / 8 else index / 8
            val center = 14 - abs(2 * (index % 8) - 7) - abs(2 * rank - 7)
            val kind = piece.lowercaseChar()
            val activity = when (kind) {
                'p' -> rank * 7 + center * 2
                'n', 'b' -> center * 6
                'r' -> rank * 2
                'k' -> if (rank == 0 && index % 8 in listOf(1, 2, 6)) 24 else -center * 2
                else -> center
            }
            val value = (values[kind] ?: 0) + activity
            score += if (side == position.white) value else -value
        }
        return score
    }
}
