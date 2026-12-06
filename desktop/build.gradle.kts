plugins {
    kotlin("jvm") version "2.2.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.20"
    id("org.jetbrains.compose") version "1.9.3"
}
dependencies {
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("org.xerial:sqlite-jdbc:3.51.1.0")
    testImplementation("junit:junit:4.13.2")
}
kotlin { jvmToolchain(21) }
compose.desktop {
    application { mainClass = "chess.MainKt" }
}
