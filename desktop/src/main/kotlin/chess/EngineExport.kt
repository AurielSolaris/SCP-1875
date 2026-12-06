package chess

import java.io.DataOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.Attributes
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import java.util.jar.Manifest

internal const val ENGINE_MODEL_RESOURCE = "chess-ception-model.bin"
internal const val ENGINE_NAME_RESOURCE = "chess-ception-engine-name.txt"

internal fun writeEngineJar(destination: Path, model: MoveModel, engineName: String = "Chess Ception Custom") {
    require(engineName.isNotBlank() && engineName.none(Char::isISOControl)) { "Invalid UCI engine name." }
    val manifest = Manifest().apply {
        mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
        mainAttributes[Attributes.Name.MAIN_CLASS] = "chess.UciMainKt"
    }
    val runtimeClasses = mapOf(
        Position::class.java to setOf("Position", "PositionKt", "Move", "RuleSet", "StandardRules", "Violation",
            "FenPosition", "FenKt"),
        ChessEngine::class.java to setOf("ChessEngine", "MovePreference", "MoveModel", "MoveStats", "UciSearch", "UciMainKt"),
    )
    JarOutputStream(Files.newOutputStream(destination).buffered(), manifest).use { output ->
        for ((origin, classes) in runtimeClasses) {
            copyRuntimeClasses(origin, output) { name ->
                name.startsWith("chess/") && name.endsWith(".class") &&
                    name.removePrefix("chess/").substringBefore('$').removeSuffix(".class") in classes
            }
        }
        copyRuntimeClasses(KotlinVersion::class.java, output) { name ->
            name.startsWith("kotlin/") || name == "META-INF/LICENSE.txt" || name == "META-INF/NOTICE.txt"
        }
        output.putNextEntry(JarEntry(ENGINE_MODEL_RESOURCE))
        model.write(DataOutputStream(output))
        output.closeEntry()
        output.putNextEntry(JarEntry(ENGINE_NAME_RESOURCE))
        output.write(engineName.toByteArray(Charsets.UTF_8))
        output.closeEntry()
    }
}

private fun copyRuntimeClasses(anchor: Class<*>, output: JarOutputStream, include: (String) -> Boolean) {
    val source = Path.of(anchor.protectionDomain.codeSource.location.toURI())
    if (Files.isDirectory(source)) {
        Files.walk(source).use { paths ->
            paths.filter(Files::isRegularFile).forEach { path ->
                val name = source.relativize(path).joinToString("/")
                if (include(name)) {
                    output.putNextEntry(JarEntry(name))
                    Files.copy(path, output)
                    output.closeEntry()
                }
            }
        }
    } else {
        JarFile(source.toFile()).use { jar ->
            for (entry in jar.entries()) {
                if (!entry.isDirectory && include(entry.name)) {
                    output.putNextEntry(JarEntry(entry.name))
                    jar.getInputStream(entry).use { it.copyTo(output) }
                    output.closeEntry()
                }
            }
        }
    }
}
