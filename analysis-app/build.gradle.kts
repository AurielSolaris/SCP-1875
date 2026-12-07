plugins {
    kotlin("jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}
kotlin { jvmToolchain(21) }
dependencies {
    implementation(project(":analysis-core"))
    implementation(project(":analysis-uci"))
    implementation(project(":analysis-store"))
    implementation(project(":analysis-ai"))
    implementation(project(":game-io"))
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    testImplementation("junit:junit:4.13.2")
}
val icon = rootProject.file("DOCS/logo/chess-ception-256.png")
tasks.processResources {
    from(icon)
    from(rootProject.file("assets/fonts/NotoSansSymbols2-Regular.ttf"))
    from(rootProject.file("assets/fonts/OFL.txt"))
}
compose.desktop {
    application {
        mainClass = "scp1875.analysis.app.MainKt"
        nativeDistributions {
            packageName = "SCP-1875-A"
            modules("java.sql", "java.net.http", "java.prefs", "jdk.unsupported")
            linux { iconFile.set(icon) }
        }
    }
}
