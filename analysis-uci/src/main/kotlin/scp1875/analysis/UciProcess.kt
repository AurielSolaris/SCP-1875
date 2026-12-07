package scp1875.analysis

import java.io.EOFException
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class EngineProtocolException(message: String, cause: Throwable? = null) : IOException(message, cause)

internal class UciProcess(executable: Path) : AutoCloseable {
    private val process = ProcessBuilder(executable.toString())
        .redirectError(ProcessBuilder.Redirect.DISCARD).start()
    private val input = process.outputWriter(Charsets.UTF_8)
    private val events = LinkedBlockingQueue<String>(1024)
    private val reader = Thread(::readOutput, "scp-1875-a-uci").apply { isDaemon = true; start() }

    private fun readOutput() {
        try {
            process.inputReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    val text = line.trim()
                    if (text.length > 64 * 1024) throw EngineProtocolException("UCI reply exceeded the line limit.")
                    if (text == "uciok" || text == "readyok" || text.startsWith("id ") ||
                        text.startsWith("option ") || text.startsWith("bestmove") ||
                        (text.startsWith("info ") && !text.startsWith("info string "))) events.put(text)
                }
            }
            events.put("")
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: IOException) {
            events.offer("")
        }
    }

    fun send(command: String) = synchronized(input) {
        check(command.none(Char::isISOControl))
        input.write(command)
        input.newLine()
        input.flush()
    }

    fun take(deadline: Long): String {
        val nanos = deadline - System.nanoTime()
        val line = if (nanos > 0) events.poll(nanos, TimeUnit.NANOSECONDS) else null
        if (line == null) throw EngineProtocolException("The engine timed out waiting for a UCI reply.")
        if (line.isEmpty()) throw EOFException("The engine closed its UCI output unexpectedly.")
        return line
    }

    override fun close() {
        if (process.isAlive) {
            runCatching { send("quit") }
            try {
                if (!process.waitFor(250, TimeUnit.MILLISECONDS)) process.destroyForcibly()
            } catch (_: InterruptedException) {
                process.destroyForcibly()
                Thread.currentThread().interrupt()
            }
        }
        reader.interrupt()
        runCatching { input.close() }
    }
}
