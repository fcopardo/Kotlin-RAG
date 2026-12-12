pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    // Lets the JDK 21 toolchain be downloaded (once, into Gradle's cache) when none is installed.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "rag"

// SPEC §15.3: a pure core, one module per platform-specific piece, the desktop CLI, and the tests
// that combine several modules.
include(
    ":platform",
    ":platform-jvm",
    ":core",
    ":pdf-pdfbox",
    ":epub",
    ":document",
    ":code",
    ":store-jdbc",
    ":store-bundled",
    ":embed-ollama",
    ":embed-onnx",
    ":model-files",
    ":tokenizer-sentencepiece",
    ":cli",
    // Experiments kept out of the libraries (SPEC §21.3).
    ":query-rewrite",
    ":integration-tests",
    // Android (SPEC §15.2): PDFBox-Android port of :pdf-pdfbox, and the library apps use.
    ":pdf-pdfbox-android",
    ":android",
)
