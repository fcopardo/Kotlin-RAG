package rag.catalog

import org.junit.jupiter.api.Timeout
import rag.catalog.CatalogFixtures.GIB
import rag.catalog.CatalogFixtures.build
import rag.catalog.CatalogFixtures.model
import rag.catalog.CatalogFixtures.scores
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * [Recommender] (Phase 12 step 1c). Default catalog, 512-dimension scores: multilingual averages embeddinggemma 0.7,
 * snowflake 0.666667, nomic 0.3, mxbai 0.233333; English averages 0.925, 0.895, 0.855, 0.87.
 */
@Timeout(10)
class RecommenderTest {
    private val recommender = Recommender(DefaultCatalog.CATALOG)
    private val gemma = DefaultCatalog.EMBEDDINGGEMMA_INT8
    private val snowflake = DefaultCatalog.SNOWFLAKE_ARCTIC_EMBED2_INT8
    private val mxbai = DefaultCatalog.MXBAI_EMBED_LARGE_INT8
    private val nomic = DefaultCatalog.NOMIC_EMBED_TEXT_INT8

    private fun show(r: Recommendation) =
        "download=${r.download?.storedName} covers=${r.coversLanguages} alternatives=${r.alternatives.map { it.storedName }} " +
            "userSupplied=${r.userSupplied.map { it.storedName }}"

    private fun check(expected: Recommendation, actual: Recommendation) = assertEquals(show(expected), show(actual))

    @Test
    fun `large phone, Spanish and English documents`() {
        check(Recommendation(snowflake, true, listOf(nomic, mxbai), listOf(gemma)), recommender.recommend(8 * GIB, false, setOf("en", "es")))
    }

    @Test
    fun `small phone, Spanish documents`() {
        check(Recommendation(nomic, false, emptyList(), listOf(gemma)), recommender.recommend(4 * GIB, false, setOf("es")))
    }

    @Test
    fun `large phone, English only`() {
        val expected = Recommendation(snowflake, true, listOf(mxbai, nomic), listOf(gemma))
        check(expected, recommender.recommend(8 * GIB, false, setOf("en")))
        check(expected, recommender.recommend(8 * GIB, false, emptySet()))
        check(expected, recommender.recommend(8 * GIB, false, setOf(" EN", "zxx", "und")))
    }

    @Test
    fun `a low-RAM device gets only builds for any device`() {
        check(Recommendation(nomic, true, emptyList(), listOf(gemma)), recommender.recommend(8 * GIB, true, setOf("en")))
    }

    @Test
    fun `the memory limit is inclusive`() {
        val limit = DefaultCatalog.LARGE_DEVICE_BYTES
        check(Recommendation(snowflake, true, listOf(nomic, mxbai), listOf(gemma)), recommender.recommend(limit, false, setOf("es")))
        check(Recommendation(nomic, false, emptyList(), listOf(gemma)), recommender.recommend(limit - 1, false, setOf("es")))
    }

    @Test
    fun `nothing downloadable fits`() {
        val c = ModelCatalog(listOf(model("u", builds = listOf(build("u", Delivery.USER_SUPPLIED))), model("big", builds = listOf(build("big", minBytes = 16 * GIB)))))
        check(Recommendation(null, false, emptyList(), listOf(c.build("u")!!)), Recommender(c).recommend(8 * GIB, false, setOf("en")))
        check(Recommendation(null, false, emptyList(), emptyList()), Recommender(ModelCatalog(emptyList())).recommend(8 * GIB, false, setOf("es")))
    }

    @Test
    fun `a user-supplied build that ranks below the download is not offered`() {
        val c = ModelCatalog(
            listOf(
                model("weak", scores512 = scores(0.5, 0.5), builds = listOf(build("weak", Delivery.USER_SUPPLIED))),
                model("strong", scores512 = scores(0.8, 0.8), builds = listOf(build("strong"))),
            ),
        )
        check(Recommendation(c.build("strong"), true, emptyList(), emptyList()), Recommender(c).recommend(GIB, false, setOf("es")))
    }

    @Test
    fun `a license that forbids downloading keeps a download build out`() {
        val c = ModelCatalog(
            listOf(
                model("gated", scores512 = scores(0.9, 0.9), license = ModelLicense.GEMMA, builds = listOf(build("gated"))),
                model("open", scores512 = scores(0.5, 0.5), builds = listOf(build("open"))),
            ),
        )
        check(Recommendation(c.build("open"), true, emptyList(), emptyList()), Recommender(c).recommend(GIB, false, setOf("es")))
    }

    @Test
    fun `unmeasured models are left out, equal builds go by stored name`() {
        val c = ModelCatalog(
            listOf(
                model("unmeasured", scores512 = null, scoresFull = scores(0.9, 0.9), builds = listOf(build("unmeasured"))),
                model("m", builds = listOf(build("m@z"), build("m@a"), build("m@k"))),
            ),
        )
        check(Recommendation(c.build("m@a"), true, listOf(c.build("m@k")!!, c.build("m@z")!!), emptyList()), Recommender(c).recommend(GIB, false, setOf("es")))
    }

    @Test
    fun `an English model covers English documents`() {
        val c = ModelCatalog(
            listOf(
                model("multi", scores512 = scores(0.9, 0.6), builds = listOf(build("multi"))),
                model("english", multilingual = false, scores512 = scores(0.1, 0.9), builds = listOf(build("english"))),
            ),
        )
        check(Recommendation(c.build("english"), true, listOf(c.build("multi")!!), emptyList()), Recommender(c).recommend(GIB, false, setOf("en")))
        check(Recommendation(c.build("multi"), true, listOf(c.build("english")!!), emptyList()), Recommender(c).recommend(GIB, false, setOf("es")))
    }
}
