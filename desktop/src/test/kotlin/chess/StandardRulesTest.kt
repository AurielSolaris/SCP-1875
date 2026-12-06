package chess

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.StringWriter

class StandardRulesTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun startingPositionPerft() {
        fun perft(position: Position, depth: Int): Long = if (depth == 0) 1 else
            StandardRules.candidates(position).sumOf { perft(StandardRules.apply(position, it), depth - 1) }

        assertEquals(listOf(20L, 400L, 8902L, 197281L), (1..4).map { perft(Position(), it) })
    }

    @Test
    fun rejectionPersistsWithoutChangingAnUnfinishedGame() {
        val file = folder.root.toPath().resolve("games.sqlite")
        val store = Store(file)
        val game = store.save(Game(humanSource = "Author"))
        val rejected = store.recordHumanAttempt(game, Move(62, 44))
        assertEquals(Violation.PIECE_GEOMETRY, rejected.attempt.violation)
        assertEquals("Author", rejected.attempt.source)
        assertEquals("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1", rejected.attempt.beforeFen)
        assertEquals(game, rejected.game)
        assertEquals(game, Store(file).games().single())
        assertFalse(rejected.attempt.anomalyEligible)

        store.reviewAttempt(rejected.attempt.id, Review.EXPERIMENT)
        assertFalse(store.attempts().single().anomalyEligible)
        store.reviewAttempt(rejected.attempt.id, Review.MISTAKE)
        assertTrue(Store(file).attempts().single().anomalyEligible)
        assertFalse(game.trainingEligible())
        val export = StringWriter().also { writeAttemptDataset(store.attempts(), it) }.toString()
        assertTrue(export.contains("\"PIECE_GEOMETRY\",\"MISTAKE\",\"true\""))
    }

    @Test
    fun acceptedMoveSavesWithItsAttemptAndStaleAttemptRollsBack() {
        val store = Store(folder.root.toPath().resolve("games.sqlite"))
        val game = store.save(Game(humanSource = "Brother"))
        val move = Move(52, 36)
        val recorded = store.recordHumanAttempt(game, move)
        assertNull(recorded.attempt.violation)
        assertEquals(listOf(move), store.games().single().moves)
        assertThrows(IllegalStateException::class.java) { store.recordHumanAttempt(game, move) }
        assertEquals(listOf(recorded.attempt), store.attempts())
    }

    @Test
    fun distinguishesBlockersFromGeometryAndKingSafety() {
        val start = Position()
        assertEquals(Violation.PIECE_MOVEMENT, StandardRules.validate(start, Move(56, 40)))
        assertEquals(Violation.PIECE_GEOMETRY, StandardRules.validate(start, Move(62, 44)))
        val pinned = Position("k...r..." + ".".repeat(40) + "....R..." + "....K...", castles = "")
        assertEquals(Violation.KING_SAFETY, StandardRules.validate(pinned, Move(52, 51)))
    }
}
