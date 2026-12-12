package rag.language

import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import rag.embed.EmbeddingModel
import rag.embed.OllamaEmbedder
import rag.index.Indexer
import rag.index.UnitKind
import rag.platform.jvm.index
import rag.platform.jvm.load
import rag.search.EvalQuestion
import rag.search.Evaluation
import rag.search.Mode
import rag.search.Searcher
import rag.store.SqliteStore
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase 11 (SPEC §19.4): the Spanish and cross-language evaluation sets, and the model matrix that chooses the Spanish
 * expert and the shared model. Opt-in: needs both books, `RAG_BOOK_PDF` (Compose Internals, English) and
 * `RAG_BOOK_ES_PDF` (Harry Potter y el Príncipe Mestizo, Spanish); neither is in the repository.
 *
 * The two books share one library, as a user's would: every set searches both, and only hits from the set's book count.
 * Queries are read in the set's language (`defaultLanguage`), so Spanish keyword search stems Spanish questions.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(3600)
class MultilingualEvalTest {
    private class EvalSet(val name: String, val file: String, val language: String, val book: () -> Long)

    private lateinit var dir: File
    private lateinit var store: SqliteStore
    private var compose = 0L
    private var spanish = 0L
    private val ready get() = ::store.isInitialized

    private val sets = listOf(
        EvalSet("hp6-es", "hp6-es.jsonl", "es") { spanish },
        EvalSet("cross-es-en", "cross-es-en.jsonl", "es") { compose },
        EvalSet("cross-en-es", "cross-en-es.jsonl", "en") { spanish },
        EvalSet("compose", "compose-internals.jsonl", "en") { compose },
    )

    private fun questions(set: EvalSet): List<EvalQuestion> = Evaluation.load(File("src/test/resources/eval/${set.file}"))

    @BeforeAll
    fun index() {
        val en = System.getenv("RAG_BOOK_PDF")?.let(::File)
        val es = System.getenv("RAG_BOOK_ES_PDF")?.let(::File)
        if (en?.isFile != true || es?.isFile != true) return
        dir = Files.createTempDirectory("rag-multilingual").toFile()
        store = SqliteStore(File(dir, "library.db").path)
        compose = Indexer(store).index(en).bookId
        spanish = Indexer(store).index(es).bookId
    }

    @AfterAll
    fun cleanUp() {
        if (ready) store.close()
        if (::dir.isInitialized) dir.deleteRecursively()
    }

    private fun requireBooks() = assumeTrue(ready, "needs RAG_BOOK_PDF and RAG_BOOK_ES_PDF")

    @Test
    fun `the sets are well formed`() {
        requireBooks()
        assertEquals(listOf(40, 20, 20, 60), sets.map { questions(it).size })
        assertEquals(mapOf("keyword" to 15, "paraphrase" to 25), questions(sets[0]).groupingBy { it.kind }.eachCount())
        for (set in sets) {
            val book = set.book()
            val pages = store.pageLabels(book).size
            val chapters = store.units(book, UnitKind.CHAPTER).map { it.title }.toSet()
            for (q in questions(set)) {
                assertTrue(q.expectedPages.all { it in 1..pages }, "${set.name} ${q.id}: pages ${q.expectedPages} of $pages")
                assertTrue(q.expectedChapter.isBlank() || q.expectedChapter in chapters, "${set.name} ${q.id}: no chapter '${q.expectedChapter}'")
            }
        }
    }

    @Test
    fun `Spanish paraphrases share no content word with their answer pages`() {
        requireBooks()
        val text = store.bookText(spanish)
        val starts = store.db.query("SELECT char_start FROM page WHERE book_id = ? ORDER BY page_no", listOf(spanish)) { it.int(1) }
        fun page(p: Int) = text.substring(starts[p - 1], if (p < starts.size) starts[p] else text.length)
        fun stems(s: String) = KeywordAnalysis.terms(s, "es", Int.MAX_VALUE).filter { it.length > 2 }.toSet()
        val sharing = questions(sets[0]).filter { it.kind == "paraphrase" }.mapNotNull { q ->
            val shared = stems(q.query) intersect q.expectedPages.flatMap { stems(page(it)) }.toSet()
            if (shared.isEmpty()) null else "${q.id} shares $shared with its answer"
        }
        assertTrue(sharing.isEmpty(), sharing.joinToString("; "))
    }

    private fun run(model: String?, embedder: rag.embed.Embedder?, modes: List<Mode>): List<String> = sets.flatMap { set ->
        val searcher = Searcher(store, embedder, defaultLanguage = set.language, keywordsOnModelMismatch = true)
        if (embedder != null) rag.CandidateDump.write(set.name, searcher, questions(set), null, set.book())
        Evaluation.summarize(Evaluation.run(searcher, questions(set), modes, 5, null, set.book()), k = 5).map { s ->
            "${model ?: "-"}\t${set.name}\t${s.mode.name.lowercase()}\t%.2f\t%.2f\t%.2f\t%s".format(s.recall, s.mrr, s.chapterRecall, s.recallByKind)
        }
    }

    private fun report(rows: List<String>) {
        rows.forEach(::println)
        File("build/multilingual-eval.tsv").appendText(rows.joinToString("\n", postfix = "\n"))
    }

    @Test
    fun `keyword search on every set`() {
        requireBooks()
        val rows = run(null, null, listOf(Mode.LEXICAL))
        report(rows)
        // Keyword questions are answered by keywords: the Spanish ones through the Spanish stemmer.
        val spanishKeyword = Evaluation.summarize(Evaluation.run(Searcher(store, null, defaultLanguage = "es"), questions(sets[0]), listOf(Mode.LEXICAL), 5, null, spanish), 5)
            .single().recallByKind.getValue("keyword")
        assertTrue(spanishKeyword >= SPANISH_KEYWORD_FLOOR, "Spanish keyword recall@5 $spanishKeyword")
    }

    @Test
    @Tag("ollama")
    fun `one model on every set, with Ollama`() {
        requireBooks()
        assumeTrue(System.getenv("RAG_OLLAMA") == "1", "needs RAG_OLLAMA=1")
        // An ONNX build through this project's runtime (RAG_EVAL_ONNX), or Ollama with the known prefixes and the tag kept
        // ("qwen3-embedding:0.6b"): Ollama needs it to find the model.
        val embedder = rag.onnxEvalEmbedder()
            ?: (System.getenv("RAG_EVAL_MODEL") ?: EmbeddingModel.DEFAULT.name).let { OllamaEmbedder(EmbeddingModel.forName(it).copy(name = it), baseUrl = rag.evalUrl()) }
        val model = embedder.model
        val dim = if (System.getenv("RAG_EVAL_DIM").isNullOrBlank()) embedder.dim else rag.evalDim(embedder)
        val t = System.nanoTime()
        listOf(compose, spanish).forEach { Indexer(store).embed(it, embedder, embedDim = dim, add = true) }
        val seconds = (System.nanoTime() - t) / 1e9
        val rows = run(model, embedder, listOf(Mode.VECTOR, Mode.HYBRID))
        report(listOf("$model\tembedding\t${dim}d\t%.0f s".format(seconds)) + rows.map { it.replaceFirst("\t", "@${dim}d\t") })
        if (model != EmbeddingModel.DEFAULT.name) return
        val hybrid = rows.map { it.split('\t') }.filter { it[2] == "hybrid" }.associate { it[1] to it[3].toDouble() }
        DEFAULT_HYBRID_FLOORS.forEach { (set, floor) -> assertTrue(hybrid.getValue(set) >= floor - 1e-9, "$set hybrid recall@5 ${hybrid[set]}") }
    }

    private companion object {
        /** Measured 2026-11-28 (lexical): Spanish keyword 1.00, paraphrase 0.00; see SPEC §19.4. */
        const val SPANISH_KEYWORD_FLOOR = 1.0

        /** Measured 2026-11-28 with embeddinggemma at full dimension (SPEC §19.4): hybrid recall@5 per set. */
        // Phase 13 step 1 (2026-12-09), the larger sets (hp6-es 40, cross 20 each, compose 60), embeddinggemma at full size.
        val DEFAULT_HYBRID_FLOORS = mapOf("hp6-es" to 0.575, "cross-es-en" to 0.75, "cross-en-es" to 0.85, "compose" to 0.766)
    }
}
