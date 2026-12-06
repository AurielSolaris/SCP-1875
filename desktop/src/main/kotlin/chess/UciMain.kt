package chess

import java.io.DataInputStream
import java.util.concurrent.atomic.AtomicBoolean

fun main(args: Array<String>) {
    val model = DataInputStream(checkNotNull(MoveModel::class.java.getResourceAsStream("/$ENGINE_MODEL_RESOURCE"))
        .buffered()).use(MoveModel::read)
    val engineName = MoveModel::class.java.getResourceAsStream("/$ENGINE_NAME_RESOURCE")
        ?.bufferedReader()?.use { it.readText() } ?: "Chess Ception Custom"
    var position: Position? = Position()
    var worker: Thread? = null
    val stopped = AtomicBoolean(false)

    fun stop() {
        stopped.set(true)
        worker?.join()
        worker = null
    }

    fun send(message: String) {
        println(message)
        System.out.flush()
    }

    try {
        for (line in System.`in`.bufferedReader().lineSequence()) {
            val command = line.trim().split(Regex("\\s+"))
            when (command.first()) {
                "uci" -> {
                    send("id name $engineName")
                    send("uciok")
                }
                "isready" -> send("readyok")
                "ucinewgame" -> {
                    stop()
                    position = Position()
                }
                "position" -> {
                    stop()
                    position = runCatching { uciPosition(command.drop(1)) }
                        .onFailure { send("info string ${it.message}") }.getOrNull()
                }
                "go" -> {
                    stop()
                    val current = position
                    val fallback = current?.legalMoves()?.firstOrNull()
                    if (current == null || fallback == null) {
                        send("bestmove 0000")
                        continue
                    }
                    fun option(name: String): Long? = command.indexOf(name).takeIf { it > 0 }
                        ?.let { command.getOrNull(it + 1)?.toLongOrNull() }
                    val clock = option(if (current.white) "wtime" else "btime")
                    val budget = (option("movetime") ?: clock?.let { it / 30 } ?: 1000L).coerceIn(1L, 30_000L)
                    val maxDepth = (option("depth") ?: 4L).coerceIn(1, 4).toInt()
                    val deadline = System.nanoTime() + budget * 1_000_000
                    stopped.set(false)
                    worker = Thread {
                        var best = fallback
                        try {
                            for (depth in 1..maxDepth) {
                                best = ChessEngine.choose(current, depth, model) {
                                    stopped.get() || System.nanoTime() >= deadline
                                }
                            }
                        } catch (_: InterruptedException) {
                            // Keep the best move from the last complete search.
                        }
                        send("bestmove $best")
                    }.apply { start() }
                }
                "stop" -> stop()
                "quit" -> break
            }
        }
    } finally {
        stop()
    }
}

private fun uciPosition(words: List<String>): Position {
    val board = when (words.firstOrNull()) {
        "startpos" -> Position()
        "fen" -> parseFen(words.drop(1).take(6))
        else -> error("Expected startpos or fen.")
    }
    val trailing = words.drop(if (words.first() == "fen") 7 else 1)
    if (trailing.isEmpty()) return board
    require(trailing.first() == "moves") { "Expected a move list." }
    return trailing.drop(1).fold(board) { position, notation ->
        val move = position.legalMoves().firstOrNull { it.toString() == notation }
            ?: error("Illegal move $notation.")
        position.play(move)
    }
}

private fun parseFen(fields: List<String>): Position {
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
    require(halfmoves != null && halfmoves >= 0 && (fields[5].toIntOrNull() ?: 0) >= 1) { "Invalid FEN clocks." }
    if (ep >= 0) require(board[ep] == '.' && board[ep + if (white) 8 else -8] == if (white) 'p' else 'P') {
        "FEN en passant target has no corresponding pawn."
    }
    return Position(board, white, "KQkq".filter { it in castles }, ep, halfmoves).also {
        require(!it.inCheck(!white)) { "The side that just moved cannot be in check." }
    }
}
