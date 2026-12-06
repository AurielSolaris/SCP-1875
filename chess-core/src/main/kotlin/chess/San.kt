package chess

fun san(position: Position, move: Move, next: Position?, candidates: List<Move>? = null): String = buildString {
    val kind = position.board[move.from].uppercaseChar()
    val capture = position.board[move.to] != '.' || (kind == 'P' && move.to == position.ep)
    if (kind == 'K' && kotlin.math.abs(move.to - move.from) == 2) {
        append(if (move.to > move.from) "O-O" else "O-O-O")
    } else {
        if (kind == 'P') {
            if (capture) append(square(move.from).first())
        } else {
            append(kind)
            val alternatives = (candidates ?: position.legalMoves()).filter {
                it.to == move.to && it.from != move.from && position.board[it.from] == position.board[move.from]
            }
            if (alternatives.isNotEmpty()) {
                val from = square(move.from)
                if (alternatives.none { it.from % 8 == move.from % 8 }) append(from.first())
                else if (alternatives.none { it.from / 8 == move.from / 8 }) append(from.last())
                else append(from)
            }
        }
        if (capture) append('x')
        append(square(move.to))
        if (move.promotion != '.') append('=').append(move.promotion.uppercaseChar())
    }
    if (next != null && next.inCheck()) append(if (next.legalMoves().isEmpty()) '#' else '+')
}
