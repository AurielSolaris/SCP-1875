package chess

internal interface RuleSet {
    fun candidates(position: Position): List<Move>
    fun validate(position: Position, move: Move): Violation?
    fun apply(position: Position, move: Move): Position
    fun outcome(history: List<Position>): String?
}

internal enum class Violation(val label: String) {
    OUT_OF_BOUNDS("Outside the board"),
    INVALID_SOURCE("Select a piece of the side to move"),
    OWN_PIECE("Destination occupied by a friendly piece"),
    KING_CAPTURE("The king cannot be captured"),
    KING_SAFETY("Move leaves the king in check"),
    PIECE_GEOMETRY("Piece cannot move in that direction or distance"),
    PIECE_MOVEMENT("Path or special-move rule prevents this move"),
}

internal object StandardRules : RuleSet {
    override fun candidates(position: Position) = position.legalMoves()

    override fun validate(position: Position, move: Move): Violation? {
        if (move.from !in position.board.indices || move.to !in position.board.indices) {
            return Violation.OUT_OF_BOUNDS
        }
        val piece = position.board[move.from]
        val target = position.board[move.to]
        if (piece == '.' || piece.isUpperCase() != position.white) return Violation.INVALID_SOURCE
        if (target != '.' && target.isUpperCase() == position.white) return Violation.OWN_PIECE
        if (target.lowercaseChar() == 'k') return Violation.KING_CAPTURE
        if (move !in position.pseudoLegalMoves()) {
            return if (matchesGeometry(piece, move)) Violation.PIECE_MOVEMENT else Violation.PIECE_GEOMETRY
        }
        return if (position.play(move).inCheck(position.white)) Violation.KING_SAFETY else null
    }

    private fun matchesGeometry(piece: Char, move: Move): Boolean {
        val dx = kotlin.math.abs(move.to % 8 - move.from % 8)
        val signedY = move.to / 8 - move.from / 8
        val dy = kotlin.math.abs(signedY)
        val diagonal = dx == dy
        val straight = dx == 0 || dy == 0
        return when (piece.lowercaseChar()) {
            'p' -> {
                val advance = if (piece.isUpperCase()) -signedY else signedY
                (advance == 1 && dx <= 1) || (advance == 2 && dx == 0)
            }
            'n' -> dx * dy == 2
            'b' -> diagonal
            'r' -> straight
            'q' -> diagonal || straight
            else -> (dx <= 1 && dy <= 1) || (dx == 2 && dy == 0)
        }
    }

    override fun apply(position: Position, move: Move) = position.play(move)

    override fun outcome(history: List<Position>) = history.last().result(history)
}

internal fun Position.fen(ply: Int): String {
    val placement = board.chunked(8).joinToString("/") { row ->
        "\\.+".toRegex().replace(row) { it.value.length.toString() }
    }
    val side = if (white) "w" else "b"
    val rights = castles.ifEmpty { "-" }
    val target = if (ep < 0) "-" else square(ep)
    return "$placement $side $rights $target $halfmoves ${ply / 2 + 1}"
}

internal enum class Review(val label: String) {
    UNREVIEWED("Unreviewed"), MISTAKE("Accidental move"), MISCLICK("Misclick"), EXPERIMENT("Experiment"),
}

internal data class MoveAttempt(
    val id: Long,
    val gameId: Long,
    val ply: Int,
    val source: String,
    val beforeFen: String,
    val piece: Char,
    val move: Move,
    val violation: Violation?,
    val review: Review,
) {
    val anomalyEligible get() = violation == Violation.PIECE_GEOMETRY && review == Review.MISTAKE
}

internal data class RecordedAttempt(val attempt: MoveAttempt, val game: Game)
