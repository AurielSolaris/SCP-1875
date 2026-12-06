plugins {
    kotlin("jvm")
    `java-library`
}

kotlin { jvmToolchain(21) }

dependencies {
    api(project(":game-domain"))
    implementation("org.xerial:sqlite-jdbc:3.51.1.0")
    testImplementation("junit:junit:4.13.2")
}
