// Downloads and imports of model files, checked against the catalog's sizes and SHA-256 (SPEC §20.1). JVM, also on
// Android; no platform API: folders are absolute paths, progress is a Flow. Knows no model by name. The HTTP client
// (Ktor over OkHttp) is an implementation detail behind HttpSource.
dependencies {
    api(project(":core"))
    // api: ModelDownloader.download returns a Flow.
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("io.ktor:ktor-client-core:3.6.2")
    implementation("io.ktor:ktor-client-okhttp:3.6.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
}
