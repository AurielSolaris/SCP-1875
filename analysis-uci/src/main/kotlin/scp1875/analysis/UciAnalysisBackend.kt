package scp1875.analysis

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class UciAnalysisBackend(executable: Path) : AnalysisBackend {
    private val executable = executable.toAbsolutePath().normalize()
    private val calls = Mutex()
    private val lifecycle = Any()
    private var session: Session? = null
    private var active: Search? = null
    private var closed = false

    override suspend fun capabilities(): EngineCapabilities = calls.withLock {
        runInterruptible(Dispatchers.IO) { openSession().engine }
    }

    override suspend fun newGame() = calls.withLock {
        runInterruptible(Dispatchers.IO) {
            val current = openSession()
            try {
                current.process.send("ucinewgame")
                current.ready(System.nanoTime() + TimeUnit.SECONDS.toNanos(10))
            } catch (failure: Exception) {
                invalidate(current)
                throw failure
            }
        }
    }

    override suspend fun analysePosition(request: PositionAnalysisRequest): PositionAnalysisResult = calls.withLock {
        runInterruptible(Dispatchers.IO) {
            val root = request.validate()
            val session = openSession()
            val position = root.position
            val legal = position.legalMoves()
            val terminal = when {
                legal.isEmpty() && position.inCheck() -> TerminalPosition.CHECKMATE
                legal.isEmpty() -> TerminalPosition.STALEMATE
                position.insufficientMaterial() -> TerminalPosition.INSUFFICIENT_MATERIAL
                else -> null
            }
            if (terminal != null) {
                val score = if (terminal == TerminalPosition.CHECKMATE) Score.Mate(0, !position.white)
                    else Score.Centipawns(0)
                return@runInterruptible PositionAnalysisResult(root.fen(), session.engine, null, emptyList(),
                    0, 0, terminal, Evaluation(score), limit = request.limit, configuration = request.configuration)
            }

            val search = Search(session.process)
            synchronized(lifecycle) {
                check(!closed) { "The analysis backend is closed." }
                active = search
            }
            try {
                val options = request.configuration
                val count = minOf(request.multiPv, request.searchMoves.size.takeIf { it > 0 } ?: legal.size)
                val multiPv = session.spin("MultiPV", count, required = false) ?: 1
                session.spin("Threads", options.threads ?: 1, options.threads != null, 32)
                session.spin("Hash", options.hashMiB ?: 16, options.hashMiB != null, 2048)
                session.configureTablebases(options.syzygyPath)

                val started = System.nanoTime()
                val deadline = started + TimeUnit.MILLISECONDS.toNanos(request.timeoutMillis)
                session.ready(deadline)
                val history = request.history
                val command = if (history == null) {
                    "position fen ${root.fen()}"
                } else {
                    "position fen ${analysisFen(history.startingFen).fen()}" +
                        if (history.moves.isEmpty()) "" else " moves ${history.moves.joinToString(" ")}"
                }
                session.process.send(command)
                val limit = when (val limit = request.limit) {
                    is SearchLimit.Depth -> "depth ${limit.plies}"
                    is SearchLimit.Time -> "movetime ${limit.millis}"
                    is SearchLimit.Nodes -> "nodes ${limit.count}"
                    SearchLimit.Infinite -> "infinite"
                }
                val rootFilter = if (request.searchMoves.isEmpty()) "" else " searchmoves ${request.searchMoves.joinToString(" ")}"
                val byDepth = mutableMapOf<Int, MutableMap<Int, PrincipalVariation>>()
                var bestMove: AnalysedMove? = null
                if (search.begin("go $limit$rootFilter")) {
                    while (true) {
                        val line = session.process.take(deadline)
                        if (line.startsWith("bestmove")) {
                            val reply = line.split(Regex("\\s+")).getOrNull(1)
                            if (reply == null || reply == "(none)" || reply == "0000") {
                                if (!search.stopped()) throw EngineProtocolException("The engine returned no legal best move.")
                            } else {
                                bestMove = runCatching { position.variation(listOf(reply)).single() }
                                    .getOrElse { throw EngineProtocolException("The engine returned an illegal best move: $reply.", it) }
                                if (request.searchMoves.isNotEmpty() && reply !in request.searchMoves) {
                                    throw EngineProtocolException("The best move is outside the requested root moves.")
                                }
                            }
                            break
                        }
                        val pv = parseVariation(line, position) ?: continue
                        if ((pv.depth ?: 0) <= 256 && pv.rank <= multiPv && (request.searchMoves.isEmpty() ||
                                pv.moves.first().uci in request.searchMoves)) {
                            byDepth.getOrPut(pv.depth ?: 0) { mutableMapOf() }[pv.rank] = pv
                        }
                    }
                }
                val viable = byDepth.entries.filter { it.value[1]?.moves?.firstOrNull()?.uci == bestMove?.uci }
                val snapshot = (viable.filter { (_, lines) ->
                    (1..multiPv).all { lines[it]?.evaluation?.bound == ScoreBound.EXACT }
                }.maxByOrNull { it.key } ?: viable.maxByOrNull { it.key })?.value.orEmpty()
                PositionAnalysisResult(root.fen(), session.engine, bestMove, snapshot.values.sortedBy { it.rank },
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started), multiPv, stopped = search.stopped(),
                    limit = request.limit, configuration = request.configuration)
            } catch (failure: Exception) {
                if (failure !is IllegalArgumentException) invalidate(session)
                throw failure
            } finally {
                synchronized(lifecycle) { if (active === search) active = null }
            }
        }
    }

    override suspend fun stopAnalysis() {
        val search = synchronized(lifecycle) { active }
        if (search != null) runInterruptible(Dispatchers.IO) { search.stop() }
    }

    override fun close() {
        val previous = synchronized(lifecycle) {
            closed = true
            session.also { session = null }
        }
        previous?.process?.close()
    }

    private fun openSession(): Session = synchronized(lifecycle) {
        check(!closed) { "The analysis backend is closed." }
        session?.let { return it }
        require(Files.isRegularFile(executable) && Files.isExecutable(executable)) { "Engine executable not found: $executable." }
        val process = UciProcess(executable)
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            process.send("uci")
            var name = executable.fileName.toString()
            var author: String? = null
            val options = mutableListOf<EngineOption>()
            while (true) {
                val line = process.take(deadline)
                if (line == "uciok") break
                when {
                    line.startsWith("id name ") -> name = line.removePrefix("id name ")
                    line.startsWith("id author ") -> author = line.removePrefix("id author ")
                    line.startsWith("option ") -> parseOption(line)?.let(options::add)
                }
                if (options.size > 256) throw EngineProtocolException("The engine advertised too many options.")
            }
            val opened = Session(process, EngineCapabilities(name, author, options, sha256(executable)))
            process.send("ucinewgame")
            opened.ready(deadline)
            opened.also { session = it }
        } catch (failure: Exception) {
            process.close()
            throw failure
        }
    }

    private fun invalidate(failed: Session) {
        synchronized(lifecycle) { if (session === failed) session = null }
        failed.process.close()
    }

    private class Search(private val process: UciProcess) {
        private var requested = false
        private var started = false

        @Synchronized fun begin(command: String): Boolean {
            if (requested) return false
            process.send(command)
            started = true
            return true
        }

        @Synchronized fun stop() {
            if (!requested && started) {
                try { process.send("stop") } catch (_: IOException) { /* The active read reports the failure. */ }
            }
            requested = true
        }

        @Synchronized fun stopped() = requested
    }

    private class Session(val process: UciProcess, val engine: EngineCapabilities) {
        private val applied = mutableMapOf<String, String>()

        fun ready(deadline: Long) {
            process.send("isready")
            while (process.take(deadline) != "readyok") { /* Skip startup diagnostics. */ }
        }

        fun spin(name: String, requested: Int, required: Boolean, ceiling: Int = Int.MAX_VALUE): Int? {
            val option = engine.options.firstOrNull { it.name.equals(name, true) && it.type == "spin" }
            if (option == null) {
                require(!required) { "The engine does not advertise $name." }
                return null
            }
            val low = option.minimum ?: 1
            val high = minOf(option.maximum ?: ceiling, ceiling)
            require(low <= high) { "The engine's minimum $name exceeds the resource limit." }
            val value = requested.coerceIn(low, high)
            if (required) require(value == requested) { "$name must be between $low and $high for this engine." }
            set(option.name, value.toString())
            return value
        }

        fun configureTablebases(path: String?) {
            val option = engine.options.firstOrNull { it.name.equals("SyzygyPath", true) }
            if (option == null) {
                require(path == null) { "The engine does not advertise SyzygyPath." }
            } else if (path != null || applied.containsKey(option.name)) {
                set(option.name, path ?: option.defaultValue?.ifBlank { "<empty>" } ?: "<empty>")
            }
        }

        private fun set(name: String, value: String) {
            if (applied[name] != value) {
                process.send("setoption name $name value $value")
                applied[name] = value
            }
        }
    }
}

internal fun sha256(path: Path): String {
    val digest = MessageDigest.getInstance("SHA-256")
    DigestInputStream(Files.newInputStream(path), digest).use { it.transferTo(java.io.OutputStream.nullOutputStream()) }
    return HexFormat.of().formatHex(digest.digest())
}
