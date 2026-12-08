package rag.catalog

import org.junit.jupiter.api.Timeout
import rag.catalog.CatalogFixtures.GIB
import kotlin.test.Test
import kotlin.test.assertEquals

/** [FirstRun.offer] (Phase 12 step 6a), on the default catalog's recommendations. */
@Timeout(10)
class FirstRunTest {
    private val catalog = DefaultCatalog.CATALOG
    private val recommender = Recommender(catalog)
    private val snowflake = "snowflake-arctic-embed2@onnx-int8"
    private val gemma = "embeddinggemma"
    private val mxbai = "mxbai-embed-large"
    private val nomic = "nomic-embed-text@onnx-int8"

    private fun show(o: ModelOption) = when (o) {
        is ModelOption.Download -> "download ${o.build.storedName}"
        is ModelOption.Import -> "import ${o.build.storedName}"
        is ModelOption.UseInstalled -> "use ${o.build.storedName}"
        ModelOption.KeywordsOnly -> "keywords"
    }

    private fun offer(memory: Long, languages: Set<String>, installed: Set<String> = emptySet(), online: Boolean = true, lowRam: Boolean = false): List<String> {
        val o = FirstRun.offer(recommender.recommend(memory, lowRam, languages), catalog, installed, online, ModelCatalog.needsMultilingual(languages))
        return listOf(show(o.recommended)) + o.others.map(::show)
    }

    @Test
    fun `a large phone online, nothing installed`() {
        // Recommendation: download snowflake; user-supplied gemma; alternatives nomic, mxbai.
        assertEquals(listOf("download $snowflake", "import $gemma", "download $nomic", "download $mxbai", "keywords"), offer(8 * GIB, setOf("es", "en")))
    }

    @Test
    fun `a small phone online`() {
        assertEquals(listOf("download $nomic", "import $gemma", "keywords"), offer(4 * GIB, setOf("es")))
    }

    @Test
    fun `offline, downloads are left out and imports stay`() {
        assertEquals(listOf("import $gemma", "keywords"), offer(8 * GIB, setOf("es"), online = false))
        // nomic doesn't cover Spanish, so it keeps its place after the import.
        assertEquals(listOf("import $gemma", "use $nomic", "keywords"), offer(8 * GIB, setOf("es"), installed = setOf(nomic), online = false))
    }

    @Test
    fun `the recommended download, already installed`() {
        assertEquals(listOf("use $snowflake", "import $gemma", "download $nomic", "download $mxbai", "keywords"), offer(8 * GIB, setOf("es"), installed = setOf(snowflake)))
    }

    @Test
    fun `an installed model that covers the languages beats a download`() {
        assertEquals(listOf("use $gemma", "download $snowflake", "download $nomic", "download $mxbai", "keywords"), offer(8 * GIB, setOf("es"), installed = setOf(gemma)))
        // English documents: every model covers them, so the first installed one in order moves first.
        assertEquals(listOf("use $mxbai", "download $snowflake", "import $gemma", "download $nomic", "keywords"), offer(8 * GIB, setOf("en"), installed = setOf(mxbai)))
    }

    @Test
    fun `an installed model that doesn't cover the languages stays in its place`() {
        assertEquals(listOf("download $snowflake", "import $gemma", "use $nomic", "download $mxbai", "keywords"), offer(8 * GIB, setOf("es"), installed = setOf(nomic)))
    }

    @Test
    fun `on a small phone the uncovering download stays first unless a covering model is installed`() {
        assertEquals(listOf("use $gemma", "download $nomic", "keywords"), offer(4 * GIB, setOf("es"), installed = setOf(gemma)))
    }

    @Test
    fun `nothing to offer`() {
        val empty = FirstRun.offer(Recommendation(null, false, emptyList(), emptyList()), catalog, emptySet(), online = true, languagesNeedMultilingual = true)
        assertEquals(FirstRunOffer(ModelOption.KeywordsOnly, emptyList()), empty)
    }
}
