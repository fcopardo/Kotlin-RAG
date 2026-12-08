package rag.android

import kotlin.test.Test
import rag.embed.Embedder
import rag.embed.OnnxModels
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [ModelProvider.has] (Phase 12 step 2d): whether a library's stored model can be searched here, without loading it. */
class ProviderHasTest {
    private val phone = DeviceMemory(8L shl 30, lowRam = false)

    private class Named(override val model: String) : Embedder {
        override val dim = 4
        override fun embedDocuments(texts: List<String>) = texts.map { FloatArray(4) }
        override fun embedQuery(text: String) = FloatArray(4)
    }

    @Test
    fun `a fixed embedder has only its own model`() {
        assertTrue(FixedModelProvider(Named("mxbai-embed-large")).has("mxbai-embed-large"))
        assertFalse(FixedModelProvider(Named("mxbai-embed-large")).has("embeddinggemma"))
        assertFalse(FixedModelProvider(null).has("mxbai-embed-large"))
    }

    @Test
    fun `a caching provider asks whether a known build's files are present, and opens nothing`() {
        val asked = mutableListOf<String>()
        var opened = 0
        val p = CachingModelProvider(phone, present = { asked += it.storedName; it == OnnxModels.NOMIC_EMBED_TEXT_INT8 }) { _, _, _ -> opened++; null }
        assertTrue(p.has("nomic-embed-text@onnx-int8"))
        assertFalse(p.has("mxbai-embed-large"))
        // Not the stored name of a known build: the vectors aren't this build's.
        assertFalse(p.has("nomic-embed-text"))
        assertFalse(p.has("embeddinggemma"))          // a known build (Phase 12 step 5) whose files aren't present
        assertFalse(p.has("qwen3-embedding"))         // no phone build
        assertEquals(listOf("nomic-embed-text@onnx-int8", "mxbai-embed-large", "embeddinggemma"), asked)
        assertEquals(0, opened)
        assertFalse(CachingModelProvider(phone) { _, _, _ -> null }.has("mxbai-embed-large"))
    }
}
