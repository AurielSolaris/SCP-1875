package chess

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

internal class DialogueController(
    private val storage: DialogueStorage,
    private val scope: CoroutineScope,
    private val openEngine: (String, Int) -> DialogueEngine = ::NativeDialogueEngine,
) : AutoCloseable {
    var document by mutableStateOf(DialogueDocument())
        private set
    var busy by mutableStateOf(false)
        private set
    var isLoaded by mutableStateOf(false)
        private set
    var status by mutableStateOf<String?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    var initialized by mutableStateOf(false)
        private set
    var generating by mutableStateOf(false)
        private set
    var latestGameReply by mutableStateOf<Pair<Long, Reply>?>(null)
        private set

    private var engine: DialogueEngine? = null
    private var closed = false
    private var cancelled = false
    private var generationJob: Job? = null

    fun initialize() {
        if (initialized) return
        action("Reading dialogue settings…") {
            document = withContext(Dispatchers.IO) { storage.load() }
            initialized = true
            status = null
            if (document.settings.modelPath.isNotBlank()) {
                status = "Loading saved Granite model…"
                installModel(document, saveSettings = false)
            }
        }
    }

    fun load(settings: DialogueSettings) {
        if (!initialized || settings.modelPath.isBlank() || settings.prompt.isBlank() || settings.workers !in 0..64) return
        action("Loading Granite…") {
            installModel(document.copy(settings = settings), saveSettings = true)
        }
    }

    private suspend fun installModel(next: DialogueDocument, saveSettings: Boolean) {
        val opened = withContext(NonCancellable + Dispatchers.IO) {
            val candidate = openEngine(next.settings.modelPath, next.settings.workers)
            try {
                if (saveSettings) storage.save(next)
                candidate
            } catch (failure: Throwable) {
                candidate.close()
                throw failure
            }
        }
        if (closed) {
            opened.close()
        } else {
            engine?.close()
            engine = opened
            document = next
            isLoaded = true
            status = opened.backend?.let { "Granite is ready · $it" } ?: "Granite is ready."
        }
    }

    fun restoreDefaultPrompt() = savePrompt(DEFAULT_DIALOGUE_PROMPT, "Default prompt restored.")

    fun savePrompt(prompt: String) = savePrompt(prompt, "System prompt saved.")

    private fun savePrompt(prompt: String, success: String) {
        if (!initialized || prompt.isBlank()) return
        action("Saving system prompt…") {
            val next = document.copy(settings = document.settings.copy(prompt = prompt))
            withContext(Dispatchers.IO) { storage.save(next) }
            document = next
            status = success
        }
    }

    fun respond(text: String, player: String, game: Game?, events: List<JsonObject>,
                commentaryMove: EngineCommentaryMove? = null) {
        val active = engine ?: return
        if (text.isBlank()) return
        generationJob = action("Generating dialogue…") {
            generating = true
            cancelled = false
            try {
                val memory = document.profile(player)
                val prompt = document.settings.prompt
                val reply = withContext(Dispatchers.Default) {
                    val context = dialogueContext(text, player, game, events, memory, commentaryMove)
                    currentCoroutineContext().ensureActive()
                    readReply(active.generate(prompt, context, 96))
                }
                if (cancelled || closed) {
                    status = "Generation cancelled."
                    return@action
                }
                val question = commentaryMove?.let { "Engine move · ${it.san}" } ?: text
                val next = document.withProfile(player, memory.append(question, reply, events))
                withContext(Dispatchers.IO) { storage.save(next) }
                document = next
                if (game != null) latestGameReply = game.id to reply
                status = null
            } finally {
                generating = false
            }
        }
    }

    fun cancel() {
        if (generating) {
            cancelled = true
            generationJob?.cancel()
            engine?.cancel()
        }
    }

    fun clear(player: String) {
        if (!initialized) return
        action("Clearing conversation…") {
            val next = document.withProfile(player, DialogueMemory())
            withContext(Dispatchers.IO) {
                engine?.reset()
                storage.save(next)
            }
            document = next
            latestGameReply = null
            status = "Conversation cleared."
        }
    }

    private fun action(label: String, operation: suspend () -> Unit): Job? {
        if (busy || closed) return null
        busy = true
        failed = false
        status = label
        return scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                operation()
            } catch (failure: CancellationException) {
                if (cancelled) status = "Generation cancelled."
                throw failure
            } catch (failure: LinkageError) {
                failed = true
                status = "Native inference library unavailable. See CPU-LLM-Integr.md."
            } catch (failure: OutOfMemoryError) {
                failed = true
                status = failure.message ?: "Insufficient memory for dialogue."
            } catch (failure: Exception) {
                failed = !cancelled
                status = if (cancelled) "Generation cancelled." else failure.message ?: "Dialogue failed."
            } finally {
                busy = false
                cancelled = false
            }
        }
    }

    override fun close() {
        closed = true
        engine?.close()
        engine = null
        isLoaded = false
    }
}
