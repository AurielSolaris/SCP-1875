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

class MoveAttemptStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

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
}
