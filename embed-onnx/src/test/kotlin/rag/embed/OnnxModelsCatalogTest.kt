package rag.embed

import org.junit.jupiter.api.Timeout
import rag.catalog.DefaultCatalog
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
    fun `builds that need another tokenizer, or belong to another model, are refused`() {
        val gemma = DefaultCatalog.MODELS.single { it.name == "embeddinggemma" }
        assertFailsWith<IllegalArgumentException> { OnnxModels.of(DefaultCatalog.EMBEDDINGGEMMA_INT8, gemma) }
        assertFailsWith<IllegalArgumentException> { OnnxModels.of(DefaultCatalog.NOMIC_EMBED_TEXT_INT8, gemma) }
    }
}
