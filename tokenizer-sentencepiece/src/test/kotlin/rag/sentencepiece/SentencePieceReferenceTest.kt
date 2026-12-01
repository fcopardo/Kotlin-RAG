package rag.sentencepiece

import org.junit.jupiter.api.Timeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The whole pipeline against Hugging Face `tokenizers` (Phase 12 step 4): every one of 188 texts (strings with accents,
 * emoji, CJK, ligatures, full-width forms, whitespace runs and literal special tokens; 80 *Art of War* paragraphs;
 * 42 chunks of this project's code) must give exactly the same ids, special tokens and truncation included.
 */
@Timeout(120)
class SentencePieceReferenceTest {
    private fun check(dir: String, reference: String) {
        val t0 = System.nanoTime()
        val tokenizer = SentencePieceTokenizer.load(TestData.tokenizerJson(dir))
        val loadMs = (System.nanoTime() - t0) / 1e6
        val rows = TestData.rows(reference)
        val wrong = rows.mapNotNull { r ->
            val ids = tokenizer.encode(r.text).ids.map { it.toInt() }
            if (ids == r.ids) null else {
                val at = ids.indices.firstOrNull { it >= r.ids!!.size || ids[it] != r.ids[it] } ?: r.ids!!.size
                "${TestData.show(r.text)}: first difference at $at: ${ids.drop(at).take(5)} expected ${r.ids!!.drop(at).take(5)} " +
                    "(pieces ${tokenizer.pieces(r.text).drop(maxOf(0, at - 2)).take(6)})"
            }
        }
        val t1 = System.nanoTime()
        repeat(5) { rows.forEach { tokenizer.encode(it.text) } }
        val encodeMs = (System.nanoTime() - t1) / 1e6 / 5
        println("$dir: loaded in %.0f ms; ${rows.size} texts encoded in %.0f ms".format(loadMs, encodeMs))
        assertEquals(emptyList(), wrong.take(8), "${wrong.size} of ${rows.size} differ")
        assertTrue(encodeMs < 2_000, "encoding took $encodeMs ms")
    }

    @Test
    fun `XLM-R (snowflake-arctic-embed2) gives tokenizers' ids`() = check(TestData.XLMR, "xlmr")

    @Test
    fun `Gemma (embeddinggemma) gives tokenizers' ids`() = check(TestData.GEMMA, "gemma")
}
