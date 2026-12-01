package rag.embed

import kotlin.math.sqrt

/** Produces L2-normalized embeddings (SPEC §8.1). */
interface Embedder {
    val model: String
    val dim: Int

    /** Embeds book paragraphs; applies the model's document prefix. */
    fun embedDocuments(texts: List<String>): List<FloatArray>

    /** Embeds a search query; applies the model's query prefix. */
    fun embedQuery(text: String): FloatArray

    /** Fails fast with a useful message when the backend can't be used. */
    fun checkAvailable() {}
}

/** Per-model settings. Some models need task prefixes; others use none. */
data class EmbeddingModel(
    val name: String,
    val documentPrefix: String = "",
    val queryPrefix: String = "",
) {
    companion object {
        val NOMIC_EMBED_TEXT = EmbeddingModel(
            name = "nomic-embed-text",
            documentPrefix = "search_document: ",
            queryPrefix = "search_query: ",
        )

        /** Queries need an instruction prefix; documents need none. Trained for Matryoshka and binary quantization. */
        val MXBAI_EMBED_LARGE = EmbeddingModel(
            name = "mxbai-embed-large",
            queryPrefix = "Represent this sentence for searching relevant passages: ",
        )

        /** Multilingual candidates measured in Phase 11 (SPEC §19.4), with the prefixes their model cards give. */
        val BGE_M3 = EmbeddingModel(name = "bge-m3")
        val EMBEDDINGGEMMA = EmbeddingModel(
            name = "embeddinggemma",
            documentPrefix = "title: none | text: ",
            queryPrefix = "task: search result | query: ",
        )
        val QWEN3_EMBEDDING = EmbeddingModel(
            name = "qwen3-embedding",
            queryPrefix = "Instruct: Given a search query, retrieve relevant passages that answer the query\nQuery: ",
        )
        val SNOWFLAKE_ARCTIC_EMBED2 = EmbeddingModel(name = "snowflake-arctic-embed2", queryPrefix = "query: ")
        val GRANITE_EMBEDDING = EmbeddingModel(name = "granite-embedding")
        val NOMIC_EMBED_TEXT_V2 = EmbeddingModel(
            name = "nomic-embed-text-v2-moe",
            documentPrefix = "search_document: ",
            queryPrefix = "search_query: ",
        )

        /** Small multilingual candidate (MIT, Phase 12 step 0): "query: " and "passage: " prefixes, mean pooling, 384 dims. */
        val MULTILINGUAL_E5_SMALL = EmbeddingModel(
            name = "multilingual-e5-small",
            documentPrefix = "passage: ",
            queryPrefix = "query: ",
        )

        /**
         * Default for new indexes since Phase 11 (SPEC §19.4): one multilingual model for English, Spanish and
         * searches across languages. Hybrid recall@5 at or above mxbai-embed-large (the default before) on every
         * evaluation set, e.g. *Compose* 0.83 vs 0.80, *Art of War* 0.95 vs 0.75, Spanish 0.70 vs 0.40, and
         * cross-language 0.70–0.80 vs 0.10–0.40. Its weights are under the Gemma Terms of Use.
         */
        val DEFAULT = EMBEDDINGGEMMA

        private val known = listOf(
            NOMIC_EMBED_TEXT, MXBAI_EMBED_LARGE, BGE_M3, EMBEDDINGGEMMA, QWEN3_EMBEDDING, SNOWFLAKE_ARCTIC_EMBED2,
            GRANITE_EMBEDDING, NOMIC_EMBED_TEXT_V2, MULTILINGUAL_E5_SMALL,
        ).associateBy { it.name }

        /** Known config for [name] (ignoring an Ollama tag or an "@variant"), or one without prefixes. */
        fun forName(name: String): EmbeddingModel = known[name.substringBefore(':').substringBefore('@')] ?: EmbeddingModel(name)
    }
}

object Vectors {
    /** Returns a unit-length copy. A zero vector is returned unchanged. */
    fun l2Normalize(v: FloatArray): FloatArray {
        var sum = 0.0
        for (x in v) sum += x * x
        if (sum == 0.0) return v.copyOf()
        val inv = (1.0 / sqrt(sum)).toFloat()
        return FloatArray(v.size) { v[it] * inv }
    }

    fun dot(a: FloatArray, b: FloatArray): Float {
        require(a.size == b.size) { "dimension mismatch: ${a.size} vs ${b.size}" }
        var sum = 0f
        for (i in a.indices) sum += a[i] * b[i]
        return sum
    }
}
