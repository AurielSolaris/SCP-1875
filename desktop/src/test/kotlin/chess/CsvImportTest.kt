package chess

import java.io.StringReader
import java.io.StringWriter
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CsvImportTest {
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
    fun nativeCsvRoundTripsWithBlackPlayerAndRejectsIllegalMoves() {
        val original = readPgn("[White \"Alice\"]\n[Black \"Bob\"]\n1. e4 e5 *").single()
            .copy(humanWhite = false, humanSource = "Bob", opponent = "Alice", datasetUsername = "bob")
        val csv = StringWriter().also { writeDataset(listOf(original), it) }.toString()
        assertEquals(original, readGameCsv(StringReader(csv), "").games.single())
        assertThrows(IllegalArgumentException::class.java) {
            readGameCsv(StringReader("uci_moves\ne2e5\n"), "")
        }
    }
    @Test
    fun spreadsheetProtectionRoundTripsNativeTextWithEmbeddedQuotesAndNewlines() {
        val original = readPgn("1. e4 e5 *").single()
            .copy(humanSource = " =SUM(1,2)", opponent = "'Bob \"quoted\"\nclub", sourceUrl = "https://example.com/game/1")
        val csv = StringWriter().also { writeDataset(listOf(original), it) }.toString()
        val restored = readGameCsv(StringReader(csv), "").games.single()
        assertEquals(original.humanSource, restored.humanSource)
        assertEquals(original.opponent, restored.opponent)
        assertEquals(original.moves, restored.moves)
        assertEquals(original.sourceUrl, restored.sourceUrl)
        val fallback = readGameCsv(StringReader("pgn,uci_moves\n,e2e4\n"), "")
        assertEquals(1, fallback.games.single().moves.size)
    }

}
