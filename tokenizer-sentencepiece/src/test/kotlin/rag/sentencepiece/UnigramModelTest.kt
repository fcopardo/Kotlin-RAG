package rag.sentencepiece

import org.junit.jupiter.api.Timeout
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * [UnigramModel] (Phase 12 step 4d). Scores: ▁ -1, ▁a -2, b -2, ▁ab -3.5, a -2, c -2, ▁abc -6, d -1, dd -2, 😀 -3;
 * unkScore = -6 - 10 = -16.
 */
@Timeout(10)
class UnigramModelTest {
    private val pieces = arrayOf("<unk>", "▁", "▁a", "b", "▁ab", "a", "c", "▁abc", "d", "dd", "😀", "")
    private val scores = doubleArrayOf(0.0, -1.0, -2.0, -2.0, -3.5, -2.0, -2.0, -6.0, -1.0, -2.0, -3.0, -0.5)
    private val model = UnigramModel(pieces, scores, unkId = 0)

    private fun enc(w: String) = model.encode(w).toList()

    @Test
    fun `the most probable split`() {
        assertEquals(listOf(4), enc("▁ab"))          // -3.5 beats ▁a b (-4) and ▁ a b (-5)
        assertEquals(listOf(4, 6), enc("▁abc"))      // ▁ab c -5.5 beats ▁abc -6 and ▁a b c -6
        assertEquals(listOf(5, 3), enc("ab"))
        assertEquals(emptyList(), enc(""))
    }

    @Test
    fun `equal scores keep the first path found`() {
        assertEquals(listOf(9), enc("dd"))            // dd -2 is found from position 0 before d d -2
    }

    @Test
    fun `unknown code points, fused`() {
        assertEquals(listOf(1, 0, 5), enc("▁xa"))
        assertEquals(listOf(1, 0), enc("▁xyz"))
        assertEquals(listOf(0, 1, 0), enc("x▁y"))
    }

    @Test
    fun `code points, not chars`() {
        assertEquals(listOf(1, 10), enc("▁😀"))
        assertEquals(listOf(1, 0), enc("▁😃"))
        assertEquals(listOf(1, 0, 10), enc("▁😃😀"))
    }

    @Test
    fun `a long word stays linear`() {
        val ids = model.encode("▁" + "ab".repeat(20_000))
        // ▁ab (-3.5 beats ▁a b, -4), then each "ab" as a b: 1 + 2 × 19,999 ids.
        assertEquals(39_999, ids.size)
        assertEquals(listOf(4, 5, 3), ids.take(3))
    }
}
