package chess

import java.io.StringWriter
import org.junit.Assert.*
import org.junit.Test

class PgnImportTest {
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
