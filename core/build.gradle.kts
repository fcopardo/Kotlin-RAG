// Pure Kotlin: pipeline, keys, store logic over SqlConnection, search, evaluation, summary tree.
// Runs on the JVM and Android as is (SPEC §15.1).
plugins {
    kotlin("plugin.serialization")
    `java-test-fixtures`
}

dependencies {
    // The platform services (SPEC §23): the interfaces are API; the JVM's implementations are only the default.
    api(project(":platform"))
    implementation(project(":platform-jvm"))
    // Search results and evaluation questions are @Serializable: part of the API.
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
}
