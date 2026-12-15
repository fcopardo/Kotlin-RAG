package rag.search

import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import rag.epub.TestEpubs
import rag.epub.TestEpubs.Doc
import rag.epub.TestEpubs.Toc
import rag.index.Indexer
import rag.platform.jvm.index
import rag.store.SqliteStore
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** Boilerplate chapters get the front-matter weight in search (Phase 14 part 4a, SPEC §22). */
@Timeout(60)
class BoilerplateWeightTest {

    @TempDir
    lateinit var dir: File

    private val crossing = "The army made the river crossing at dawn, before the enemy woke and long before the scouts returned to camp."

    /** An imprint first (boilerplate by title), a short typed colophon last, and a middle chapter called "Colophon". */
    private fun book(): File {
        val docs = listOf(Doc("imprint.xhtml", "<h1>Imprint</h1><p>River crossing, river crossing.</p>")) +
            (1..8).map { i ->
                val text = when (i) {
                    3 -> crossing
                    5 -> "Bridges and fords: one river crossing in the north."
                    else -> "Chapter $i talks about supplies, roads and the weather of the season number $i."
                }
                Doc("ch$i.xhtml", "<h1>${if (i == 5) "Colophon" else "Chapter $i"}</h1><p>$text</p>")
            } + Doc("end.xhtml", """<section epub:type="colophon"><h1>About the type</h1><p>River crossing set in Garamond, river crossing.</p></section>""")
        val toc = listOf(Toc("Imprint", "imprint.xhtml")) +
            (1..8).map { Toc(if (it == 5) "Colophon" else "Chapter $it", "ch$it.xhtml") } + Toc("About the type", "end.xhtml")
        return TestEpubs.build(File(dir, "book.epub"), docs, toc)
    }

    private fun texts(searcher: Searcher) =
        searcher.search("river crossing", 10, mode = Mode.LEXICAL).filter { it.summary == null }.map { it.paragraph.text }

    @Test
    fun `content ranks above boilerplate with the same match, and the middle Colophon is content`() {
        SqliteStore(File(dir, "db").path).use { store ->
            val bookId = Indexer(store).index(book()).bookId
            assertEquals(setOf(1, 10), store.boilerplateChapters(bookId))

            val off = texts(Searcher(store, null, frontMatterWeight = 1.0))
            val on = texts(Searcher(store, null))
            val boilerplate = setOf("River crossing, river crossing.", "River crossing set in Garamond, river crossing.")
            assertEquals(off.toSet(), on.toSet(), "the same paragraphs are found")
            assertEquals(4, on.size)
            // Without the weight a boilerplate paragraph leads; with it, the two content paragraphs lead.
            assertEquals(true, off.first() in boilerplate, off.toString())
            assertEquals(setOf(crossing, "Bridges and fords: one river crossing in the north."), on.take(2).toSet(), on.toString())
            assertEquals(boilerplate, on.drop(2).toSet(), on.toString())
        }
    }

    @Test
    fun `a book without boilerplate searches exactly as with the weight off`() {
        val docs = (1..4).map { Doc("ch$it.xhtml", "<h1>Chapter $it</h1><p>${if (it % 2 == 0) crossing else "River crossing, river crossing $it."}</p>") }
        val file = TestEpubs.build(File(dir, "plain.epub"), docs, (1..4).map { Toc("Chapter $it", "ch$it.xhtml") })
        SqliteStore(File(dir, "plain.db").path).use { store ->
            val bookId = Indexer(store).index(file).bookId
            assertEquals(emptySet(), store.boilerplateChapters(bookId))
            assertEquals(texts(Searcher(store, null, frontMatterWeight = 1.0)), texts(Searcher(store, null)))
        }
    }
}
