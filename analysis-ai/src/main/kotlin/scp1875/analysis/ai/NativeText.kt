package scp1875.analysis.ai

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Uses the project's native Granite/Qwen CLI without loading JNI or desktop code into this library. */
class NativeText(private val executable: Path, private val model: Path) {
    fun generate(system: String, message: String): Flow<String> = flow {
        val response = runInterruptible(Dispatchers.IO) {
            require(Files.isRegularFile(executable) && Files.isExecutable(executable)) { "Choose a built scp-infer executable." }
            require(Files.isRegularFile(model)) { "Choose a Granite or Qwen GGUF file." }
            val body = buildJsonObject {
                put("version", 1)
                put("system", system)
                put("max_tokens", 96)
                put("messages", buildJsonArray { add(buildJsonObject { put("role", "user"); put("content", message) }) })
            }.toString()
            val output = Files.createTempFile("scp-native-text-", ".txt")
            try {
                val process = ProcessBuilder(executable.toAbsolutePath().toString(), model.toAbsolutePath().toString(), "raw")
                    .redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(output.toFile()).start()
                try {
                    process.outputWriter(Charsets.UTF_8).use { it.write(body) }
                    if (process.waitFor() != 0 || Files.size(output) > 8192) {
                        throw IOException("Native explanation generation failed.")
                    }
                    Files.readString(output)
                } finally {
                    if (process.isAlive) process.destroyForcibly().waitFor()
                }
            } finally {
                Files.deleteIfExists(output)
            }
        }
        emit(response)
    }
}
