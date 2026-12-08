package rag.catalog

import org.junit.jupiter.api.Timeout
import rag.embed.EmbeddingModel
import rag.catalog.CatalogFixtures.build
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The catalog's types and [DefaultCatalog]'s data (Phase 12 step 1a). */
@Timeout(10)
class CatalogDataTest {
    private val models = DefaultCatalog.MODELS

    @Test
    fun `a build keeps the Ollama name only when it passed parity`() {
        for (m in models) for (b in m.builds) {
            val passed = (b.parity ?: 0.0) >= 0.99
            assertEquals(passed, b.storedName == m.name, "${b.storedName}: parity ${b.parity}")
            if (!passed) assertTrue(b.storedName.startsWith(m.name + "@"), "${b.storedName}: a variant of ${m.name}")
        }
    }

    @Test
    fun `the app downloads only builds whose license allows it`() {
        for (m in models) for (b in m.builds) {
            if (b.delivery == Delivery.DOWNLOAD) assertTrue(m.license.appMayDownload, "${b.storedName} (${m.license.id})")
        }
        val gemma = models.single { it.name == "embeddinggemma" }
        assertEquals(Delivery.USER_SUPPLIED, gemma.builds.single().delivery)
        assertEquals(ModelLicense.GEMMA, gemma.license)
    }

    @Test
    fun `every model has an Ollama source, its prefixes and both score sets`() {
        for (m in models) {
            val ollama = assertNotNullMessage(m.ollama, m.name)
            assertEquals(m.name, EmbeddingModel.forName(ollama.name).name, ollama.name)
            assertEquals(EmbeddingModel.forName(m.name), m.embedding, "${m.name} prefixes")
            assertTrue(m.scores512 != null && m.scoresFull != null, m.name)
        }
        assertEquals(8, models.size)
        assertEquals(models.size, models.map { it.name }.toSet().size)
    }

    @Test
    fun `phone builds as measured in step 0`() {
        val builds = models.flatMap { it.builds }.associateBy { it.storedName }
        assertEquals(setOf("embeddinggemma", "snowflake-arctic-embed2@onnx-int8", "mxbai-embed-large", "nomic-embed-text@onnx-int8"), builds.keys)
        assertEquals(329_781_810, builds.getValue("embeddinggemma").bytes)
        assertEquals(DefaultCatalog.LARGE_DEVICE_BYTES, builds.getValue("snowflake-arctic-embed2@onnx-int8").minDeviceMemoryBytes)
        assertEquals(0, builds.getValue("nomic-embed-text@onnx-int8").minDeviceMemoryBytes)
        assertEquals(TokenizerKind.SENTENCEPIECE_BPE, builds.getValue("embeddinggemma").tokenizer)
        assertEquals(TokenizerKind.SENTENCEPIECE_UNIGRAM, builds.getValue("snowflake-arctic-embed2@onnx-int8").tokenizer)
        assertEquals(
            "https://huggingface.co/Snowflake/snowflake-arctic-embed-l-v2.0/resolve/ac6544c8a46e00af67e330e85a9028c66b8cfd9a/tokenizer.json",
            builds.getValue("snowflake-arctic-embed2@onnx-int8").let { it.url(it.files[1]) },
        )
        assertEquals(
            "https://huggingface.co/onnx-community/embeddinggemma-300m-ONNX/tree/5090578d9565bb06545b4552f76e6bc2c93e4a66",
            builds.getValue("embeddinggemma").pageUrl,
        )
    }

    @Test
    fun `averages as in SPEC 19_4, rounded to 6 decimals`() {
        val gemma = models.single { it.name == "embeddinggemma" }.scores512!!
        assertEquals(0.7, gemma.multilingual)
        assertEquals(0.925, gemma.english)
        assertEquals(0.840625, gemma.overall)
        val snowflake = models.single { it.name == "snowflake-arctic-embed2" }.scores512!!
        assertEquals(0.666667, snowflake.multilingual)
        assertEquals(0.809375, snowflake.overall)
        // Equal sets give exactly equal averages, whatever order the additions round in.
        assertEquals(EvalScores(0.6, 0.7, 0.7, 0.0, 0.0, 0.0, 0.0, 0.0).multilingual, EvalScores(0.6, 0.6, 0.8, 0.0, 0.0, 0.0, 0.0, 0.0).multilingual)
    }

    @Test
    fun `invalid records are refused`() {
        assertFailsWith<IllegalArgumentException> { EvalScores(1.1, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0) }
        assertFailsWith<IllegalArgumentException> { ModelFile("a.onnx", 1, "A".repeat(64)) }
        assertFailsWith<IllegalArgumentException> { ModelFile("../a.onnx", 1, "a".repeat(64)) }
        assertFailsWith<IllegalArgumentException> { ModelFile("/a.onnx", 1, "a".repeat(64)) }
        assertFailsWith<IllegalArgumentException> { ModelFile("a.onnx", 0, "a".repeat(64)) }
        assertFailsWith<IllegalArgumentException> { build("x").copy(revision = "main") }
        assertFailsWith<IllegalArgumentException> { build("x").copy(modelFile = "missing.onnx") }
        assertFailsWith<IllegalArgumentException> { build("x").copy(tokenizerFile = "missing.json") }
        assertFailsWith<IllegalArgumentException> { build("x").copy(files = emptyList()) }
        assertFailsWith<IllegalArgumentException> { build("x").copy(minDeviceMemoryBytes = -1) }
    }

    private fun <T : Any> assertNotNullMessage(value: T?, message: String): T = value ?: throw AssertionError("$message: missing")
}
