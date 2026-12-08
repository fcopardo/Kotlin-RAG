package rag.catalog

import org.junit.jupiter.api.Timeout
import rag.catalog.CatalogFixtures.build
import rag.catalog.CatalogFixtures.model
import rag.store.BookModel
import rag.store.BookRow
import kotlin.test.Test
import kotlin.test.assertEquals

/** [LibraryModels] (Phase 12 step 2a). */
@Timeout(10)
class LibraryModelsTest {
    private val catalog = DefaultCatalog.CATALOG

    private fun book(id: Long, vararg models: BookModel) =
        BookRow(id, "sha$id", "Book $id", "toc", null, null, null, "none", "2026-12-01", models = models.toList())

    private fun m(name: String, dim: Int = 512, status: String = "complete") = BookModel(name, dim, status)

    private val books = listOf(
        book(3, m("embeddinggemma"), m("mxbai-embed-large", status = "partial")),
        book(1, m("embeddinggemma", 768), m("nomic-embed-text@onnx-int8")),
        book(2),
        book(5, m("custom"), m("snowflake-arctic-embed2@onnx-int8"), m("qwen3-embedding:0.6b", 1024)),
    )

    private fun show(n: NeededModel) =
        "${n.storedName} model=${n.model?.name} books=${n.bookIds} complete=${n.complete} available=${n.available} hint=${n.hint}"

    @Test
    fun `one entry per stored name, in order of first appearance`() {
        val calls = mutableListOf<String>()
        val needed = LibraryModels.needed(books, catalog, Platform.DESKTOP) { calls += it; it == "embeddinggemma" }
        assertEquals(
            listOf(
                "embeddinggemma model=embeddinggemma books=[1, 3] complete=true available=true hint=null",
                "mxbai-embed-large model=mxbai-embed-large books=[3] complete=false available=false hint=Run: ollama pull mxbai-embed-large",
                "nomic-embed-text@onnx-int8 model=nomic-embed-text books=[1] complete=true available=false hint='nomic-embed-text@onnx-int8' vectors " +
                    "come from an ONNX build: pass --onnx-dir with the files of https://huggingface.co/nomic-ai/nomic-embed-text-v1.5/tree/e9b6763023c676ca8431644204f50c2b100d9aab",
                "custom model=null books=[5] complete=true available=false hint='custom' is not in the model catalog",
                "snowflake-arctic-embed2@onnx-int8 model=snowflake-arctic-embed2 books=[5] complete=true available=false hint='snowflake-arctic-embed2@onnx-int8' " +
                    "vectors come from an ONNX build: pass --onnx-dir with the files of https://huggingface.co/Snowflake/snowflake-arctic-embed-l-v2.0/tree/ac6544c8a46e00af67e330e85a9028c66b8cfd9a",
                "qwen3-embedding:0.6b model=qwen3-embedding books=[5] complete=true available=false hint=Run: ollama pull qwen3-embedding:0.6b",
            ),
            needed.map(::show),
        )
        assertEquals(listOf("embeddinggemma", "mxbai-embed-large", "nomic-embed-text@onnx-int8", "custom", "snowflake-arctic-embed2@onnx-int8", "qwen3-embedding:0.6b"), calls)
    }

    @Test
    fun `a book listed twice counts once, and one partial set makes the model partial`() {
        val twice = listOf(book(4, m("embeddinggemma")), book(2, m("embeddinggemma", status = "partial")), book(4, m("embeddinggemma")))
        assertEquals(
            listOf("embeddinggemma model=embeddinggemma books=[2, 4] complete=false available=true hint=null"),
            LibraryModels.needed(twice, catalog, Platform.PHONE) { true }.map(::show),
        )
        assertEquals(emptyList(), LibraryModels.needed(listOf(book(1), book(2)), catalog, Platform.PHONE) { true })
    }

    @Test
    fun `phone hints`() {
        val needed = LibraryModels.needed(books, catalog, Platform.PHONE) { false }.associate { it.storedName to it.hint }
        assertEquals(
            "Get embeddinggemma from https://huggingface.co/onnx-community/embeddinggemma-300m-ONNX/tree/5090578d9565bb06545b4552f76e6bc2c93e4a66 " +
                "and choose its folder (Gemma license: https://ai.google.dev/gemma/terms)",
            needed["embeddinggemma"],
        )
        assertEquals("Download mxbai-embed-large (337 MB)", needed["mxbai-embed-large"])
        assertEquals("Download nomic-embed-text (138 MB)", needed["nomic-embed-text@onnx-int8"])
        assertEquals("Download snowflake-arctic-embed2 (587 MB)", needed["snowflake-arctic-embed2@onnx-int8"])
        assertEquals("'custom' is not in the model catalog", needed["custom"])
        assertEquals(
            "qwen3-embedding has no phone build for 'qwen3-embedding:0.6b' vectors: search by keywords, or embed the library with a phone model",
            needed["qwen3-embedding:0.6b"],
        )
    }

    @Test
    fun `vectors built by Ollama, where the phone build is a variant`() {
        assertEquals(
            "snowflake-arctic-embed2 has no phone build for 'snowflake-arctic-embed2' vectors: search by keywords, or embed the library with a phone model",
            LibraryModels.hint("snowflake-arctic-embed2", catalog, Platform.PHONE),
        )
        assertEquals("Run: ollama pull snowflake-arctic-embed2", LibraryModels.hint("snowflake-arctic-embed2", catalog, Platform.DESKTOP))
    }

    @Test
    fun `desktop hints for names the catalog half knows`() {
        assertEquals(
            "'mxbai-embed-large@other' vectors come from an ONNX build the catalog doesn't know",
            LibraryModels.hint("mxbai-embed-large@other", catalog, Platform.DESKTOP),
        )
        assertEquals("'nope@onnx' is not in the model catalog", LibraryModels.hint("nope@onnx", catalog, Platform.DESKTOP))
        val noOllama = ModelCatalog(listOf(model("x").copy(sources = emptyList())))
        assertEquals("'x' has no Ollama source", LibraryModels.hint("x", noOllama, Platform.DESKTOP))
    }

    @Test
    fun `a download build whose license forbids downloading is user-supplied on the phone`() {
        val c = ModelCatalog(listOf(model("g", license = ModelLicense.GEMMA, builds = listOf(build("g@onnx")))))
        assertEquals(
            "Get g from https://huggingface.co/org/g@onnx/tree/0123456789abcdef0123456789abcdef01234567 and choose its folder " +
                "(Gemma license: https://ai.google.dev/gemma/terms)",
            LibraryModels.hint("g@onnx", c, Platform.PHONE),
        )
        assertEquals("Download g (0 MB)", LibraryModels.hint("g@onnx", ModelCatalog(listOf(model("g", builds = listOf(build("g@onnx"))))), Platform.PHONE))
    }
}
