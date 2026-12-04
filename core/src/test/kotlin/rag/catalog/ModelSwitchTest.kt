package rag.catalog

import org.junit.jupiter.api.Timeout
import rag.store.BookModel
import rag.store.BookRow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** [ModelSwitch.searchModel] (Phase 12 step 7a). */
@Timeout(10)
class ModelSwitchTest {
    private fun book(id: Long, vararg m: Pair<String, String>) =
        BookRow(id, "sha$id", "Book $id", "toc", null, null, null, "none", "2026-12-04", models = m.map { (n, s) -> BookModel(n, 512, s) })

    private val all = { _: String -> true }

    @Test
    fun `no model, no vectors, or the wanted model complete everywhere`() {
        assertNull(ModelSwitch.searchModel(null, listOf(book(1, "a" to "complete")), all))
        assertEquals("b", ModelSwitch.searchModel("b", listOf(book(1), book(2)), all))
        assertEquals("b", ModelSwitch.searchModel("b", emptyList(), all))
        assertEquals("b", ModelSwitch.searchModel("b", listOf(book(1, "a" to "complete", "b" to "complete"), book(2), book(3, "b" to "complete")), all))
    }

    @Test
    fun `the old vectors search until the new ones cover more books`() {
        val midway = listOf(
            book(1, "a" to "complete", "b" to "complete"),
            book(2, "a" to "complete", "b" to "partial"),
            book(3, "a" to "complete"),
        )
        assertEquals("a", ModelSwitch.searchModel("b", midway, all))           // a: 3 books, b: 1
        val almost = listOf(book(1, "a" to "complete", "b" to "complete"), book(2, "a" to "complete", "b" to "complete"), book(3, "b" to "partial"))
        assertEquals("b", ModelSwitch.searchModel("b", almost, all))           // a: 2, b: 2: not more, so b
    }

    @Test
    fun `an old model the device can't open doesn't count`() {
        val midway = listOf(book(1, "a" to "complete"), book(2, "a" to "complete", "b" to "complete"))
        val asked = mutableListOf<String>()
        assertEquals("b", ModelSwitch.searchModel("b", midway) { asked += it; it != "a" })
        assertEquals(listOf("a"), asked)
    }

    @Test
    fun `among old models, the one on most books, then by name`() {
        val books = listOf(
            book(1, "c" to "complete", "d" to "complete"),
            book(2, "c" to "complete", "d" to "complete"),
            book(3, "e" to "complete"),
            book(4, "x" to "partial"),
        )
        assertEquals("c", ModelSwitch.searchModel("x", books, all))
        assertEquals("d", ModelSwitch.searchModel("x", books) { it != "c" })
        assertEquals("e", ModelSwitch.searchModel("x", books) { it == "e" })
    }

    @Test
    fun `partial vectors are not complete`() {
        assertEquals("b", ModelSwitch.searchModel("b", listOf(book(1, "a" to "partial"), book(2, "a" to "partial", "b" to "partial")), all))
    }
}
