package chess

internal enum class MoveHint { MOVE, CAPTURE, CASTLE }

internal fun moveHints(position: Position, legalMoves: List<Move>, selected: Int?): Map<Int, MoveHint> =
    legalMoves.asSequence().filter { it.from == selected }.associate { move ->
        move.to to when {
            castleRookSquare(position, move) != null -> MoveHint.CASTLE
            position.capturedPiece(move) != '.' -> MoveHint.CAPTURE
            else -> MoveHint.MOVE
        }
    }

internal fun castleFromRookClick(position: Position, legalMoves: List<Move>, selected: Int?, clicked: Int): Move? =
    legalMoves.firstOrNull { it.from == selected && castleRookSquare(position, it) == clicked }

private fun castleRookSquare(position: Position, move: Move): Int? {
    if (position.board[move.from].lowercaseChar() != 'k') return null
    return when (move.to - move.from) {
        2 -> move.from + 3
        -2 -> move.from - 4
        else -> null
    }
}
