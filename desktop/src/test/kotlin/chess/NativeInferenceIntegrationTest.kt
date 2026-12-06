package chess

import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class NativeInferenceIntegrationTest {
    @Test
    fun officialModelGeneratesAndCancelsThroughJni() {
        val model = System.getenv("CHESS_INFERENCE_TEST_MODEL")
        assumeTrue("Set CHESS_INFERENCE_TEST_MODEL to the official IBM Q6_K file.", !model.isNullOrBlank())
        val workers = System.getenv("CHESS_INFERENCE_TEST_WORKERS")?.toInt() ?: 4
        val bridge = NativeInference
        val handle = bridge.loadModel(checkNotNull(model), workers)
        val system = "You are SCP-1875. Return JSON with dialogue, mood, reaction."
        val event = """{"version":1,"messages":[{"role":"user","content":"The player played e4. Briefly react."}]}"""
        val executor = Executors.newSingleThreadExecutor()
        var unloaded = false
        try {
            val backend = checkNotNull(bridge.backend(handle))
            when (System.getenv("CHESS_INFERENCE_BACKEND")) {
                "cuda" -> assertEquals("CUDA", backend)
                "auto" -> assertTrue(backend == "CUDA" || backend.startsWith("CPU"))
                else -> assertEquals("CPU", backend)
            }
            println("Native inference backend: $backend")
            assertThrows(IllegalArgumentException::class.java) { bridge.generate(0, system, event, 48) }
            assertThrows(IllegalArgumentException::class.java) { bridge.generate(handle, system, event, 0) }
            assertThrows(IllegalStateException::class.java) { bridge.generate(handle, system, "invalid JSON", 48) }
            val reply = readReply(bridge.generate(handle, system, event, 48))
            assertEquals(reply, readReply(bridge.generate(handle, system, event, 48)))

            val inFlight = CountDownLatch(1)
            val longSystem = system + " Observe the position.".repeat(200)
            val running = executor.submit<String> {
                inFlight.countDown()
                bridge.generate(handle, longSystem, event, 48)
            }
            assertTrue(inFlight.await(5, TimeUnit.SECONDS))
            awaitBusy(bridge, handle)
            val busy = assertThrows(IllegalStateException::class.java) { bridge.generate(handle, system, event, 48) }
            assertTrue(busy.message.orEmpty().contains("busy"))
            Thread.sleep(100) // Let the worker enter native prefill before measuring cancellation.
            val cancelStart = System.nanoTime()
            bridge.cancel(handle)
            val cancellation = assertThrows(ExecutionException::class.java) { running.get(5, TimeUnit.SECONDS) }
            assertTrue(cancellation.cause?.message.orEmpty().contains("cancelled"))
            println("JNI cancellation returned in ${TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cancelStart)} ms.")
            bridge.resetContext(handle)

            val unloading = executor.submit<String> { bridge.generate(handle, longSystem, event, 48) }
            awaitBusy(bridge, handle)
            bridge.unloadModel(handle)
            unloaded = true
            assertTrue(assertThrows(ExecutionException::class.java) {
                unloading.get(5, TimeUnit.SECONDS)
            }.cause?.message.orEmpty().contains("cancelled"))
            assertThrows(IllegalArgumentException::class.java) { bridge.resetContext(handle) }
            println("Verified real Granite reply: ${reply.json()}")
        } finally {
            if (!unloaded) bridge.unloadModel(handle)
            executor.shutdownNow()
        }
    }
    private fun awaitBusy(bridge: NativeInference, handle: Long) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            try {
                bridge.resetContext(handle)
            } catch (busy: IllegalStateException) {
                assertTrue(busy.message.orEmpty().contains("busy"))
                return
            }
            Thread.sleep(5)
        }
        fail("Generation did not enter its busy state")
    }

}
