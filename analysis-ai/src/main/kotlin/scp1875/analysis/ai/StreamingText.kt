package scp1875.analysis.ai

import java.io.BufferedReader
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

enum class AiProvider(val label: String, val baseUrl: String, val keyVariable: String) {
    OPENAI("OpenAI", "https://api.openai.com/v1", "OPENAI_API_KEY"),
    ANTHROPIC("Anthropic", "https://api.anthropic.com/v1", "ANTHROPIC_API_KEY"),
    DEEPSEEK("DeepSeek", "https://api.deepseek.com/v1", "DEEPSEEK_API_KEY"),
    KIMI("Kimi", "https://api.moonshot.ai/v1", "MOONSHOT_API_KEY"),
    XAI("xAI", "https://api.x.ai/v1", "XAI_API_KEY"),
    OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1", "OPENROUTER_API_KEY"),
    SILICONFLOW("SiliconFlow", "https://api.siliconflow.com/v1", "SILICONFLOW_API_KEY"),
    COMPATIBLE("OpenAI-compatible endpoint", "http://127.0.0.1:11434/v1", "SCP_AI_API_KEY"),
}

class StreamingText(
    val provider: AiProvider,
    val model: String,
    private val apiKey: String? = null,
    baseUrl: String = provider.baseUrl,
) {
    private val endpoint: URI
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NEVER).build()

    init {
        require(model.isNotBlank() && model.length <= 256 && model.none(Char::isISOControl)) { "Enter an API model ID." }
        val base = URI.create(baseUrl.trim().trimEnd('/'))
        val loopback = base.host?.lowercase() in setOf("localhost", "127.0.0.1", "[::1]", "::1")
        require(base.host != null && base.userInfo == null && base.query == null && base.fragment == null &&
            (base.scheme == "https" || (loopback && base.scheme == "http"))) {
            "Use HTTPS or a loopback HTTP endpoint."
        }
        require(apiKey == null || (apiKey.isNotBlank() && apiKey.length <= 4096 && apiKey.none(Char::isISOControl))) {
            "Invalid API key."
        }
        require(provider == AiProvider.COMPATIBLE || apiKey != null) { "Enter a provider API key." }
        endpoint = URI.create("$base/" + if (provider == AiProvider.ANTHROPIC) "messages" else "chat/completions")
    }

    fun stream(system: String, message: String, maxTokens: Int = 512): Flow<String> = flow {
        require(maxTokens in 1..4096 && system.length + message.length <= 80_000)
        val anthropic = provider == AiProvider.ANTHROPIC
        val payload = buildJsonObject {
            put("model", model)
            put("stream", true)
            put(if (provider == AiProvider.OPENAI) "max_completion_tokens" else "max_tokens", maxTokens)
            if (anthropic) put("system", system)
            put("messages", buildJsonArray {
                if (!anthropic) add(buildJsonObject { put("role", "system"); put("content", system) })
                add(buildJsonObject { put("role", "user"); put("content", message) })
            })
        }
        val request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(90))
            .header("Content-Type", "application/json").header("Accept", "text/event-stream")
        if (anthropic) {
            request.header("anthropic-version", "2023-06-01")
            apiKey?.let { request.header("x-api-key", it) }
        } else apiKey?.let { request.header("Authorization", "Bearer $it") }
        val response = runInterruptible(Dispatchers.IO) {
            client.send(request.POST(HttpRequest.BodyPublishers.ofString(payload.toString())).build(),
                HttpResponse.BodyHandlers.ofInputStream())
        }
        response.body().bufferedReader(Charsets.UTF_8).use { input ->
            if (response.statusCode() !in 200..299) throw IOException("${provider.label} returned HTTP ${response.statusCode()}.")
            if (!response.headers().firstValue("Content-Type").orElse("").startsWith("text/event-stream", true)) {
                throw IOException("${provider.label} did not return a text event stream.")
            }
            var total = 0
            while (true) {
                val event = runInterruptible(Dispatchers.IO) { readEvent(input) }
                    ?: throw IOException("${provider.label} closed the stream early.")
                if (event == "[DONE]") break
                val packet = Json.parseToJsonElement(event) as? JsonObject ?: continue
                val type = packet.text("type")
                if (type == "error" || packet.containsKey("error")) throw IOException("${provider.label} reported a stream error.")
                if (type == "message_stop") break
                val delta = if (anthropic) {
                    val block = packet["delta"] as? JsonObject
                    block?.takeIf { type == "content_block_delta" && it.text("type") == "text_delta" }?.text("text")
                } else {
                    val choice = (packet["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
                    (choice?.get("delta") as? JsonObject)?.text("content")
                }
                if (!delta.isNullOrEmpty()) {
                    total += delta.length
                    require(total <= 64_000) { "The text stream exceeded its output limit." }
                    emit(delta)
                }
            }
        }
    }
}

private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull

private fun readEvent(input: BufferedReader): String? {
    val data = StringBuilder()
    while (true) {
        val line = input.readLine() ?: return data.toString().takeIf(String::isNotEmpty)
        if (line.isEmpty() && data.isNotEmpty()) return data.toString()
        if (line.startsWith("data:")) {
            if (data.isNotEmpty()) data.append('\n')
            data.append(line.removePrefix("data:").removePrefix(" "))
            require(data.length <= 256_000) { "An SSE event exceeded its size limit." }
        }
    }
}
