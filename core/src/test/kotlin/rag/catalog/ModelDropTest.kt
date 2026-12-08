package rag.catalog

import org.junit.jupiter.api.Timeout
import rag.store.BookModel
import rag.store.BookRow
import kotlin.test.Test
import kotlin.test.assertEquals

/** [ModelSwitch.droppable] (Phase 12 step 7d). */
@Timeout(10)
class ModelDropTest {
    private fun book(id: Long, language: String, vararg m: Pair<String, String>) =
        BookRow(id, "sha$id", "Book $id", "toc", null, null, null, "none", "2026-12-08", language = language, models = m.map { (n, s) -> BookModel(n, 512, s) })

    /** English books need "b"; Spanish ones need "b" and "es". */
    private val policy = { b: BookRow -> if (b.language == "es") setOf("b", "es") else setOf("b") }

    @Test
    fun `nothing to drop`() {
        assertEquals(emptyList(), ModelSwitch.droppable(emptyList(), policy))
        assertEquals(emptyList(), ModelSwitch.droppable(listOf(book(1, "en"), book(2, "en", "b" to "complete")), policy))
    }

    @Test
    fun `an old model goes once every book holding it has what it needs`() {
        val done = listOf(book(1, "en", "a" to "complete", "b" to "complete"), book(2, "en", "b" to "complete"))
        assertEquals(listOf("a"), ModelSwitch.droppable(done, policy))
        val midway = listOf(book(1, "en", "a" to "complete", "b" to "complete"), book(2, "en", "a" to "complete", "b" to "partial"))
        assertEquals(emptyList(), ModelSwitch.droppable(midway, policy), "book 2 still searches with a")
    }

    @Test
    fun `a partial old model and several old models`() {
        val books = listOf(
            book(1, "en", "a" to "partial", "b" to "complete", "c" to "complete"),
            book(2, "en", "c" to "complete", "b" to "complete"),
        )
        assertEquals(listOf("a", "c"), ModelSwitch.droppable(books, policy))
    }

    @Test
    fun `a model one language still needs stays, and a book that lacks one of its models blocks only what it holds`() {
        val books = listOf(
            book(1, "es", "es" to "complete", "b" to "complete", "a" to "complete"),
            book(2, "en", "es" to "complete", "b" to "complete"),
            book(3, "es", "b" to "complete", "es" to "partial", "x" to "complete"),
        )
        // "es" is needed by Spanish books; "a" only in book 1, which is complete; "x" in book 3, which isn't.
        assertEquals(listOf("a"), ModelSwitch.droppable(books, policy))
    }

    @Test
    fun `books without vectors need nothing from the old models, and needed is asked once per book`() {
        var calls = 0
        val counting = { b: BookRow -> calls++; policy(b) }
        val books = listOf(book(1, "en"), book(2, "en", "a" to "complete", "b" to "complete"), book(3, "en", "a" to "complete", "b" to "complete"))
        assertEquals(listOf("a"), ModelSwitch.droppable(books, counting))
        assertEquals(true, calls <= 3, "needed called $calls times for 3 books")
    }

    @Test
    fun `with keyword search only, every stored model can go`() {
        val books = listOf(book(1, "en", "a" to "complete"), book(2, "en", "b" to "partial"))
        assertEquals(listOf("a", "b"), ModelSwitch.droppable(books, { emptySet() }))
    }
}
