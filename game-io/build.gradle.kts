plugins {
    kotlin("jvm")
    `java-library`
}

kotlin { jvmToolchain(21) }

dependencies {
    api(project(":game-domain"))
    testImplementation("junit:junit:4.13.2")
}
