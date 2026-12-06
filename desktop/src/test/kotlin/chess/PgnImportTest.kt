package chess

import java.io.StringWriter
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PgnImportTest {
    @get:Rule val folder = TemporaryFolder()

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

    @Test
    fun importsCastlingAndTreatsExternalPlayerNamesAsTextInCsv() {
        val game = readPgn("""
            [White "=1+2"]
            [Black "Black"]

            1. e4 e5 2. Nf3 Nc6 3. Bb5 a6 4. 0-0 *
        """.trimIndent()).single()
        assertEquals("e1g1", game.moves.last().toString())
        assertEquals("=1+2", game.humanSource)
        val csv = StringWriter().also { writeDataset(listOf(game), it) }.toString()
        assertTrue(csv.contains("\"'=1+2\""))
    }

    @Test
    fun rejectsInvalidMainLinesAndUnsupportedStartingPositions() {
        assertThrows(IllegalArgumentException::class.java) { readPgn("1. e5 *") }
        assertThrows(IllegalArgumentException::class.java) { readPgn("[SetUp \"1\"]\n1. e4 *") }
        assertThrows(IllegalArgumentException::class.java) { readPgn("1. e4 (1. d4 *") }
        assertThrows(IllegalArgumentException::class.java) { readPgn("1. e4 *\n1. e5 *") }
    }
}
