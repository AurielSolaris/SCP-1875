package chess

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UciClientTest {
    @get:Rule val folder = TemporaryFolder()

    private fun script(reply: String): Path {
        assumeTrue(Files.isExecutable(Path.of("/bin/sh")))
        val file = folder.root.toPath().resolve("fake-engine")
        Files.writeString(file, """
            |#!/bin/sh
            |while IFS= read -r line; do
            |  case "${'$'}line" in
            |    uci) echo "uciok" ;;
            |    isready) echo "readyok" ;;
            |    'go '*) $reply ;;
            |  esac
            |done
        """.trimMargin() + "\n")
        assertTrue(file.toFile().setExecutable(true))
        return file
    }

    @Test
    fun locatesAnExecutableStockfishFromTheConfiguredPath() {
        assumeTrue(Files.isExecutable(Path.of("/bin/sh")))
        val executable = script("echo 'bestmove e2e4'")
        val stockfish = Files.move(executable, executable.resolveSibling("stockfish"))
        val detected = detectStockfish(searchPath = stockfish.parent.toString(),
            home = folder.newFolder(), operatingSystem = "Linux")
        assertEquals(stockfish.toString(), detected)
        assertEquals(Move(52, 36), referenceMove(requireNotNull(detected), emptyList(), Position()))
    }

    @Test(timeout = 5000)
    fun refusesMalformedAndIllegalReplies() {
        for (response in listOf("bestmove", "bestmove e2e5")) {
            val file = script("echo '$response'")
            val failure = assertThrows(IllegalStateException::class.java) {
                referenceMove(file.toString(), emptyList(), Position(), timeoutMillis = 1000)
            }
            assertTrue(failure.message.orEmpty().contains("illegal move"))
        }
    }

    @Test(timeout = 5000)
    fun timeoutAndCoroutineCancellationReleaseTheRead() {
        val file = script(":")
        val failure = assertThrows(IllegalStateException::class.java) {
            referenceMove(file.toString(), emptyList(), Position(), timeoutMillis = 250)
        }
        assertTrue(failure.message.orEmpty().contains("timed out waiting for bestmove"))
        assertThrows(TimeoutCancellationException::class.java) {
            runBlocking {
                withTimeout(250) {
                    runInterruptible(Dispatchers.IO) { referenceMove(file.toString(), emptyList(), Position()) }
                }
            }
        }
    }
}
