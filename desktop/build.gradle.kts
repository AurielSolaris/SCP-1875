plugins {
    kotlin("jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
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
    add(engineTemplate.name, project(mapOf("path" to ":gameplay-engine", "configuration" to "standaloneEngine")))
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("org.xerial:sqlite-jdbc:3.51.1.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.compose.ui:ui-test-junit4:1.9.3")
}
kotlin { jvmToolchain(21) }
tasks.processResources {
    from(rootProject.file("DOCS/logo/chess-ception-256.png")) { into("icons") }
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
    application { mainClass = "chess.MainKt" }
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
