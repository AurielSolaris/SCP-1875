package chess

import java.io.StringReader
import java.io.StringWriter
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ImportWorkflowTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun learnsOnlyTheSelectedPlayerAndKeepsDatasetsSeparate() {
        val pgn = """
            [White "GothamChess"]
            [Black "Opponent"]

            1. e4 e5 2. Nf3 Nc6 *
        """.trimIndent()
        val quoted = pgn.replace("\"", "\"\"")
        val csv = "\uFEFF\"rules\",\"pgn\"\r\nchess,\"$quoted\"\r\nchess960,\"$quoted\"\r\n"
        val gotham = readGameCsv(StringReader(csv), " GothamChess ")
        val opponent = readGameCsv(StringReader(csv), "OpponENT")
        assertEquals(1, gotham.skipped)
        assertEquals("gothamchess", gotham.games.single().datasetUsername)
        assertEquals(2, readGameCsv(StringReader(csv), "other").skipped)
        val store = Store(folder.root.toPath().resolve("import.sqlite"))
        val added = store.importGames(gotham.games + opponent.games)
        assertEquals(2, added.size)
        assertTrue(store.importGames(gotham.games).isEmpty())
        assertEquals(setOf("gothamchess", "opponent"), store.games().map(Game::datasetUsername).toSet())
        val game = gotham.games.single()
        val whitePosition = game.positions()[0]
        val blackPosition = game.positions()[1]
        val training = Training(added, "gothamchess")
        assertEquals(2, training.samples)
        assertEquals(2, training.importedSamples)
        assertTrue(training.bonus(whitePosition, game.moves[0], whitePosition.key()) > 0)
        assertEquals(training.bonus(blackPosition, game.moves[1], ""),
            training.bonus(blackPosition, game.moves[1], blackPosition.key()))
        assertEquals(4, Training(added + scopeImport(readPgn(pgn), "").games).samples)
    }

    @Test
    fun importsMainLinesAndTrainsOnBothSidesWithoutUnlockCredit() {
        val games = readPgn("""
            [White "Alice"]
            [Black "Bob"]
            [Result "1-0"]

            1.e4 {main line} (1.d4 d5 (1...Nf6)) e5 $1 2.Nf3?! Nc6 1-0
            [White "Carol"]
            [Black "Dan"]

            1. d4 d5 *
        """.trimIndent())
        assertEquals(listOf("e2e4", "e7e5", "g1f3", "b8c6"), games.first().moves.map(Move::toString))
        assertEquals("Alice", games.first().humanSource)
        assertTrue(games.all { it.imported && it.trainingEligible() && !it.referenceMilestoneEligible() })
        assertNull(games.last().result)
        assertEquals(6, Training(games).samples)

        val file = folder.root.toPath().resolve("games.sqlite")
        val store = Store(file)
        assertEquals(2, store.importGames(games).size)
        assertTrue(store.importGames(games).isEmpty())
        val stored = Store(file).games().last()
        assertTrue(stored.imported)
        assertEquals(stored.moves, readPgn(StringWriter().also(stored::writePgn).toString()).single().moves)
    }
}
