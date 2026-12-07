package scp1875.analysis.ai

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class StreamingTextTest {
    @Test(timeout = 10000) fun streamsOpenAiAndAnthropicDeltasAndSkipsReasoning() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        for (path in listOf("/v1/chat/completions", "/v1/messages")) server.createContext(path) { exchange ->
            exchange.use {
                val anthropic = path.endsWith("messages")
                val authenticated = if (anthropic) it.requestHeaders.getFirst("x-api-key") == "test" &&
                    it.requestHeaders.getFirst("anthropic-version") == "2023-06-01"
                else it.requestHeaders.getFirst("Authorization") == "Bearer test"
                val body = it.requestBody.readAllBytes().toString(Charsets.UTF_8)
                if (!authenticated || !body.contains("\"stream\":true")) {
                    it.sendResponseHeaders(401, -1)
                } else {
                    it.responseHeaders.set("Content-Type", "text/event-stream")
                    it.sendResponseHeaders(200, 0)
                    val events = if (anthropic) listOf(
                        """{"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"hidden"}}""",
                        """{"type":"content_block_delta","delta":{"type":"text_delta","text":"Hi"}}""",
                        """{"type":"content_block_delta","delta":{"type":"text_delta","text":" there"}}""",
                        """{"type":"message_stop"}""",
                    ) else listOf(
                        """{"choices":[{"delta":{"reasoning_content":"hidden"}}]}""",
                        """{"choices":[{"delta":{"content":"Hi"}}]}""",
                        """{"choices":[{"delta":{"content":" there"}}]}""", "[DONE]",
                    )
                    for (event in events) {
                        it.responseBody.write("data: $event\n\n".toByteArray())
                        it.responseBody.flush()
                    }
                }
            }
        }
        server.start()
        try {
            for (provider in AiProvider.entries) {
                val client = StreamingText(provider, "model", "test", "http://127.0.0.1:${server.address.port}/v1")
                assertEquals(listOf("Hi", " there"), client.stream("system", "question").toList())
            }
        } finally {
            server.stop(0)
        }
    }

    @Test fun onlyTrustedSentencesReachDisplay() = runBlocking {
        val facts = listOf("Verified first.", "Verified second.")
        assertEquals(listOf(facts[1], facts[0]), streamExplanation(facts) { _, _ ->
            flowOf("2", "\nRandom claim and fake mate\n", "99\n", "2\n1")
        }.toList())
        assertEquals(facts, streamExplanation(facts) { _, _ -> flowOf("Unverified claim") }.toList())
    }
}
