package chess

import java.io.DataInputStream
import java.nio.file.Path
import java.util.jar.JarFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EngineExportTest {
    @get:Rule val folder = TemporaryFolder()

    @Test(timeout = 20000)
    fun exportsTheLearnedModelAndRunsWithoutTheApp() {
        val start = Position()
        val opening = start.legalMoves().single { it.toString() == "e2e4" }
        val training = MoveModel().apply { repeat(8) { observe(start, opening) } }
        val output = folder.root.toPath().resolve("engine.jar")
        writeEngineJar(output, training)

        JarFile(output.toFile()).use { archive ->
            val restored = DataInputStream(archive.getInputStream(archive.getJarEntry(ENGINE_MODEL_RESOURCE))).use(MoveModel::read)
            assertTrue(restored.bonus(start, opening, start.key()) > 0)
            for (move in start.legalMoves()) {
                assertEquals(training.bonus(start, move, start.key()), restored.bonus(start, move, start.key()))
            }
        }

        assertTrue(referenceMove(output.toString(), emptyList(), start, Difficulty.STANDARD) in start.legalMoves())

        val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val process = ProcessBuilder(java, "-jar", output.toString()).redirectErrorStream(true).start()
        try {
            val input = process.inputReader()
            val commands = process.outputWriter()
            fun send(command: String) {
                commands.write(command)
                commands.newLine()
                commands.flush()
            }
            send("uci")
            assertEquals("id name Chess Ception Custom", input.readLine())
            assertEquals("uciok", input.readLine())
            send("isready")
            assertEquals("readyok", input.readLine())
            send("position startpos")
            send("go depth 1 movetime 1000")
            val expected = ChessEngine.choose(start, 1, training)
            assertEquals("bestmove $expected", input.readLine())
            send("position fen 7k/6Q1/6K1/8/8/8/8/8 b - - 0 1")
            send("go depth 1")
            assertEquals("bestmove 0000", input.readLine())
            send("quit")
            assertEquals(0, process.waitFor())
        } finally {
            process.destroyForcibly()
        }
    }
}
