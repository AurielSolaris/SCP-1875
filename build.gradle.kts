plugins {
    kotlin("jvm") version "2.2.20" apply false
    kotlin("plugin.serialization") version "2.2.20" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.20" apply false
    id("org.jetbrains.compose") version "1.9.3" apply false
}

val analysisLibraries = setOf("chess-core", "game-domain", "game-io", "uci-client",
    "analysis-core", "analysis-uci", "analysis-ai", "analysis-store")

tasks.register("publishAnalysis") {
    group = "publishing"
    description = "Publish the SCP-1875-A libraries and their dependencies to build/analysis-maven."
    dependsOn(analysisLibraries.map { ":$it:publishLibraryPublicationToAnalysisRepository" })
}

configure(subprojects.filter { it.name in analysisLibraries }) {
    group = "io.github.aurielsolaris.scp1875"
    version = "0.1.0"
    pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
        apply(plugin = "maven-publish")
        extensions.configure<PublishingExtension> {
            publications.create<MavenPublication>("library") {
                from(components["java"])
                pom {
                    name.set(project.name)
                    url.set("https://github.com/AurielSolaris/SCP-1875")
                    licenses {
                        license {
                            name.set("MIT License")
                            url.set("https://spdx.org/licenses/MIT.html")
                        }
                    }
                }
            }
            repositories.maven {
                name = "analysis"
                url = rootProject.layout.buildDirectory.dir("analysis-maven").get().asFile.toURI()
            }
        }
    }
}
