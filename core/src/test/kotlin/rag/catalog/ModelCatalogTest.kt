package rag.catalog

import org.junit.jupiter.api.Timeout
import rag.catalog.CatalogFixtures.build
import rag.catalog.CatalogFixtures.model
import rag.catalog.CatalogFixtures.scores
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** [ModelCatalog] (Phase 12 step 1b). Expected rankings were computed by hand and with a script from the scores. */
@Timeout(10)
class ModelCatalogTest {
    private val catalog = DefaultCatalog.CATALOG

    private fun names(models: List<CatalogModel>) = models.map { it.name }

    @Test
    fun `names find their model`() {
        assertEquals("nomic-embed-text", catalog.byName("nomic-embed-text@onnx-int8")?.name)
        assertEquals("snowflake-arctic-embed2", catalog.byName("snowflake-arctic-embed2@onnx-int8")?.name)
        assertEquals("qwen3-embedding", catalog.byName("qwen3-embedding:0.6b")?.name)
        assertEquals("granite-embedding", catalog.byName("granite-embedding:278m")?.name)
        assertEquals("mxbai-embed-large", catalog.byName("mxbai-embed-large")?.name)
        assertEquals("mxbai-embed-large", catalog.byName("mxbai-embed-large@other")?.name)
        assertEquals("mxbai-embed-large", catalog.byName("mxbai-embed-large:latest@x")?.name)
        assertEquals("embeddinggemma", catalog.byName("  embeddinggemma ")?.name)
    }

    @Test
    fun `names that find nothing`() {
        listOf("", "   ", "MXBAI-EMBED-LARGE", "unknown", "@onnx-int8", ":0.6b", "nomic").forEach {
            assertNull(catalog.byName(it), "'$it'")
        }
    }

    @Test
    fun `an exact stored name wins over the cut name`() {
        // "custom@x" is model b's build; cutting it at '@' would give model "custom".
        val c = ModelCatalog(listOf(model("custom"), model("b", builds = listOf(build("custom@x")))))
        assertEquals("b", c.byName("custom@x")?.name)
        assertEquals("custom", c.byName("custom@y")?.name)
    }

    @Test
    fun `builds by stored name, in catalog order, and their models`() {
        assertEquals(
            listOf("embeddinggemma", "snowflake-arctic-embed2@onnx-int8", "mxbai-embed-large", "nomic-embed-text@onnx-int8"),
            catalog.builds().map { it.storedName },
        )
        assertSame(DefaultCatalog.EMBEDDINGGEMMA_INT8, catalog.build("embeddinggemma"))
        assertSame(DefaultCatalog.NOMIC_EMBED_TEXT_INT8, catalog.build(" nomic-embed-text@onnx-int8 "))
        assertNull(catalog.build("nomic-embed-text"))
        assertNull(catalog.build("qwen3-embedding:0.6b"))
        assertEquals("nomic-embed-text", catalog.modelOf(DefaultCatalog.NOMIC_EMBED_TEXT_INT8).name)
        val e = assertFailsWith<IllegalArgumentException> { catalog.modelOf(build("elsewhere")) }
        assertEquals("not in the catalog: elsewhere", e.message)
        assertEquals(emptyList(), ModelCatalog(emptyList()).builds())
    }

    @Test
    fun `ranked for multilingual documents at 512 dimensions`() {
        // bge-m3 0.716667; embeddinggemma 0.7; three at 0.666667 ordered by overall (0.809375, 0.8, 0.784375); granite 0.466667.
        assertEquals(
            listOf("bge-m3", "embeddinggemma", "snowflake-arctic-embed2", "qwen3-embedding", "nomic-embed-text-v2-moe", "granite-embedding"),
            names(catalog.ranked(setOf("en", "es"))),
        )
        assertEquals(names(catalog.ranked(setOf("en", "es"))), names(catalog.ranked(setOf("fr"))))
    }

    @Test
    fun `ranked for English documents at 512 dimensions`() {
        // English averages 0.925, 0.895, 0.88 (overall 0.8), 0.88 (0.725), 0.87, 0.86, 0.855 (0.784375), 0.855 (0.646875).
        assertEquals(
            listOf(
                "embeddinggemma", "snowflake-arctic-embed2", "qwen3-embedding", "granite-embedding", "mxbai-embed-large",
                "bge-m3", "nomic-embed-text-v2-moe", "nomic-embed-text",
            ),
            names(catalog.ranked(setOf("en"))),
        )
        assertEquals(names(catalog.ranked(setOf("en"))), names(catalog.ranked(emptySet())))
        assertEquals(names(catalog.ranked(setOf("en"))), names(catalog.ranked(setOf(" EN", "zxx", "und", ""))))
    }

    @Test
    fun `ranked at full dimension`() {
        assertEquals(
            listOf("embeddinggemma", "qwen3-embedding", "snowflake-arctic-embed2", "nomic-embed-text-v2-moe", "bge-m3", "granite-embedding"),
            names(catalog.ranked(setOf("es"), full = true)),
        )
        assertEquals(
            listOf(
                "embeddinggemma", "snowflake-arctic-embed2", "mxbai-embed-large", "bge-m3", "qwen3-embedding",
                "granite-embedding", "nomic-embed-text-v2-moe", "nomic-embed-text",
            ),
            names(catalog.ranked(setOf("en"), full = true)),
        )
    }

    @Test
    fun `models without scores are left out, ties go by name`() {
        val c = ModelCatalog(
            listOf(
                model("zeta", scores512 = scores(0.5, 0.5)),
                model("unmeasured", scores512 = null, scoresFull = scores(0.9, 0.9)),
                model("alpha", scores512 = scores(0.5, 0.5)),
                model("english", multilingual = false, scores512 = scores(0.1, 0.9)),
            ),
        )
        assertEquals(listOf("english", "alpha", "zeta"), names(c.ranked(setOf("en"))))
        assertEquals(listOf("alpha", "zeta"), names(c.ranked(setOf("es"))))
        assertEquals(listOf("unmeasured", "english", "alpha", "zeta"), names(c.ranked(setOf("en"), full = true)))
    }

    @Test
    fun `which languages need a multilingual model`() {
        assertFalse(ModelCatalog.needsMultilingual(emptySet()))
        assertFalse(ModelCatalog.needsMultilingual(setOf("en")))
        assertFalse(ModelCatalog.needsMultilingual(setOf(" EN ", "zxx", "UND", "", "  ")))
        assertTrue(ModelCatalog.needsMultilingual(setOf("es")))
        assertTrue(ModelCatalog.needsMultilingual(setOf("en", " ES")))
        assertTrue(ModelCatalog.needsMultilingual(setOf("eng")))
    }

    @Test
    fun `duplicates are refused`() {
        val names = assertFailsWith<IllegalArgumentException> { ModelCatalog(listOf(model("a"), model("b"), model("a"))) }
        assertEquals("duplicate model name: a", names.message)
        val stored = assertFailsWith<IllegalArgumentException> {
            ModelCatalog(listOf(model("a", builds = listOf(build("x"))), model("b", builds = listOf(build("y"), build("x")))))
        }
        assertEquals("duplicate stored name: x", stored.message)
        val both = assertFailsWith<IllegalArgumentException> {
            ModelCatalog(listOf(model("a", builds = listOf(build("x"))), model("a", builds = listOf(build("x")))))
        }
        assertEquals("duplicate model name: a", both.message)
    }
}
