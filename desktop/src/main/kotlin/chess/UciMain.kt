package chess

import java.io.DataInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    val model = try {
        val resource = requireNotNull(MoveModel::class.java.getResourceAsStream("/$ENGINE_MODEL_RESOURCE")) {
            "Missing model resource."
        }
        DataInputStream(resource.buffered()).use { input ->
            MoveModel.read(input).also { require(input.read() == -1) { "Unexpected data after the model." } }
        }
    } catch (failure: Exception) {
        System.err.println("Could not load Chess Ception model: ${failure.message ?: "truncated or invalid model."}")
        exitProcess(1)
    }
    val engineName = MoveModel::class.java.getResourceAsStream("/$ENGINE_NAME_RESOURCE")
        ?.bufferedReader()?.use { it.readText() }
        ?.takeIf { it.isNotBlank() && it.none(Char::isISOControl) } ?: "Chess Ception Custom"
    var position: Position? = Position()
    var worker: Thread? = null
    var stopSignal = CountDownLatch(0)
    val discardReply = AtomicBoolean(false)

    fun stop(discard: Boolean = false) {
        if (discard) discardReply.set(true)
        stopSignal.countDown()
        worker?.join()
        worker = null
    }

    fun send(message: String) {
        println(message.replace('\r', ' ').replace('\n', ' '))
        System.out.flush()
    }

    try {
        for (line in System.`in`.bufferedReader().lineSequence()) {
            val command = line.trim().split(UCI_WHITESPACE)
            when (command.first()) {
                "uci" -> {
                    send("id name $engineName")
                    send("uciok")
                }
                "isready" -> send("readyok")
                "ucinewgame" -> {
                    stop(discard = true)
                    position = Position()
                }
                "position" -> {
                    stop(discard = true)
                    position = runCatching { uciPosition(command.drop(1)) }
                        .onFailure { send("info string Invalid position: ${it.message}") }.getOrNull()
                }
                "go" -> {
                    stop(discard = true)
                    val current = position
                    if (current == null) {
                        send("info string Set a valid position before searching.")
                        send("bestmove 0000")
                        continue
                    }
                    val request = runCatching { parseSearch(command.drop(1), current) }
                        .onFailure { send("info string Invalid search: ${it.message}") }.getOrNull()
                    if (request == null || request.moves.isEmpty()) {
                        send("bestmove 0000")
                        continue
                    }
                    val signal = CountDownLatch(1)
                    stopSignal = signal
                    discardReply.set(false)
                    worker = Thread {
                        var best = request.moves.first()
                        var nodes = 0L
                        val start = System.nanoTime()
                        try {
                            for (depth in 1..request.depth) {
                                best = ChessEngine.chooseAmong(current, request.moves, depth, model) {
                                    nodes++
                                    signal.count == 0L || (request.nodes != null && nodes > request.nodes) ||
                                        (request.millis != null && System.nanoTime() - start >= request.millis * 1_000_000)
                                }
                            }
                        } catch (_: InterruptedException) {
                            // Keep the best move from the last completed depth.
                        } catch (failure: Exception) {
                            if (!discardReply.get()) send("info string Search failed: ${failure.message}")
                        }
                        if (request.infinite) signal.await()
                        if (!discardReply.get()) send("bestmove $best")
                    }.apply { start() }
                }
                "stop" -> stop()
                "quit" -> break
            }
        }
    } finally {
        stop(discard = true)
    }
}

private val UCI_WHITESPACE = Regex("\\s+")
private val UCI_MOVE = Regex("[a-h][1-8][a-h][1-8][qrbn]?")

private data class UciSearch(val moves: List<Move>, val depth: Int, val nodes: Long?, val millis: Long?,
                             val infinite: Boolean)

private fun parseSearch(words: List<String>, position: Position): UciSearch {
    fun limit(name: String, minimum: Long = 1): Long? {
        val index = words.indexOf(name)
        if (index == -1) return null
        val value = words.getOrNull(index + 1)?.toLongOrNull()
        require(value != null && value >= minimum) { "Expected a number of at least $minimum after $name." }
        return value
    }

    val depth = limit("depth")
    val nodes = limit("nodes")
    val moveTime = limit("movetime", 0)
    val clock = limit(if (position.white) "wtime" else "btime", 0)
    val increment = limit(if (position.white) "winc" else "binc", 0) ?: 0
    val movesToGo = limit("movestogo") ?: 30
    val infinite = "infinite" in words
    val millis = when {
        infinite -> null
        moveTime != null -> moveTime.coerceIn(1, 30_000)
        clock != null -> {
            val budget = minOf(clock / movesToGo, 30_000) + minOf(increment, 30_000) / 2
            minOf(budget, clock).coerceIn(1, 30_000)
        }
        depth != null || nodes != null -> null
        else -> 1000
    }
    val legal = position.legalMoves()
    val searchMoves = words.indexOf("searchmoves")
    val moves = if (searchMoves < 0) legal else {
        val requested = words.drop(searchMoves + 1).takeWhile(UCI_MOVE::matches).toSet()
        require(requested.isNotEmpty()) { "Expected moves after searchmoves." }
        legal.filter { it.toString() in requested }.also {
            require(it.size == requested.size) { "searchmoves specified an illegal move." }
        }
    }
    return UciSearch(moves, (depth ?: 4).coerceAtMost(4).toInt(), nodes, millis, infinite)
}

private fun uciPosition(words: List<String>): Position {
    val board = when (words.firstOrNull()) {
        "startpos" -> Position()
        "fen" -> parseFen(words.drop(1).take(6).joinToString(" ")).position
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
