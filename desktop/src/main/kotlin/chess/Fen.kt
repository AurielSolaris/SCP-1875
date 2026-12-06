package chess

internal data class FenPosition(val position: Position, val fullmove: Int) {
    fun fen() = position.formatFen(fullmove)
}

internal fun Position.fen(ply: Int) = formatFen(ply / 2 + 1)

private val FEN_EMPTY_SQUARES = Regex("\\.+")
private fun Position.formatFen(fullmove: Int): String {
    val placement = board.chunked(8).joinToString("/") { row ->
        FEN_EMPTY_SQUARES.replace(row) { it.value.length.toString() }
    }
    val side = if (white) "w" else "b"
    val rights = castles.ifEmpty { "-" }
    val target = if (ep < 0) "-" else square(ep)
    return "$placement $side $rights $target $halfmoves $fullmove"
}

internal fun parseFen(fen: String): FenPosition {
    val fields = fen.trim().split(Regex("\\s+"))
    require(fields.size == 6) { "FEN must have six fields." }
    val ranks = fields[0].split('/')
    require(ranks.size == 8) { "FEN must contain eight ranks." }
    val board = ranks.map { rank ->
        buildString {
            for (char in rank) when (char) {
                in '1'..'8' -> append(".".repeat(char.digitToInt()))
                in "KQRBNPkqrbnp" -> append(char)
                else -> error("Invalid FEN piece.")
            }
        }.also { require(it.length == 8) { "Invalid FEN rank width." } }
    }.joinToString("")
    require(board.count { it == 'K' } == 1 && board.count { it == 'k' } == 1 &&
        (board.take(8) + board.takeLast(8)).none { it == 'p' || it == 'P' }) { "Invalid FEN piece placement." }
    val white = when (fields[1]) {
        "w" -> true
        "b" -> false
        else -> error("Invalid FEN side to move.")
    }
    val castles = fields[2].takeUnless { it == "-" }.orEmpty()
    require(castles.all { it in "KQkq" } && castles.toSet().size == castles.length) { "Invalid FEN castling rights." }
    val ep = if (fields[3] == "-") -1 else {
        val square = fields[3]
        require(square.length == 2 && square[0] in 'a'..'h' && square[1] == if (white) '6' else '3') {
            "Invalid FEN en passant target."
        }
        (8 - square[1].digitToInt()) * 8 + (square[0] - 'a')
    }
    val halfmoves = fields[4].toIntOrNull()
    val fullmove = fields[5].toIntOrNull()
    require(halfmoves != null && halfmoves >= 0 && fullmove != null && fullmove >= 1) { "Invalid FEN clocks." }
    require(('K' !in castles || (board[60] == 'K' && board[63] == 'R')) &&
        ('Q' !in castles || (board[60] == 'K' && board[56] == 'R')) &&
        ('k' !in castles || (board[4] == 'k' && board[7] == 'r')) &&
        ('q' !in castles || (board[4] == 'k' && board[0] == 'r'))) {
        "FEN castling rights require the king and rook on their home squares."
    }
    if (ep >= 0) require(board[ep] == '.' && board[ep + if (white) 8 else -8] == if (white) 'p' else 'P') {
        "FEN en passant target has no corresponding pawn."
    }
    val position = Position(board, white, "KQkq".filter { it in castles }, ep, halfmoves).also {
        require(!it.inCheck(!white)) { "The side that just moved cannot be in check." }
    }
    return FenPosition(position, fullmove)
}
