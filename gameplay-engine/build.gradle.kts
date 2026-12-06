plugins {
    kotlin("jvm")
    `java-library`
}

kotlin { jvmToolchain(21) }

dependencies {
    api(project(":chess-core"))
    testImplementation("junit:junit:4.13.2")
}

val defaultModel = layout.buildDirectory.file("generated/engine/chess-ception-model.bin")
val writeDefaultModel = tasks.register<JavaExec>("writeDefaultModel") {
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("chess.WriteDefaultModel")
    javaLauncher = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) }
    args(defaultModel.get().asFile.absolutePath)
    outputs.file(defaultModel)
}

val standaloneJar = tasks.register<Jar>("standaloneJar") {
    description = "Build the self-contained SCP-1875-E UCI engine."
    group = "build"
    archiveBaseName.set("scp-1875-e")
    manifest.attributes("Main-Class" to "chess.UciMainKt")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(sourceSets.main.get().output) { exclude("chess/WriteDefaultModel.class") }
    from({ configurations.runtimeClasspath.get().map { zipTree(it) } }) {
        include("chess/**", "kotlin/**", "META-INF/LICENSE.txt", "META-INF/NOTICE.txt")
    }
    from(defaultModel)
    dependsOn(writeDefaultModel)
}

tasks.assemble { dependsOn(standaloneJar) }

val standaloneEngine = configurations.create("standaloneEngine") {
    isCanBeResolved = false
    isCanBeConsumed = true
}
artifacts.add(standaloneEngine.name, standaloneJar)

val standaloneFile = standaloneJar.flatMap { it.archiveFile }
tasks.test {
    inputs.file(standaloneFile)
    doFirst { systemProperty("chess.standaloneJar", standaloneFile.get().asFile.absolutePath) }
}
