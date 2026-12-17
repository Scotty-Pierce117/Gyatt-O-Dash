import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
}

group = "dev.gyattodash"
version = "0.1.0"

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
}

tasks.test {
    useJUnitPlatform()
    // The golden vectors live in the spec, not in a copy under src/test —
    // one source of truth, and a stale copy cannot pass by accident.
    systemProperty("gdash.fixtures", rootProject.file("docs/spec/fixtures").absolutePath)
    systemProperty("ecudefs.manifest", rootProject.file("docs/definitions/manifest.json").absolutePath)
    // Cross-repo acceptance hook: run with -Dgdash.realBundle=<path-to-a-.gdash>
    // to prove the decoder accepts a bundle LibreTune's real exporter wrote.
    // Unset in CI (no LibreTune sibling) — the test skips.
    System.getProperty("gdash.realBundle")?.let { systemProperty("gdash.realBundle", it) }
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
