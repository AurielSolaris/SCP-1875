package chess

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicLong

internal object NativeInference {
    @Volatile private var loaded = false

    @Synchronized
    private fun ensureLoaded() {
        if (loaded) return
        val bundled = System.getProperty("compose.application.resources.dir")
            ?.let { Path.of(it, System.mapLibraryName("chessception_inference")) }
            ?.takeIf(Files::isRegularFile)?.toString()
        val library = System.getProperty("chess.inference.library")
            ?: System.getenv("CHESS_INFERENCE_LIBRARY")?.takeIf(String::isNotBlank) ?: bundled
        try {
            if (library.isNullOrBlank()) System.loadLibrary("chessception_inference")
            else System.load(Path.of(library).toAbsolutePath().normalize().toString())
        } catch (failure: UnsatisfiedLinkError) {
            val detail = if (library.isNullOrBlank()) {
                "Build the native runtime in inference/build or set CHESS_INFERENCE_LIBRARY."
            } else {
                "Could not load the native library at $library. ${failure.message.orEmpty()}"
            }
            throw IllegalStateException(detail, failure)
        }
        loaded = true
    }

    fun loadModel(modelPath: String, workerCount: Int): Long {
        ensureLoaded()
        return loadNative(modelPath.encodeToByteArray(), workerCount)
    }

    fun generate(handle: Long, systemPrompt: String, context: String, maxTokens: Int): String =
        generateNative(handle, systemPrompt.encodeToByteArray(), context.encodeToByteArray(), maxTokens).decodeToString()

    fun cancel(handle: Long) = cancelNative(handle)
    fun backend(handle: Long): String? = try {
        backendNative(handle)
    } catch (_: UnsatisfiedLinkError) {
        null
    }
    fun resetContext(handle: Long) = resetNative(handle)
    fun unloadModel(handle: Long) = unloadNative(handle)

    private external fun loadNative(path: ByteArray, workers: Int): Long
    private external fun generateNative(handle: Long, system: ByteArray, context: ByteArray, maxTokens: Int): ByteArray
    private external fun cancelNative(handle: Long)
    private external fun backendNative(handle: Long): String
    private external fun resetNative(handle: Long)
    private external fun unloadNative(handle: Long)
}

internal interface DialogueEngine : AutoCloseable {
    val backend: String? get() = null
    fun generate(prompt: String, context: String, maxTokens: Int): String
    fun cancel()
    fun reset()
}

internal class NativeDialogueEngine(path: String, workers: Int) : DialogueEngine {
    private val handle = AtomicLong(NativeInference.loadModel(path, workers))

    private fun active(): Long = handle.get().also { check(it != 0L) { "Inference session is closed." } }
    override val backend: String? get() = NativeInference.backend(active())
    override fun generate(prompt: String, context: String, maxTokens: Int) =
        NativeInference.generate(active(), prompt, context, maxTokens)
    override fun cancel() = NativeInference.cancel(active())
    override fun reset() = NativeInference.resetContext(active())
    override fun close() {
        val previous = handle.getAndSet(0)
        if (previous != 0L) NativeInference.unloadModel(previous)
    }
}
