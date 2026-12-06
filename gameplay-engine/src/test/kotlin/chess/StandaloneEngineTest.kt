package chess

import java.nio.file.Path
import java.util.jar.JarFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StandaloneEngineTest {
    @get:Rule val directory = TemporaryFolder()

    @Test(timeout = 20000)
    fun runsUciFromAnEmptyDirectoryWithOnlyJavaAndTheJar() {
        val archive = Path.of(requireNotNull(System.getProperty("chess.standaloneJar")))
        JarFile(archive.toFile()).use { jar ->
            val entries = jar.entries().asSequence().map { it.name }.toList()
            assertTrue(entries.none { it.startsWith("androidx/") || it.startsWith("org/sqlite/") })
            assertTrue(entries.none { it.startsWith("chess/Training") })
        }

        val java = Path.of(System.getProperty("java.home"), "bin", "java")
        val process = ProcessBuilder(java.toString(), "-jar", archive.toString())
            .directory(directory.root)
            .redirectErrorStream(true)
            .start()
        try {
            val replies = process.inputReader()
            val commands = process.outputWriter()
            fun send(command: String) {
                commands.write(command)
                commands.newLine()
                commands.flush()
            }

            send("uci")
            assertEquals("id name SCP-1875-E", replies.readLine())
            assertEquals("uciok", replies.readLine())
            send("isready")
            assertEquals("readyok", replies.readLine())
            send("position startpos")
            send("go depth 2")
            val expected = ChessEngine.choose(Position(), 2)
            assertEquals("bestmove $expected", replies.readLine())
            send("quit")
            assertEquals(0, process.waitFor())
        } finally {
            process.destroyForcibly()
        }
    }
}
