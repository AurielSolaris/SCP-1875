package chess

import java.nio.file.Files
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DialogueIntegrationTest {
    @get:Rule val folder = TemporaryFolder()
    private val reply = Reply("Your pawn controls the centre.", "focused", "observation")

    @Test
    fun optionalDialogueObservesSavedChessWithoutChangingIt() = runBlocking {
        val store = Store(folder.root.toPath().resolve("games.sqlite"))
        val start = store.save(Game(humanSource = "Test Player"))
        val recorded = store.recordHumanAttempt(start, Move(52, 36))
        val game = recorded.game
        val events = chessDialogueEvents(null, start) + chessDialogueEvents(start, game)
        assertEquals(listOf("game_started", "move_played"), events.map { it.getValue("event").jsonPrimitive.content })
        assertEquals("e4", events.last().getValue("move").jsonObject.getValue("san").jsonPrimitive.content)
        val storage = DialogueStorage(folder.root.toPath().resolve("dialogue.json"))
        var sentContext = ""
        var output = """{"dialogue":"No","mood":"unknown","reaction":"reply"}"""
        var released = false
        val engine = object : DialogueEngine {
            override fun generate(prompt: String, context: String, maxTokens: Int): String {
                assertEquals(DEFAULT_DIALOGUE_PROMPT, prompt)
                sentContext = context
                return output
            }
            override fun cancel() {}
            override fun reset() {}
            override fun close() { released = true }
        }
        DialogueController(storage, this) { _, _ -> engine }.use { controller ->
            controller.enter()
            waitForIdle(controller)
            assertFalse(controller.isLoaded)
            controller.load(DialogueSettings("model.gguf"))
            waitForIdle(controller)
            assertTrue(controller.isLoaded)
            controller.respond("What did I play?", "Test Player", game, events)
            waitForIdle(controller)
            assertTrue(controller.failed)
            assertTrue(storage.load().profile("Test Player").exchanges.isEmpty())

            output = reply.json().toString()
            controller.respond("What did I play?", "Test Player", game, events)
            waitForIdle(controller)
            assertFalse(controller.failed)
            val message = Json.parseToJsonElement(sentContext).jsonObject.getValue("messages").jsonArray.single().jsonObject
            val event = Json.parseToJsonElement(message.getValue("content").jsonPrimitive.content).jsonObject
            assertEquals("player_message", event.getValue("event").jsonPrimitive.content)
            assertEquals(game.id, event.getValue("game_id").jsonPrimitive.long)
            assertEquals(events, event.getValue("recent_events").jsonArray.toList())
            assertEquals(game, store.games().single())
            assertEquals(reply, storage.load().profile("test player").exchanges.single().reply)
        }
        assertTrue(released)
    }

    @Test
    fun reviewClassificationAndBoundedPlayerMemoryArePreserved() {
        val store = Store(folder.root.toPath().resolve("games.sqlite"))
        val game = store.save(Game(humanSource = "Alice"))
        val rejected = store.recordHumanAttempt(game, Move(57, 41)).attempt
        assertEquals("illegal_move_attempted", rejectedDialogueEvent(rejected).getValue("event").jsonPrimitive.content)
        assertFalse(rejectedDialogueEvent(rejected).getValue("anomaly_eligible").jsonPrimitive.boolean)
        val reviewed = rejectedDialogueEvent(rejected.copy(review = Review.MISTAKE))
        assertEquals("MISTAKE", reviewed.getValue("review").jsonPrimitive.content)
        assertTrue(reviewed.getValue("anomaly_eligible").jsonPrimitive.boolean)
        assertEquals(game, store.games().single())

        val finished = game.copy(result = "0-1 · Resignation")
        val finishEvents = chessDialogueEvents(game, finished)
        val memory = (1..10).fold(DialogueMemory()) { current, turn ->
            current.append("Turn $turn", reply, if (turn == 1) finishEvents else emptyList())
        }
        val storage = DialogueStorage(folder.root.toPath().resolve("dialogue.json"))
        storage.save(DialogueDocument().withProfile("Alice", memory))
        val loaded = storage.load()
        assertEquals(8, loaded.profile("ALICE").exchanges.size)
        assertEquals(2L, loaded.profile("ALICE").archivedTurns)
        assertEquals(finishEvents.single(), loaded.profile("ALICE").lastFinishedGame)
        assertTrue(loaded.profile("Bob").exchanges.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { readReply("{\"dialogue\":\"ok\",\"mood\":\"calm\",\"reaction\":\"reply\",\"move\":\"e2e4\"}") }
    }

    @Test
    fun unreadableMemoryIsPreserved() = runBlocking {
        val file = folder.root.toPath().resolve("dialogue.json")
        Files.writeString(file, """{"version":99}""")
        DialogueController(DialogueStorage(file), this) { _, _ -> error("Must not open") }.use { controller ->
            controller.enter()
            waitForIdle(controller)
            assertTrue(controller.failed)
            controller.savePrompt("Do not overwrite")
            assertEquals("""{"version":99}""", Files.readString(file))
        }
    }

    private suspend fun waitForIdle(controller: DialogueController) {
        withTimeout(5000) { while (controller.busy) delay(5) }
    }
}
