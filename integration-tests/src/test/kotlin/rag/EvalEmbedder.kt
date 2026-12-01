package rag

import rag.embed.EmbeddingModel
import rag.embed.OllamaEmbedder

/**
 * The Ollama embedder the evaluation tests use: the default model, or `RAG_EVAL_MODEL` to score another one
 * on the same sets (the floors are the default model's, so another model may fail them; read the printed scores).
 * The Ollama tag is kept in the name (`qwen3-embedding:0.6b`), since Ollama needs it to find the model.
 * `RAG_EVAL_URL` points at another server with Ollama's `/api/embed` (e.g. a local ONNX stand-in for a model Ollama lacks).
 */
fun evalEmbedder(): OllamaEmbedder =
    System.getenv("RAG_EVAL_MODEL")?.takeIf { it.isNotBlank() }
        ?.let { OllamaEmbedder(EmbeddingModel.forName(it).copy(name = it), baseUrl = evalUrl()) }
        ?: OllamaEmbedder()

/**
 * Dimensions the evaluation tests keep: the default ([rag.index.Indexer.DEFAULT_DIM]), or `RAG_EVAL_DIM`
 * (a number, or `full` for the model's own size, for models not trained for truncation).
 */
fun evalDim(embedder: rag.embed.Embedder): Int = when (val d = System.getenv("RAG_EVAL_DIM")?.trim()) {
    null, "" -> rag.index.Indexer.DEFAULT_DIM
    "full" -> embedder.dim
    else -> d.toInt()
}

/** The embedding server for evaluation runs: `RAG_EVAL_URL`, or Ollama's default address. */
fun evalUrl(): String = System.getenv("RAG_EVAL_URL")?.takeIf { it.isNotBlank() } ?: OllamaEmbedder.DEFAULT_URL

/**
 * With `RAG_EVAL_ONNX=<stored name>` (and `RAG_TOKENIZERS_DIR`, the folder of the downloaded builds), the evaluation runs
 * on that ONNX build through this project's own tokenizer and runtime instead of Ollama (Phase 12 step 5): whether its
 * vectors search as well as Ollama's. Null without it.
 */
fun onnxEvalEmbedder(): rag.embed.Embedder? {
    val name = System.getenv("RAG_EVAL_ONNX")?.takeIf { it.isNotBlank() } ?: return null
    rag.sentencepiece.SentencePiece.install()
    val build = rag.embed.OnnxModels.ALL.single { it.storedName == name }
    return build.open(java.io.File(System.getenv("RAG_TOKENIZERS_DIR"), build.directoryName))
}
