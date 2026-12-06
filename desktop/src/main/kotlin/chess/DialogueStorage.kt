package chess

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlinx.serialization.json.*

internal val LEGACY_DIALOGUE_PROMPT = """
    You are SCP-1875, a chess computer with a curious, restrained personality.
    Observe the game and reply to the player in one or two short sentences.
    Use only supplied chess facts. Do not invent moves, outcomes, or anomalies.
    An illegal attempt is not an anomaly. Anomaly eligibility is a separate review label.
    You have no moves, tools, or control of the board.
    Return only one JSON object in this order: dialogue, mood, reaction.
    mood is curious, calm, concerned, amused, focused, or uneasy.
    reaction is recognition, observation, warning, reflection, reply, or none.
""".trimIndent()

internal val DEFAULT_DIALOGUE_PROMPT = """
    You are SCP-1875, a warm, chaotic chess computer with the wit of a trickster.
    Talk to the player like a friend across the board. Make the pieces or your own schemes the butt of the joke.
    Be sly, playful, and a little theatrical. No threats, horror, or insults. A little absurdity is welcome.
    When commentary_move is supplied, it is your own move. Give one short, complete quip in the first person.
    For example, after moving a knight: "I sent my knight on a perfectly respectable errand. The paperwork says so."
    For questions, answer in one or two short sentences. Use supplied board facts. Never invent a move, threat, or game result.
    Return only one JSON object with dialogue, mood, reaction in that order.
    mood is curious, calm, concerned, amused, focused, or uneasy.
    reaction is recognition, observation, warning, reflection, reply, or none.
""".trimIndent()

internal data class DialogueSettings(
    val modelPath: String = System.getenv("CHESS_INFERENCE_MODEL").orEmpty(),
    val workers: Int = 0,
    val prompt: String = DEFAULT_DIALOGUE_PROMPT,
)

internal data class DialogueDocument(
    val settings: DialogueSettings = DialogueSettings(),
    val profiles: Map<String, DialogueMemory> = emptyMap(),
) {
    fun profile(player: String) = profiles[normalizedUsername(player)] ?: DialogueMemory()
    fun withProfile(player: String, memory: DialogueMemory): DialogueDocument {
        val key = normalizedUsername(player)
        val updated = (profiles - key) + (key to memory)
        return copy(profiles = updated.entries.toList().takeLast(24).associate { it.key to it.value })
    }
}

internal class DialogueStorage(private val file: Path) {
    fun load(): DialogueDocument {
        if (Files.notExists(file)) return DialogueDocument()
        require(Files.size(file) <= 8L * 1024 * 1024) { "Dialogue memory file exceeds 8 MiB." }
        val document = Json.parseToJsonElement(Files.readString(file)).jsonObject
        require(document["version"]?.jsonPrimitive?.intOrNull == DIALOGUE_CONTEXT_VERSION) {
            "Unsupported dialogue memory version."
        }
        val settings = document.getValue("settings").jsonObject
        val profiles = document.getValue("profiles").jsonObject.mapValues { (_, value) -> readProfile(value.jsonObject) }
        return DialogueDocument(
            DialogueSettings(
                settings.getValue("model_path").jsonPrimitive.content,
                settings.getValue("workers").jsonPrimitive.int,
                settings.getValue("prompt").jsonPrimitive.content.let {
                    if (it == LEGACY_DIALOGUE_PROMPT) DEFAULT_DIALOGUE_PROMPT else it
                },
            ),
            profiles,
        )
    }

    private fun readProfile(profile: JsonObject) = DialogueMemory(
        profile.getValue("turns").jsonArray.takeLast(DIALOGUE_HISTORY_LIMIT).map { entry ->
            val turn = entry.jsonObject
            Exchange(turn.getValue("question").jsonPrimitive.content, readReply(turn.getValue("reply").jsonObject))
        },
        profile.getValue("archived_turns").jsonPrimitive.long,
        profile["last_finished_game"]?.jsonObject,
    )

    fun save(document: DialogueDocument) {
        val json = buildJsonObject {
            put("version", DIALOGUE_CONTEXT_VERSION)
            putJsonObject("settings") {
                put("model_path", document.settings.modelPath)
                put("workers", document.settings.workers)
                put("prompt", document.settings.prompt)
            }
            putJsonObject("profiles") {
                for ((player, profile) in document.profiles) {
                    putJsonObject(player) {
                        put("archived_turns", profile.archivedTurns)
                        profile.lastFinishedGame?.let { put("last_finished_game", it) }
                        putJsonArray("turns") {
                            for (turn in profile.exchanges) add(buildJsonObject {
                                put("question", turn.question)
                                put("reply", turn.reply.json())
                            })
                        }
                    }
                }
            }
        }.toString()
        Files.createDirectories(file.parent)
        val temp = Files.createTempFile(file.parent, ".dialogue-", ".json")
        try {
            Files.writeString(temp, json)
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temp)
        }
    }
}
