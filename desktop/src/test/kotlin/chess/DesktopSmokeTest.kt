package chess

import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import java.awt.Canvas
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopSmokeTest {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule val compose = createComposeRule()

    @Test(timeout = 30000)
    fun startsPlaysAndResumesFromAnIsolatedProfile() {
        val directory = folder.root.toPath().resolve("profile")
        DialogueStorage(directory.resolve("dialogue.json")).save(DialogueDocument(DialogueSettings(modelPath = "")))
        val owner = Canvas()
        val reload = mutableIntStateOf(0)
        compose.setContent {
            key(reload.intValue) {
                ChessContent(directory, owner, DisplaySettings(), onQuit = {}, onDisplayChange = {})
            }
        }

        waitForText("Set up a new game")
        compose.onNodeWithText("Set up a new game").performClick()
        compose.onNodeWithText("Reference").performClick()
        compose.onNodeWithText("Easy").performClick()
        compose.onNodeWithText("New game").performClick()
        waitForText("Your turn")
        compose.onNodeWithContentDescription("e2, white pawn").performClick()
        compose.onNodeWithContentDescription("e4, legal move").performClick()

        val store = Store(directory.resolve("games.sqlite"))
        compose.waitUntil(10000) { store.games().singleOrNull()?.moves?.size == 2 }
        val saved = store.games().single()
        assertEquals(Difficulty.EASY, saved.difficulty)
        assertEquals(BASELINE, saved.opponent)
        assertNull(saved.result)
        assertEquals("e2e4", saved.moves.first().toString())
        assertEquals(saved.moves.first(), store.attempts().single().move)

        compose.runOnIdle { reload.intValue++ }
        waitForText("Resume game")
        compose.onNodeWithText("Resume game").performClick()
        waitForText("Last move  ${saved.moves.last()}")
        compose.onNodeWithText("Resign").assertIsEnabled()
        assertEquals(saved, Store(directory.resolve("games.sqlite")).games().single())
    }

    private fun waitForText(text: String) {
        compose.waitUntil(10000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
}
