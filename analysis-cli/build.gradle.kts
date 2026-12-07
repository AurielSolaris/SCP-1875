plugins {
    kotlin("jvm")
    application
}

kotlin { jvmToolchain(21) }
dependencies {
    implementation(project(":analysis-core"))
    implementation(project(":analysis-uci"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
}
application { mainClass = "scp1875.analysis.cli.AnalysisCli" }
