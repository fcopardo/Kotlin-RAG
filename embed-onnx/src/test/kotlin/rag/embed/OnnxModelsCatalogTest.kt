package rag.embed

import org.junit.jupiter.api.Timeout
import rag.catalog.DefaultCatalog
import rag.catalog.TokenizerKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The phone builds come from the catalog and are exactly what they were before it (Phase 12 step 1d). */
@Timeout(10)
class OnnxModelsCatalogTest {
    @Test
    fun `the WordPiece builds are unchanged`() {
        assertEquals(
            OnnxModel(EmbeddingModel.MXBAI_EMBED_LARGE, "mxbai-embed-large", Pooling.CLS, "mixedbread-ai/mxbai-embed-large-v1"),
            OnnxModels.MXBAI_EMBED_LARGE_INT8,
        )
        assertEquals(
            OnnxModel(EmbeddingModel.NOMIC_EMBED_TEXT, "nomic-embed-text@onnx-int8", Pooling.MEAN, "nomic-ai/nomic-embed-text-v1.5"),
            OnnxModels.NOMIC_EMBED_TEXT_INT8,
        )
        assertEquals("mxbai-embed-large-v1", OnnxModels.MXBAI_EMBED_LARGE_INT8.directoryName)
        assertEquals(OnnxModels.NOMIC_EMBED_TEXT_INT8, OnnxModels.forName("nomic-embed-text"))
    }

    @Test
    fun `SentencePiece builds carry their tokenizer kind and extra files`() {
        assertEquals(TokenizerKind.SENTENCEPIECE_BPE, OnnxModels.EMBEDDINGGEMMA_INT8.tokenizer)
        assertEquals(Pooling.SENTENCE_EMBEDDING, OnnxModels.EMBEDDINGGEMMA_INT8.pooling)
        assertEquals(listOf("onnx/model_quantized.onnx", "tokenizer.json", "onnx/model_quantized.onnx_data"), OnnxModels.EMBEDDINGGEMMA_INT8.files)
        assertEquals("embeddinggemma", OnnxModels.EMBEDDINGGEMMA_INT8.storedName)
        assertEquals(OnnxModels.SNOWFLAKE_ARCTIC_EMBED2_INT8, OnnxModels.forName("snowflake-arctic-embed2"))
        assertEquals(Pooling.CLS, OnnxModels.SNOWFLAKE_ARCTIC_EMBED2_INT8.pooling)
        assertEquals(listOf("vocab.txt"), OnnxModels.NOMIC_EMBED_TEXT_INT8.files.drop(1))
    }

    @Test
    fun `a build of another model is refused, and a tokenizer nobody registered says what to add`() {
        val gemma = DefaultCatalog.MODELS.single { it.name == "embeddinggemma" }
        assertFailsWith<IllegalArgumentException> { OnnxModels.of(DefaultCatalog.NOMIC_EMBED_TEXT_INT8, gemma) }
        val e = assertFailsWith<IllegalStateException> { OnnxTokenizers.load(TokenizerKind.SENTENCEPIECE_UNIGRAM, java.io.File("tokenizer.json")) }
        assertEquals("no tokenizer for SENTENCEPIECE_UNIGRAM: add the tokenizer-sentencepiece module and call SentencePiece.install()", e.message)
    }
}
