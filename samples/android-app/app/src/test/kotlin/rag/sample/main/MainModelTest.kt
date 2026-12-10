package rag.sample.main

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import rag.RagException
import rag.catalog.DefaultCatalog
import rag.catalog.FirstRunOffer
import rag.catalog.ModelOption
import rag.sample.main.FakePorts.Companion.hit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [MainModel] with fake ports (Phase 15 step 2d): what the main screen shows and does, without Android. */
@OptIn(ExperimentalCoroutinesApi::class)
class MainModelTest {
    private val ports = FakePorts()
    private val nomic = DefaultCatalog.CATALOG.build("nomic-embed-text@onnx-int8")!!
    private val gemma = DefaultCatalog.CATALOG.build("embeddinggemma")!!

    /** Runs [block] with a started model whose coroutines run eagerly. */
    private fun model(block: suspend TestScope.(MainModel) -> Unit) = runTest(UnconfinedTestDispatcher()) {
        val model = MainModel(ports, backgroundScope)
        model.start()
        block(model)
    }

    private val MainModel.now get() = state.value

    // --- the model section ---

    @Test
    fun `first run shows the setup and the offer, recommended first, with notes`() {
        ports.offerAnswer = CompletableDeferred(FirstRunOffer(ModelOption.Download(nomic), listOf(ModelOption.Import(gemma), ModelOption.KeywordsOnly)))
        model { m ->
            assertEquals("Tier test, keyword search only", m.now.status)
            assertEquals(
                ModelSection.Offer(listOf(
                    OfferEntry("Recommended: Download nomic-embed-text (English), 138 MB",
                        "Apache-2.0 license: https://www.apache.org/licenses/LICENSE-2.0", ModelOption.Download(nomic)),
                    OfferEntry("Use embeddinggemma (Spanish, English and more): you download it",
                        "Get its files from ${gemma.pageUrl}, then pick their folder. ${MainModel.license(gemma)}", ModelOption.Import(gemma)),
                    OfferEntry("Keyword search only, no model", null, ModelOption.KeywordsOnly),
                )),
                m.now.models,
            )
            assertEquals(listOf("Model offer: recommended download nomic-embed-text@onnx-int8; then import embeddinggemma, keywords"), ports.logs)
        }
    }

    @Test
    fun `with a model chosen, a way to choose again`() {
        ports.chosen = true
        model { m -> assertEquals(ModelSection.ChooseAgain, m.now.models) }
    }

    @Test
    fun `an offer prepared for an older request is logged but not shown`() {
        ports.offerAnswer = CompletableDeferred() // the offer takes its time
        model { m ->
            assertEquals(ModelSection.Empty, m.now.models)
            m.choose(ModelOption.KeywordsOnly)
            assertEquals(ModelSection.ChooseAgain, m.now.models)
            ports.offerAnswer.complete(FirstRunOffer(ModelOption.KeywordsOnly, emptyList()))
            assertEquals(ModelSection.ChooseAgain, m.now.models, "the newer request wins")
            assertEquals(listOf("Model offer: recommended keywords; then "), ports.logs)
        }
    }

    @Test
    fun `an offer that fails because a newer choice reopened the library is dropped`() {
        ports.offerAnswer = CompletableDeferred()
        model { m ->
            m.choose(ModelOption.KeywordsOnly)
            ports.offerAnswer.completeExceptionally(IllegalStateException("connection is closed"))
            assertEquals(ModelSection.ChooseAgain, m.now.models)
            assertEquals(emptyList(), ports.logs, "nothing logged for the dropped offer")
        }
    }

    @Test
    fun `choosing - download, import, an installed build, keywords only, choose again`() = model { m ->
        m.choose(ModelOption.Download(nomic))
        assertEquals("Downloading nomic-embed-text@onnx-int8…", m.now.status)
        m.choose(ModelOption.Import(gemma))
        m.choose(ModelOption.UseInstalled(nomic))
        assertEquals(ModelSection.ChooseAgain, m.now.models)
        m.chooseAgain()
        assertEquals(ModelSection.Offer(listOf(OfferEntry("Recommended: Keyword search only, no model", null, ModelOption.KeywordsOnly))), m.now.models)
        m.choose(ModelOption.KeywordsOnly)
        assertEquals(ModelSection.ChooseAgain, m.now.models)
        assertEquals(listOf("download nomic-embed-text@onnx-int8", "startImport embeddinggemma", "use nomic-embed-text@onnx-int8", "forgetChoice", "keywordsOnly"), ports.calls)
    }

    @Test
    fun `an import that worked embeds the library, one that didn't says what's wrong`() = model { m ->
        ports.setup = "Tier test, embeddinggemma ready"
        m.importFinished(gemma, emptyList())
        assertEquals("Tier test, embeddinggemma ready", m.now.status)
        assertEquals(listOf("embedLibrary"), ports.calls)
        assertTrue("Imported embeddinggemma; it is the search model now" in ports.logs, ports.logs.toString())
        m.importFinished(gemma, listOf("model.onnx is missing", "tokenizer.json has the wrong size"))
        assertEquals("Those files don't match embeddinggemma: model.onnx is missing; tokenizer.json has the wrong size", m.now.status)
        assertEquals(listOf("embedLibrary"), ports.calls, "no second embedding")
        assertTrue("Import of embeddinggemma failed: model.onnx is missing; tokenizer.json has the wrong size" in ports.logs, ports.logs.toString())
    }

    @Test
    fun `scripted model commands`() = model { m ->
        m.scriptModel("download:nomic-embed-text@onnx-int8")
        m.scriptModel("download:no-such-model")
        m.scriptModel("use:nomic-embed-text@onnx-int8")
        m.scriptModel("reset")
        m.scriptModel("keywords")
        m.scriptModel("import:embeddinggemma:/sdcard/models")
        ports.droppable = listOf("mxbai-embed-large", "nomic-embed-text") to 3
        m.scriptModel("drop")
        ports.droppable = emptyList<String>() to 0
        m.scriptModel("drop")
        assertEquals(
            listOf("download nomic-embed-text@onnx-int8", "use nomic-embed-text@onnx-int8", "forgetChoice", "keywordsOnly",
                "importDir embeddinggemma /sdcard/models", "embedLibrary"),
            ports.calls,
        )
        assertEquals(listOf("Dropped mxbai-embed-large, nomic-embed-text (3 book vector sets)", "Dropped nothing (0 book vector sets)"), ports.logs.takeLast(2))
    }

    // --- the library and the job queue ---

    @Test
    fun `index the folder, or say it's empty, picked files`() = model { m ->
        m.indexFolder()
        ports.filesToIndex = false
        m.indexFolder()
        assertEquals("No book, document or source file in /books", m.now.status)
        m.addFile()
        m.fileImported("holiday.jpg", null)
        assertEquals("holiday.jpg isn't a book, a document or a source file.", m.now.status)
        m.fileImported("Compose internals", "Compose internals.pdf")
        assertEquals(listOf("indexBooks", "pickFile", "indexBooks"), ports.calls)
        assertEquals("indexing Compose internals.pdf", ports.logs.last())
    }

    @Test
    fun `job lines under the setup, a finished job refreshes the model section`() = model { m ->
        ports.jobs.emit(JobsStatus(JobsStatus.Running("Indexing 2 of 5", 1, 4), null))
        assertEquals("Tier test, keyword search only\nIndexing 2 of 5: 25%", m.now.status)
        ports.jobs.emit(JobsStatus(JobsStatus.Running(null, 0, 0), null))
        assertEquals("Tier test, keyword search only\nStarting…", m.now.status)
        ports.jobs.emit(JobsStatus(null, JobsStatus.Ended(failed = true, succeeded = false, result = "boom")))
        assertEquals("Tier test, keyword search only\nFailed: boom", m.now.status)
        ports.jobs.emit(JobsStatus(null, null))
        assertEquals("Tier test, keyword search only", m.now.status)
        ports.chosen = true
        ports.jobs.emit(JobsStatus(null, JobsStatus.Ended(failed = false, succeeded = true, result = "5 indexed")))
        assertEquals("Tier test, keyword search only\n5 indexed", m.now.status)
        assertEquals(ModelSection.ChooseAgain, m.now.models, "a finished job refreshes the model section")
    }

    // --- search ---

    @Test
    fun `all kinds - a section per kind, headed, in order, the log lists them`() = model { m ->
        val book1 = hit("Compose internals", "3. The Compose runtime", "83")
        val book2 = hit("Compose internals", "6. Effects", "176", "177")
        val code = hit("RagEngine.kt", "RagEngine.kt", "RagEngine.kt", kind = "code")
        ports.results = mapOf("book" to listOf(book1, book2), "code" to listOf(code))
        m.queryChanged("  coroutines ")
        m.search()
        assertEquals(listOf("search 'coroutines' subject null kind null languages null"), ports.calls)
        assertTrue(Regex("3 results in \\d+ ms\\. Tap one to open it\\.").matches(m.now.summary), m.now.summary)
        assertEquals(
            listOf(
                ResultSection("Books", listOf(ResultItem(MainModel.resultText(book1), book1), ResultItem(MainModel.resultText(book2), book2))),
                ResultSection("Code", listOf(ResultItem(MainModel.resultText(code), code))),
            ),
            m.now.results,
        )
        assertEquals("Compose internals › 3. The Compose runtime, p. 83 [LEXICAL, en]\nText of 3. The Compose runtime.", MainModel.resultText(book1))
        val log = ports.logs.last().replace(Regex("\\d+ ms"), "N ms")
        assertEquals(
            "query 'coroutines' subject 'null' kind 'null' languages null: 3 results in N ms. Tap one to open it.\n" +
                "== Books\nCompose internals › 3. The Compose runtime, p. 83 [LEXICAL, en]\n" +
                "Compose internals › 6. Effects, pp. 176–177 [LEXICAL, en]\n== Code\nRagEngine.kt › RagEngine.kt, RagEngine.kt [LEXICAL, en]",
            log,
        )
    }

    @Test
    fun `one kind, filters and subject - a plain list`() = model { m ->
        val code = hit("RagEngine.kt", "RagEngine.kt", "RagEngine.kt", kind = "code")
        ports.results = mapOf("code" to listOf(code))
        m.fillForm("coroutines", " android ", kindIndex = 4, languageIndex = 2)
        m.search()
        assertEquals("search 'coroutines' subject android kind code languages [es]", ports.calls.single())
        assertEquals(listOf(ResultSection(null, listOf(ResultItem(MainModel.resultText(code), code)))), m.now.results)
        // Filters stay when a script gives none.
        m.fillForm("state", "", kindIndex = null, languageIndex = null)
        assertEquals(SearchForm("state", "", 4, 2), m.now.form)
    }

    @Test
    fun `no query, no search, no results, a failed search`() = model { m ->
        m.queryChanged("   ")
        m.search()
        assertEquals(emptyList(), ports.calls)
        m.queryChanged("zxq")
        m.search()
        assertTrue(Regex("No results \\(\\d+ ms\\)\\.").matches(m.now.summary), m.now.summary)
        assertEquals(emptyList(), m.now.results)
        ports.searchError = RagException.BookUnreadable("the index is damaged")
        m.search()
        assertEquals("Search failed: the index is damaged", m.now.summary)
    }

    @Test
    fun `opening a hit, by tap or by script across sections`() = model { m ->
        val book = hit("Art of War", "I: Laying Plans", "loc 37")
        val code = hit("RagEngine.kt", "RagEngine.kt", "RagEngine.kt", kind = "code")
        ports.results = mapOf("book" to listOf(book), "code" to listOf(code))
        m.queryChanged("plans")
        m.search(openResult = 1)
        m.open(book)
        assertEquals(listOf("open RagEngine.kt › RagEngine.kt, RagEngine.kt", "open Art of War › I: Laying Plans, p. loc 37"), ports.calls.drop(1))
        m.search(openResult = 5)
        assertEquals("search 'plans' subject null kind null languages null", ports.calls.last(), "a result that isn't there isn't opened")
    }

    @Test
    fun `kind labels`() {
        assertEquals("Books", MainModel.kindLabel("book"))
        assertEquals("slides", MainModel.kindLabel("slides"))
    }
}
