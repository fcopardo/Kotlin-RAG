package rag.index

import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import rag.embed.FakeEmbedder
import rag.platform.jvm.index
import rag.search.Searcher
import rag.store.SqliteStore
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [Indexer.embed] with a limit (Phase 12 step 7): chunk by chunk gives what one call gives. */
@Timeout(120)
class EmbedLimitTest {
    @TempDir
    lateinit var tmp: File

    private val epub = File("src/test/resources/epub/sun-tzu_the-art-of-war_lionel-giles.epub")

    @Test
    fun `chunks resume until complete, and search the same`() {
        val whole = SqliteStore(File(tmp, "whole.db").path)
        val chunked = SqliteStore(File(tmp, "chunked.db").path)
        val id = Indexer(whole).index(epub).bookId
        assertEquals(id, Indexer(chunked).index(epub).bookId)
        val once = Indexer(whole).embed(id, FakeEmbedder())

        val embedder = FakeEmbedder()
        val results = generateSequence { Indexer(chunked).embed(id, embedder, add = true, limit = 100) }
            .takeWhileInclusive { it.status != "complete" }.toList()
        assertTrue(results.size > 3, "${results.size} calls")
        assertTrue(results.dropLast(1).all { it.status == "partial" && it.embedded == 100 }, results.toString())
        assertEquals("complete", results.last().status)
        assertEquals(once.embedded, results.sumOf { it.embedded })
        assertEquals("partial", results.first().status)
        assertTrue(embedder.documentCalls.all { it.size <= 32 }, "batches stay within the batch size")
        assertEquals("complete", chunked.book(id)!!.model("fake-bow")!!.status)

        for (q in listOf("deception", "the general who wins a battle", "spies")) {
            val a = Searcher(whole, FakeEmbedder()).search(q, 5).map { it.paragraph.unitKey }
            val b = Searcher(chunked, FakeEmbedder()).search(q, 5).map { it.paragraph.unitKey }
            assertEquals(a, b, q)
        }
        whole.close(); chunked.close()
    }

    private fun <T> Sequence<T>.takeWhileInclusive(p: (T) -> Boolean) = sequence {
        for (x in this@takeWhileInclusive) { yield(x); if (!p(x)) break }
    }
}
