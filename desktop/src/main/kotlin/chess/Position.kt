package chess

internal const val START = "rnbqkbnrpppppppp................................PPPPPPPPRNBQKBNR"

internal data class Move(val from: Int, val to: Int, val promotion: Char = '.') {
    override fun toString() = square(from) + square(to) + if (promotion == '.') "" else promotion.toString()
}

internal fun square(index: Int) = "${'a' + index % 8}${8 - index / 8}"

internal data class Position(
    val board: String = START,
    val white: Boolean = true,
    val castles: String = "KQkq",
    val ep: Int = -1,
    val halfmoves: Int = 0,
) {
    private fun own(piece: Char, side: Boolean = white) = piece != '.' && piece.isUpperCase() == side

    private fun targets(from: Int, directions: List<Pair<Int, Int>>, sliding: Boolean): Sequence<Int> = sequence {
        for ((dx, dy) in directions) {
            var x = from % 8 + dx
            var y = from / 8 + dy
            while (x in 0..7 && y in 0..7) {
                val to = y * 8 + x
                yield(to)
                if (!sliding || board[to] != '.') break
                x += dx
                y += dy
            }
        }
    }

    private fun attacked(to: Int, byWhite: Boolean): Boolean {
        fun has(from: Int, kinds: String) = own(board[from], byWhite) && board[from].lowercaseChar() in kinds
        val pawnRow = to / 8 + if (byWhite) 1 else -1
        return targets(to, KNIGHT, false).any { has(it, "n") } ||
            targets(to, ALL, false).any { has(it, "k") } ||
            targets(to, DIAGONAL, true).any { has(it, "bq") } ||
            targets(to, STRAIGHT, true).any { has(it, "rq") } ||
            (pawnRow in 0..7 && listOf(to % 8 - 1, to % 8 + 1).any { it in 0..7 && has(pawnRow * 8 + it, "p") })
    }

    fun inCheck(side: Boolean = white) = attacked(board.indexOf(if (side) 'K' else 'k'), !side)

    fun legalMoves(): List<Move> = pseudoLegalMoves().filterNot { play(it).inCheck(white) }

    internal fun pseudoLegalMoves(): List<Move> = buildList {
        for (from in board.indices) {
            val piece = board[from]
            if (!own(piece)) continue
            when (piece.lowercaseChar()) {
                'p' -> {
                    val step = if (white) -1 else 1
                    val row = from / 8 + step
                    val file = from % 8
                    fun addPawn(to: Int) {
                        if (row == 0 || row == 7) for (promotion in "qrbn") add(Move(from, to, promotion))
                        else add(Move(from, to))
                    }
                    val forward = row * 8 + file
                    if (board[forward] == '.') {
                        addPawn(forward)
                        if (from / 8 == (if (white) 6 else 1) && board[forward + step * 8] == '.') {
                            add(Move(from, forward + step * 8))
                        }
                    }
                    for (adjacent in listOf(file - 1, file + 1)) {
                        if (adjacent !in 0..7) continue
                        val to = row * 8 + adjacent
                        if (own(board[to], !white) || to == ep) addPawn(to)
                    }
                }
                else -> {
                    val kind = piece.lowercaseChar()
                    val directions = when (kind) {
                        'n' -> KNIGHT
                        'r' -> STRAIGHT
                        'b' -> DIAGONAL
                        else -> ALL
                    }
                    for (to in targets(from, directions, kind in "rbq")) {
                        if (!own(board[to])) add(Move(from, to))
                    }
                    val home = if (white) 60 else 4
                    val rook = if (white) 'R' else 'r'
                    if (kind == 'k' && from == home && !inCheck()) {
                        if ((if (white) 'K' else 'k') in castles && board[home + 3] == rook &&
                            board[home + 1] == '.' && board[home + 2] == '.' &&
                            !play(Move(home, home + 1)).inCheck(white)
                        ) add(Move(home, home + 2))
                        if ((if (white) 'Q' else 'q') in castles && board[home - 4] == rook &&
                            (1..3).all { board[home - it] == '.' } &&
                            !play(Move(home, home - 1)).inCheck(white)
                        ) add(Move(home, home - 2))
                    }
                }
            }
        }
    }

    fun play(move: Move): Position {
        val (from, to, promotion) = move
        val piece = board[from]
        val kind = piece.lowercaseChar()
        val next = board.toCharArray()
        next[from] = '.'
        next[to] = if (promotion == '.') piece else if (white) promotion.uppercaseChar() else promotion
        if (kind == 'p' && to == ep) next[from / 8 * 8 + to % 8] = '.'
        if (kind == 'k' && kotlin.math.abs(to - from) == 2) {
            val rookFrom = if (to > from) from + 3 else from - 4
            next[(from + to) / 2] = next[rookFrom]
            next[rookFrom] = '.'
        }
        val rights = castles.filterNot {
            when (it) {
                'K' -> from == 60 || from == 63 || to == 63
                'Q' -> from == 60 || from == 56 || to == 56
                'k' -> from == 4 || from == 7 || to == 7
                else -> from == 4 || from == 0 || to == 0
            }
        }
        return Position(
            next.concatToString(), !white, rights,
            if (kind == 'p' && kotlin.math.abs(from - to) == 16) (from + to) / 2 else -1,
            if (kind == 'p' || board[to] != '.') 0 else halfmoves + 1,
        )
    }

    fun key(): String {
        val effectiveEp = if (ep >= 0 && legalMoves().any {
            it.to == ep && board[it.from].lowercaseChar() == 'p'
        }) ep else -1
        return "$board|$white|$castles|$effectiveEp"
    }

    private fun insufficientMaterial(): Boolean {
        val others = board.indices.filter { board[it].lowercaseChar() !in ".k" }
        return others.isEmpty() ||
            (others.size == 1 && board[others.single()].lowercaseChar() in "bn") ||
            (others.all { board[it].lowercaseChar() == 'b' } &&
                others.map { (it / 8 + it % 8) % 2 }.distinct().size == 1)
    }

    fun result(history: List<Position>): String? = when {
        legalMoves().isEmpty() -> if (inCheck()) {
            if (white) "0-1 · Checkmate" else "1-0 · Checkmate"
        } else "½-½ · Stalemate"
        insufficientMaterial() -> "½-½ · Insufficient material"
        halfmoves >= 100 -> "½-½ · Fifty-move rule"
        history.count { it.key() == key() } >= 3 -> "½-½ · Threefold repetition"
        else -> null
    }
}

private val STRAIGHT = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)
private val DIAGONAL = listOf(1 to 1, 1 to -1, -1 to 1, -1 to -1)
private val ALL = STRAIGHT + DIAGONAL
private val KNIGHT = listOf(1 to 2, 2 to 1, -1 to 2, -2 to 1, 1 to -2, 2 to -1, -1 to -2, -2 to -1)
