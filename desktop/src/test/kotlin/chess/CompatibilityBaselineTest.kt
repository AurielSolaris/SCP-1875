package chess

import java.io.DataInputStream
import java.io.StringReader
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import java.util.concurrent.TimeUnit
import java.util.jar.JarFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CompatibilityBaselineTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun opensFrozenDatabaseAndPreservesItsWireFormats() {
        val copy = fixture("games-v2.sqlite")
        val store = Store(copy)
        val games = store.games()
        assertEquals(listOf(3L, 2L, 1L), games.map(Game::id))
        val (imported, finished, active) = games
        assertEquals(listOf("e2e4", "e7e5"), active.moves.map(Move::toString))
        assertEquals(Difficulty.EASY, active.difficulty)
        assertNull(active.result)
        assertFalse(finished.humanWhite)
        assertEquals("1-0 · Resignation", finished.result)
        assertEquals(Difficulty.HARD, finished.difficulty)
        assertTrue(imported.imported)
        assertEquals("sample import", imported.datasetUsername)
        assertEquals("https://example.invalid/fixture", imported.sourceUrl)
        assertEquals(TrainingSettings("sample import", "Sample Player", null, 0, 2), store.trainingSettings())
        assertEquals(ImportedTrainingResult("sample import", 1, 1), store.importedTrainingResult())
        val attempts = store.attempts().associateBy(MoveAttempt::id)
        assertEquals(setOf(1L, 2L), attempts.keys)
        val rejected = attempts.getValue(1L)
        assertEquals(Violation.PIECE_GEOMETRY, rejected.violation)
        assertEquals(Review.MISTAKE, rejected.review)
        assertTrue(rejected.anomalyEligible)
        assertNull(attempts.getValue(2L).violation)

        val attemptCsv = StringWriter().also { writeAttemptDataset(attempts.values.toList(), it) }.toString()
        assertTrue(attemptCsv.contains("\"PIECE_GEOMETRY\",\"MISTAKE\",\"true\""))

        val pgn = StringWriter().also(finished::writePgn).toString()
        val restoredPgn = readPgn(pgn).single()
        assertEquals(finished.moves, restoredPgn.moves)
        assertEquals("1-0 · Imported result", restoredPgn.result)
        val csv = StringWriter().also { writeDataset(games, it) }.toString()
        val restoredCsv = readGameCsv(StringReader(csv), "")
        assertEquals(0, restoredCsv.skipped)
        val ordered = games.sortedBy(Game::id)
        assertEquals(ordered.map(Game::moves), restoredCsv.games.map(Game::moves))
        assertEquals(ordered.map(Game::humanWhite), restoredCsv.games.map(Game::humanWhite))
        assertEquals(imported.sourceUrl, restoredCsv.games.last().sourceUrl)

        DriverManager.getConnection("jdbc:sqlite:$copy").use { db ->
            db.createStatement().use { statement ->
                statement.executeQuery("PRAGMA user_version").use { rows ->
                    assertTrue(rows.next())
                    assertEquals(2, rows.getInt(1))
                }
                statement.executeQuery("PRAGMA integrity_check").use { rows ->
                    assertTrue(rows.next())
                    assertEquals("ok", rows.getString(1))
                }
            }
        }
    }

    @Test(timeout = 20000)
    fun loadsFrozenTrainedModelAndReexportsTheSameUciMove() {
        val original = fixture("trained-engine-v1.jar")
        val model = JarFile(original.toFile()).use { jar ->
            assertEquals("chess.UciMainKt", jar.manifest.mainAttributes.getValue("Main-Class"))
            DataInputStream(jar.getInputStream(jar.getJarEntry("chess-ception-model.bin"))).use {
                MoveModel.read(it).also { _ -> assertEquals(-1, it.read()) }
            }
        }
        val start = Position()
        val e4 = start.legalMoves().single { it.toString() == "e2e4" }
        val next = start.play(e4)
        val e5 = next.legalMoves().single { it.toString() == "e7e5" }
        assertEquals(88, model.bonus(start, e4, start.key()))
        assertEquals(52, model.bonus(next, e5, next.key()))

        val reexport = folder.root.toPath().resolve("reexport.jar")
        writeEngineJar(reexport, model, "SCP-1875 Compatibility Fixture")
        assertEquals("bestmove e2e4", search(original))
        assertEquals("bestmove e2e4", search(reexport))
    }

    private fun fixture(name: String): Path {
        val destination = folder.root.toPath().resolve(name)
        checkNotNull(javaClass.getResourceAsStream("/compatibility/$name")).use { Files.copy(it, destination) }
        return destination
    }

    private fun search(jar: Path): String {
        val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val process = ProcessBuilder(java, "-jar", jar.toString()).redirectErrorStream(true).start()
        try {
            val input = process.inputReader()
            val output = process.outputWriter()
            fun send(command: String) {
                output.write(command)
                output.newLine()
                output.flush()
            }
            send("uci")
            assertEquals("id name SCP-1875 Compatibility Fixture", input.readLine())
            assertEquals("uciok", input.readLine())
            send("isready")
            assertEquals("readyok", input.readLine())
            send("position startpos")
            send("go depth 2")
            val response = input.readLine()
            send("quit")
            assertTrue(process.waitFor(5, TimeUnit.SECONDS))
            assertEquals(0, process.exitValue())
            return response
        } finally {
            process.destroyForcibly()
        }
    }
}
