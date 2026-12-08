package rag.sentencepiece

import org.junit.jupiter.api.Timeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** [BpeModel] (Phase 12 step 4e). Merges by rank: a+b (0), b+c (1), ab+c (2), ▁+a (3). */
@Timeout(10)
class BpeModelTest {
    private val pieces = arrayOf(
        "<unk>", "a", "b", "c", "ab", "bc", "abc", "▁", "▁a", "<0xC3>", "<0xA9>", "<0xF0>", "<0x9F>", "<0x98>", "<0x80>",
    )
    private val merges = listOf("a" to "b", "b" to "c", "ab" to "c", "▁" to "a")
    private val model = BpeModel(pieces, merges, unkId = 0, byteFallback = true)

    private fun enc(w: String, m: BpeModel = model) = m.encode(w).toList()

    @Test
    fun `merges by rank`() {
        assertEquals(listOf(6), enc("abc"))       // a+b first (rank 0), then ab+c
        assertEquals(listOf(5, 1), enc("bca"))
        assertEquals(listOf(7, 4), enc("▁ab"))    // a+b (0) before ▁+a (3), then ▁+ab has no merge
        assertEquals(listOf(8), enc("▁a"))
        assertEquals(listOf(1, 4), enc("aab"))
        assertEquals(listOf(4, 4), enc("abab"))
        assertEquals(listOf(1), enc("a"))
        assertEquals(emptyList(), enc(""))
    }

    @Test
    fun `the leftmost of equal ranks merges first`() {
        // "abc" in "abcbc": a+b at 0 (rank 0) first, then ab+c (2) vs b+c at 3 (1): b+c first, then ab+c.
        assertEquals(listOf(6, 5), enc("abcbc"))
        // "bab": b+a has no merge; a+b at 1 → b, ab.
        assertEquals(listOf(2, 4), enc("bab"))
    }

    @Test
    fun `bytes for characters without a piece`() {
        assertEquals(listOf(9, 10), enc("é"))
        assertEquals(listOf(11, 12, 13, 14), enc("😀"))
        assertEquals(listOf(4, 9, 10, 3), enc("abéc"))
    }

    @Test
    fun `unknown characters, one unk per run`() {
        assertEquals(listOf(0), enc("zz"))
        assertEquals(listOf(0, 1, 0), enc("zaz"))
        assertEquals(listOf(0), enc("ñ"))           // byte pieces <0xC3> exists, <0xB1> doesn't: unknown
        val noUnk = BpeModel(pieces, merges, unkId = -1, byteFallback = false)
        assertEquals(listOf(4), enc("zab", noUnk))
        assertEquals(listOf(0), enc("é", BpeModel(pieces, merges, unkId = 0, byteFallback = false)))
    }

    @Test
    fun `a merge outside the vocabulary is refused`() {
        val e = assertFailsWith<IllegalArgumentException> { BpeModel(pieces, listOf("a" to "x"), 0, true) }
        assertEquals("merge a x is not in the vocabulary", e.message)
        assertFailsWith<IllegalArgumentException> { BpeModel(pieces, listOf("c" to "a"), 0, true) }  // "ca" isn't a piece
    }

    @Test
    fun `long words in n log n`() {
        val word = "abc".repeat(7_000)
        val t0 = System.nanoTime()
        val ids = model.encode(word)
        val ms = (System.nanoTime() - t0) / 1e6
        assertEquals(7_000, ids.size)
        assertTrue(ids.all { it == 6 })
        assertTrue(ms < 1_000, "took $ms ms")
    }
}
