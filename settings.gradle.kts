pluginManagement {
    repositories { gradlePluginPortal(); mavenCentral(); google() }
}
dependencyResolutionManagement {
    repositories { mavenCentral(); google() }
}
rootProject.name = "chess-ception"
include(":chess-core", ":game-domain", ":gameplay-engine", ":training", ":persistence", ":game-io", ":uci-client", ":desktop")
include(":analysis-core", ":analysis-uci")
include(":analysis-ai")
include(":analysis-store", ":analysis-cli", ":analysis-app")
