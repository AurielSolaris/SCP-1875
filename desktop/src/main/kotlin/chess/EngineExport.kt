package chess

import java.io.DataOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarInputStream
import java.util.jar.JarOutputStream

internal fun writeEngineJar(destination: Path, model: MoveModel, engineName: String = "Chess Ception Custom") {
    require(engineName.isNotBlank() && engineName.none(Char::isISOControl)) { "Invalid UCI engine name." }
    val resource = checkNotNull(EngineTemplate::class.java.getResourceAsStream("/engine/standalone.jar")) {
        "Missing standalone engine template."
    }
    JarInputStream(resource.buffered()).use { template ->
        val manifest = checkNotNull(template.manifest) { "Missing standalone engine manifest." }
        JarOutputStream(Files.newOutputStream(destination).buffered(), manifest).use { output ->
            while (true) {
                val entry = template.nextJarEntry ?: break
                if (entry.isDirectory || entry.name == ENGINE_MODEL_RESOURCE || entry.name == ENGINE_NAME_RESOURCE) continue
                output.putNextEntry(JarEntry(entry.name))
                template.copyTo(output)
                output.closeEntry()
            }
            output.putNextEntry(JarEntry(ENGINE_MODEL_RESOURCE))
            model.write(DataOutputStream(output))
            output.closeEntry()
            output.putNextEntry(JarEntry(ENGINE_NAME_RESOURCE))
            output.write(engineName.toByteArray(Charsets.UTF_8))
            output.closeEntry()
        }
    }
}

private object EngineTemplate
