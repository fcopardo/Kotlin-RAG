// SentencePiece tokenizers (SPEC §20.1): Unigram (the XLM-R family: snowflake-arctic-embed2, bge-m3, granite) and BPE
// with byte fallback (Gemma), read from a model's tokenizer.json. A plugin: a project adds it only for those models.
// Pure Kotlin, so it runs on the JVM and Android as is.
plugins {
    kotlin("plugin.serialization")
}

dependencies {
    api(project(":embed-onnx"))
}

tasks.withType<Test>().configureEach {
    // The reference tests read the real tokenizer.json files from RAG_TOKENIZERS_DIR (never in the repository).
    System.getenv("RAG_TOKENIZERS_DIR")?.let { environment("RAG_TOKENIZERS_DIR", it) }
    maxHeapSize = "2g"
}
