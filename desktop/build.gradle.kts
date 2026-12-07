import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import org.jetbrains.compose.desktop.application.tasks.AbstractJLinkTask

plugins {
    kotlin("jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}
val withAnalyzer = providers.gradleProperty("withAnalyzer").map(String::toBooleanStrict).orElse(true).get()
val releaseVersion = providers.gradleProperty("releaseVersion").orElse("0.1.0")
kotlin.sourceSets.named("main") {
    kotlin.srcDir(if (withAnalyzer) "src/withAnalyzer/kotlin" else "src/withoutAnalyzer/kotlin")
}
val engineTemplate = configurations.create("engineTemplate") {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}
dependencies {
    implementation(project(":chess-core"))
    implementation(project(":game-domain"))
    implementation(project(":gameplay-engine"))
    implementation(project(":training"))
    implementation(project(":persistence"))
    implementation(project(":game-io"))
    implementation(project(":uci-client"))
    if (withAnalyzer) {
        implementation(project(":analysis-core"))
        implementation(project(":analysis-uci"))
    }
    add(engineTemplate.name, project(mapOf("path" to ":gameplay-engine", "configuration" to "standaloneEngine")))
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.compose.ui:ui-test-junit4:1.9.3")
}
kotlin { jvmToolchain(21) }
val appIcon = rootProject.file("DOCS/logo/chess-ception-256.png")
tasks.processResources {
    from(appIcon) { into("icons") }
    from(rootProject.file("assets/fonts")) { into("fonts") }
    from(engineTemplate) {
        into("engine")
        rename { "standalone.jar" }
    }
}
tasks.test {
    for (variable in listOf("CHESS_INFERENCE_TEST_MODEL", "CHESS_INFERENCE_LIBRARY", "CHESS_INFERENCE_TEST_WORKERS",
        "CHESS_INFERENCE_BACKEND", "CUDA_VISIBLE_DEVICES")) {
        inputs.property(variable, providers.environmentVariable(variable).orElse(""))
    }
    if (providers.environmentVariable("CHESS_INFERENCE_TEST_MODEL").isPresent) {
        outputs.upToDateWhen { false }
    }
}
compose.desktop {
    application {
        mainClass = "chess.MainKt"
        nativeDistributions {
            packageName = "ChessCeption"
            packageVersion = releaseVersion.get()
            modules("java.prefs", "java.sql", "java.net.http", "jdk.unsupported")
            linux { iconFile.set(appIcon) }
            windows {
                val ico = rootProject.file("DOCS/logo/chess-ception.ico")
                if (ico.isFile) iconFile.set(ico)
            }
        }
    }
}

val isWindows = System.getProperty("os.name").startsWith("Windows")
if (isWindows || System.getProperty("os.name") == "Linux") {
    tasks.withType<AbstractJLinkTask>().configureEach {
        doLast {
            // Compose strips JVM launchers from the image. UCI JARs need the matching java executable.
            val launcher = if (isWindows) "java.exe" else "java"
            val java = destinationDir.file("bin/$launcher").get().asFile.toPath()
            Files.createDirectories(java.parent)
            Files.copy(Path.of(javaHome.get(), "bin", launcher), java,
                StandardCopyOption.COPY_ATTRIBUTES, StandardCopyOption.REPLACE_EXISTING)
        }
    }
}

val localInference = rootProject.file("inference/build/${System.mapLibraryName("chessception_inference")}")
tasks.withType<JavaExec>().matching { it.name == "run" }.configureEach {
    doFirst {
        if (localInference.isFile && environment["CHESS_INFERENCE_LIBRARY"]?.toString().isNullOrBlank() &&
            "chess.inference.library" !in systemProperties) {
            systemProperty("chess.inference.library", localInference.absolutePath)
        }
    }
}

tasks.register<JavaExec>("benchmarkDevice") {
    description = "Benchmark Stockfish and the two Kotlin chess engines against a database snapshot."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set(rootProject.file("benchmarks/DeviceBenchmark.java").absolutePath)
    maxHeapSize = "512m"
    javaLauncher = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) }
    val stockfish = providers.gradleProperty("benchmarkStockfish")
    val snapshot = providers.gradleProperty("benchmarkSnapshot")
    doFirst { args(stockfish.get(), snapshot.get()) }
}
