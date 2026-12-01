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
