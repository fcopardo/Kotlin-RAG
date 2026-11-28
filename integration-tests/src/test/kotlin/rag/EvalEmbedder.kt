package rag

import rag.embed.EmbeddingModel
import rag.embed.OllamaEmbedder

/**
 * The Ollama embedder the evaluation tests use: the default model, or `RAG_EVAL_MODEL` to score another one
 * on the same sets (the floors are the default model's, so another model may fail them; read the printed scores).
 * The Ollama tag is kept in the name (`qwen3-embedding:0.6b`), since Ollama needs it to find the model.
 */
fun evalEmbedder(): OllamaEmbedder =
    System.getenv("RAG_EVAL_MODEL")?.takeIf { it.isNotBlank() }
        ?.let { OllamaEmbedder(EmbeddingModel.forName(it).copy(name = it)) }
        ?: OllamaEmbedder()
