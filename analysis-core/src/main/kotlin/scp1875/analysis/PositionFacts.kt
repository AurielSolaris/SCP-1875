package scp1875.analysis

import chess.Move
import chess.Position
import chess.square
import kotlin.math.abs
import kotlinx.serialization.Serializable

@Serializable
enum class GamePhase { OPENING, MIDDLEGAME, ENDGAME }

@Serializable
enum class FactKind {
    MATERIAL, KING_ACTIVITY, ROOK_ACTIVITY, OPPOSITION, PASSED_PAWN, ISOLATED_PAWN, DOUBLED_PAWNS, PROMOTION_AVAILABLE,
    FORK, ABSOLUTE_PIN, SKEWER, DISCOVERED_ATTACK, DOUBLE_CHECK, UNANSWERED_CAPTURE, CHECKMATE, FORCED_MATE,
}

@Serializable
data class PositionFact(val kind: FactKind, val squares: List<String>, val description: String)

private val directions = listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1, -1 to -1, 1 to 1, -1 to 1, 1 to -1)
private fun value(piece: Char) = when (piece.lowercaseChar()) {
    'p' -> 1
    'n', 'b' -> 3
    'r' -> 5
    'q' -> 9
    'k' -> 99
    else -> 0
}

fun gamePhase(position: Position, fullmove: Int): GamePhase {
    val nonPawnMaterial = position.board.filter { it.lowercaseChar() in "nbrq" }.sumOf(::value)
    return when {
        nonPawnMaterial <= 24 -> GamePhase.ENDGAME
        fullmove <= 10 -> GamePhase.OPENING
        else -> GamePhase.MIDDLEGAME
    }
}

fun positionFacts(position: Position, fullmove: Int = 1): List<PositionFact> = buildList {
    val whiteMaterial = position.board.filter { it.isUpperCase() && it != 'K' }.sumOf(::value)
    val blackMaterial = position.board.filter { it.isLowerCase() && it != 'k' }.sumOf(::value)
    add(PositionFact(FactKind.MATERIAL, emptyList(), "Material in pawn units: White $whiteMaterial, Black $blackMaterial."))
    val endgame = gamePhase(position, fullmove) == GamePhase.ENDGAME
    if (endgame && position.board.all { it == '.' || it.lowercaseChar() in "kp" }) {
        val whiteKing = position.board.indexOf('K')
        val blackKing = position.board.indexOf('k')
        val files = abs(whiteKing % 8 - blackKing % 8)
        val ranks = abs(whiteKing / 8 - blackKing / 8)
        if (((files == 2 && ranks == 0) || (files == 0 && ranks == 2)) &&
            position.board[(whiteKing + blackKing) / 2] == '.') {
            add(PositionFact(FactKind.OPPOSITION, listOf(square(whiteKing), square(blackKing)),
                "The kings face each other with one empty square between them. ${if (position.white) "White" else "Black"} moves."))
        }
    }
    for (white in listOf(true, false)) {
        val side = if (white) "White" else "Black"
        val board = position.board
        val own = board.indices.filter { board[it] == if (white) 'P' else 'p' }
        val opposite = board.indices.filter { board[it] == if (white) 'p' else 'P' }
        if (endgame) {
            val king = board.indexOf(if (white) 'K' else 'k')
            if (king / 8 in 2..5 && king % 8 in 2..5) add(PositionFact(FactKind.KING_ACTIVITY,
                listOf(square(king)), "$side's king is centralized on ${square(king)}."))
            val advancedRank = if (white) 1 else 6
            for (file in 0..7) {
                val rook = advancedRank * 8 + file
                if (board[rook] == if (white) 'R' else 'r') add(PositionFact(FactKind.ROOK_ACTIVITY,
                    listOf(square(rook)), "$side has a rook on its seventh rank at ${square(rook)}."))
            }
        }
        for (pawn in own) {
            val file = pawn % 8
            val rank = pawn / 8
            if (opposite.none { abs(it % 8 - file) <= 1 && if (white) it / 8 < rank else it / 8 > rank }) {
                add(PositionFact(FactKind.PASSED_PAWN, listOf(square(pawn)), "$side has a passed pawn on ${square(pawn)}."))
            }
            if (own.none { abs(it % 8 - file) == 1 }) {
                add(PositionFact(FactKind.ISOLATED_PAWN, listOf(square(pawn)), "$side's pawn on ${square(pawn)} is isolated."))
            }
        }
        for (file in own.groupBy { it % 8 }.values.filter { it.size > 1 }) {
            add(PositionFact(FactKind.DOUBLED_PAWNS, file.map(::square), "$side has doubled pawns on the ${square(file.first()).first()}-file."))
        }
    }
    val legal = position.legalMoves()
    for (move in legal.filter { it.promotion == 'q' }.distinctBy { it.from to it.to }) {
        add(PositionFact(FactKind.PROMOTION_AVAILABLE, listOf(square(move.from), square(move.to)),
            "The pawn on ${square(move.from)} can promote on ${square(move.to)} now."))
    }
    for (move in legal) {
        if (position.capturedPiece(move) == '.') continue
        val after = position.play(move)
        if (after.legalMoves().none { it.to == move.to && after.capturedPiece(it) != '.' }) {
            add(PositionFact(FactKind.UNANSWERED_CAPTURE, listOf(square(move.from), square(move.to)),
                "The capture on ${square(move.to)} has no immediate legal recapture."))
        }
    }
    addAll(lineFacts(position, true))
    addAll(lineFacts(position, false))
}

fun moveFacts(before: Position, move: Move, after: Position, evaluation: Evaluation? = null): List<PositionFact> = buildList {
    val board = after.board
    val king = board.indexOf(if (before.white) 'k' else 'K')
    if (after.inCheck() && !after.hasLegalMove()) {
        add(PositionFact(FactKind.CHECKMATE, listOf(square(king)), "The move delivers checkmate."))
    } else if (evaluation?.bound == ScoreBound.EXACT) {
        (evaluation.score as? Score.Mate)?.let { mate ->
            val side = if (mate.whiteWins) "White" else "Black"
            add(PositionFact(FactKind.FORCED_MATE, emptyList(), "The engine reports mate in ${mate.moves} for $side in this line."))
        }
    }
    val attackers = board.indices.filter { i -> board[i] != '.' && board[i].isUpperCase() == before.white }
    if (after.inCheck()) {
        val checkers = attackers.filter { attacks(board, it, king) }
        if (checkers.size >= 2) add(PositionFact(FactKind.DOUBLE_CHECK, checkers.map(::square), "Two pieces give check."))
    }
    val followUp = after.copy(white = before.white, ep = -1)
    val legalCaptures = followUp.legalMoves().filter { followUp.capturedPiece(it) != '.' }
    val targets = legalCaptures.filter { it.from == move.to && value(board[it.to]) >= 3 }.map { it.to }.distinct()
        .let { if (after.inCheck() && attacks(board, move.to, king)) it + king else it }
    if (targets.size >= 2) add(PositionFact(FactKind.FORK, listOf(square(move.to)) + targets.map(::square),
        "The piece on ${square(move.to)} attacks ${targets.joinToString(", ", transform = ::square)}."))
    for (attacker in attackers) {
        if (attacker == move.to || board[attacker] != before.board[attacker] ||
            board[attacker].lowercaseChar() !in "brq") continue
        val discovered = (legalCaptures.filter { it.from == attacker && value(board[it.to]) >= 3 }.map { it.to } +
            listOf(king).filter { after.inCheck() && attacks(board, attacker, it) })
            .distinct().filter { !attacks(before.board, attacker, it) && before.board[it] == board[it] }
        for (target in discovered) add(PositionFact(FactKind.DISCOVERED_ATTACK, listOf(square(attacker), square(target)),
            "The move opens a line from ${square(attacker)} to ${square(target)}."))
    }
    addAll(lineFacts(after, before.white) - lineFacts(before, before.white).toSet())
    addAll(positionFacts(after).filter { it.kind == FactKind.UNANSWERED_CAPTURE })
}

private fun lineFacts(position: Position, white: Boolean): List<PositionFact> = buildList {
    val board = position.board
    for (source in board.indices) {
        val piece = board[source]
        if (piece.lowercaseChar() !in "brq" || piece.isUpperCase() != white) continue
        for ((dx, dy) in directions.filter { (dx, dy) -> slider(piece, dx != 0 && dy != 0) }) {
            val occupied = ray(source, dx, dy).filter { board[it] != '.' }.take(2).toList()
            if (occupied.size != 2 || occupied.any { board[it].isUpperCase() == white }) continue
            val (front, back) = occupied
            if (board[front].lowercaseChar() != 'k' && board[back].lowercaseChar() == 'k') {
                add(PositionFact(FactKind.ABSOLUTE_PIN, listOf(source, front, back).map(::square),
                    "The piece on ${square(front)} is pinned to its king along the ray from ${square(source)}."))
            } else if (value(board[front]) > value(board[back]) && value(board[back]) >= 3) {
                add(PositionFact(FactKind.SKEWER, listOf(source, front, back).map(::square),
                    "The ray from ${square(source)} attacks the more valuable piece on ${square(front)}, with ${square(back)} behind it."))
            }
        }
    }
}

private fun slider(piece: Char, diagonal: Boolean) = when (piece.lowercaseChar()) {
    'q' -> true
    'b' -> diagonal
    'r' -> !diagonal
    else -> false
}

private fun ray(source: Int, dx: Int, dy: Int) = sequence {
    var x = source % 8 + dx
    var y = source / 8 + dy
    while (x in 0..7 && y in 0..7) {
        yield(y * 8 + x)
        x += dx
        y += dy
    }
}

private fun attacks(board: String, source: Int, target: Int): Boolean {
    if (source == target) return false
    val dx = target % 8 - source % 8
    val dy = target / 8 - source / 8
    val piece = board[source]
    return when (piece.lowercaseChar()) {
        'p' -> abs(dx) == 1 && dy == if (piece.isUpperCase()) -1 else 1
        'n' -> abs(dx * dy) == 2
        'k' -> maxOf(abs(dx), abs(dy)) == 1
        else -> (dx == 0 || dy == 0 || abs(dx) == abs(dy)) && slider(piece, dx != 0 && dy != 0) &&
            ray(source, dx.compareTo(0), dy.compareTo(0)).takeWhile { it != target }.none { board[it] != '.' }
    }
}
