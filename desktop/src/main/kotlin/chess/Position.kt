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
        val knight = if (byWhite) 'N' else 'n'
        val king = if (byWhite) 'K' else 'k'
        val bishop = if (byWhite) 'B' else 'b'
        val rook = if (byWhite) 'R' else 'r'
        val queen = if (byWhite) 'Q' else 'q'
        val pawn = if (byWhite) 'P' else 'p'
        val file = to % 8
        val pawnRow = to / 8 + if (byWhite) 1 else -1
        if (pawnRow in 0..7 && (file > 0 && board[pawnRow * 8 + file - 1] == pawn ||
                file < 7 && board[pawnRow * 8 + file + 1] == pawn)) return true
        for (from in KNIGHT_ATTACKS[to]) if (board[from] == knight) return true
        for (rayIndex in ATTACK_RAYS[to].indices) {
            val ray = ATTACK_RAYS[to][rayIndex]
            val slider = if (rayIndex < STRAIGHT.size) rook else bishop
            for (offset in ray.indices) {
                val piece = board[ray[offset]]
                if (piece == '.') continue
                if (piece == slider || piece == queen || (offset == 0 && piece == king)) return true
                break
            }
        }
        return false
    }

    fun inCheck(side: Boolean = white) = attacked(board.indexOf(if (side) 'K' else 'k'), !side)

    fun legalMoves(): List<Move> = pseudoLegalMoves().filterNot { play(it).inCheck(white) }

    fun hasLegalMove(): Boolean = pseudoLegalMoves().any { !play(it).inCheck(white) }

    private fun isEnPassant(from: Int, to: Int): Boolean =
        to == ep && board[to] == '.' &&
            board[from / 8 * 8 + to % 8] == if (white) 'p' else 'P'

    fun capturedPiece(move: Move): Char =
        if (board[move.from].lowercaseChar() == 'p' && isEnPassant(move.from, move.to)) {
            board[move.from / 8 * 8 + move.to % 8]
        } else board[move.to]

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
                        if (board[to].lowercaseChar() != 'k' && (own(board[to], !white) || isEnPassant(from, to))) addPawn(to)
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
                        if (!own(board[to]) && board[to].lowercaseChar() != 'k') add(Move(from, to))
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
        if (kind == 'p' && isEnPassant(from, to)) next[from / 8 * 8 + to % 8] = '.'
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

    // Algebraic game identity. Keep this encoding compatible with version 1 move models.
    fun key(): String {
        val effectiveEp = if (hasLegalEnPassant()) ep else -1
        return "$board|$white|$castles|$effectiveEp"
    }

    private fun hasLegalEnPassant(): Boolean {
        if (ep !in board.indices || ep / 8 != (if (white) 2 else 5)) return false
        val file = ep % 8
        val fromRow = ep / 8 + if (white) 1 else -1
        val pawn = if (white) 'P' else 'p'
        for (fromFile in maxOf(0, file - 1)..minOf(7, file + 1)) {
            if (fromFile == file) continue
            val from = fromRow * 8 + fromFile
            if (board[from] == pawn && isEnPassant(from, ep) && !play(Move(from, ep)).inCheck(white)) return true
        }
        return false
    }

    fun insufficientMaterial(): Boolean {
        var minorCount = 0
        var knight = false
        var bishopSquareColor = -1
        for (index in board.indices) {
            when (board[index].lowercaseChar()) {
                '.', 'k' -> continue
                'n' -> {
                    if (minorCount > 0) return false
                    knight = true
                }
                'b' -> {
                    val color = (index / 8 + index % 8) % 2
                    if (knight || (bishopSquareColor >= 0 && bishopSquareColor != color)) return false
                    bishopSquareColor = color
                }
                else -> return false
            }
            minorCount++
        }
        return true
    }

    private fun threefold(history: List<Position>): Boolean {
        val current = key()
        var occurrences = 0
        for (previous in history.asReversed()) {
            if (previous.white == white && previous.key() == current && ++occurrences == 3) return true
        }
        return false
    }

    fun result(history: List<Position>): String? = when {
        !hasLegalMove() -> if (inCheck()) {
            if (white) "0-1 · Checkmate" else "1-0 · Checkmate"
        } else "½-½ · Stalemate"
        insufficientMaterial() -> "½-½ · Insufficient material"
        halfmoves >= 100 -> "½-½ · Fifty-move rule"
        threefold(history) -> "½-½ · Threefold repetition"
        else -> null
    }
}

private val STRAIGHT = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)
private val DIAGONAL = listOf(1 to 1, 1 to -1, -1 to 1, -1 to -1)
private val ALL = STRAIGHT + DIAGONAL
private val KNIGHT = listOf(1 to 2, 2 to 1, -1 to 2, -2 to 1, 1 to -2, 2 to -1, -1 to -2, -2 to -1)


private val KNIGHT_ATTACKS = Array(64) { square ->
    KNIGHT.mapNotNull { (dx, dy) ->
        val file = square % 8 + dx
        val rank = square / 8 + dy
        if (file in 0..7 && rank in 0..7) rank * 8 + file else null
    }.toIntArray()
}

private val ATTACK_RAYS = Array(64) { square ->
    ALL.map { (dx, dy) ->
        (1..7).mapNotNull { distance ->
            val file = square % 8 + dx * distance
            val rank = square / 8 + dy * distance
            if (file in 0..7 && rank in 0..7) rank * 8 + file else null
        }.toIntArray()
    }.toTypedArray()
}
