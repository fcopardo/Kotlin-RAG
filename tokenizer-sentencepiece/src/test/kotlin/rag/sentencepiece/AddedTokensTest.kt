package rag.sentencepiece

import org.junit.jupiter.api.Timeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [AddedTokens] (Phase 12 step 4b). */
@Timeout(10)
class AddedTokensTest {
    private val tokens = AddedTokens(
        listOf("<s>" to 0, "</s>" to 2, "\n" to 107, "\n\n" to 108, "\n\n\n" to 109, "ab" to 5, "abc" to 6, "" to 9, "<s>" to 99)
            .map { (c, id) -> AddedToken(c, id) } + listOf(AddedToken("<mask>", 50, lstrip = true), AddedToken("[R]", 51, rstrip = true)),
    )

    private fun show(segments: List<Segment>) = segments.map { s -> (s.addedId?.toString() ?: "text") + ":" + s.text.replace("\n", "\\n") }

    @Test
    fun `plain text`() {
        assertEquals(emptyList(), tokens.split(""))
        assertEquals(listOf("text:hello world"), show(tokens.split("hello world")))
        assertEquals(listOf("text:<s"), show(tokens.split("<s")))
    }

    @Test
    fun `tokens split the text, the longest at the leftmost place`() {
        assertEquals(listOf("0:<s>", "text:hi", "2:</s>"), show(tokens.split("<s>hi</s>")))
        assertEquals(listOf("text:x", "109:\\n\\n\\n", "text:y"), show(tokens.split("x\n\n\ny")))
        assertEquals(listOf("109:\\n\\n\\n", "107:\\n"), show(tokens.split("\n\n\n\n")))
        assertEquals(listOf("text:z", "6:abc", "5:ab"), show(tokens.split("zabcab")))
        assertEquals(listOf("0:<s>", "0:<s>"), show(tokens.split("<s><s>")))
        assertEquals(listOf("text:😀", "0:<s>", "text:é"), show(tokens.split("😀<s>é")))
    }

    @Test
    fun `whitespace taken by lstrip and rstrip tokens`() {
        assertEquals(listOf("text:a", "50:  <mask>", "text: b"), show(tokens.split("a  <mask> b")))
        assertEquals(listOf("50: <mask>"), show(tokens.split(" <mask>")))
        assertEquals(listOf("0:<s>", "50:  <mask>"), show(tokens.split("<s>  <mask>")))
        assertEquals(listOf("text:x", "51:[R] \\n ", "text:y"), show(tokens.split("x[R] \n y")))
        assertEquals(listOf("51:[R]  ", "51:[R]"), show(tokens.split("[R]  [R]")))
    }

    @Test
    fun `thousands of tokens over a long text`() {
        val many = AddedTokens((0 until 6_000).map { AddedToken("<unused$it>", 1_000 + it) } + (1..30).map { AddedToken("\n".repeat(it), it) })
        val text = buildString { repeat(20_000) { append("word ").append(if (it % 7 == 0) "\n\n" else "").append(if (it % 11 == 0) "<unused42>" else "") } }
        val t0 = System.nanoTime()
        val segments = many.split(text)
        val ms = (System.nanoTime() - t0) / 1e6
        assertEquals(text, segments.joinToString("") { it.text })
        assertEquals(20_000 / 11 + 1, segments.count { it.addedId == 1_042 })
        assertEquals((0 until 20_000).count { it % 7 == 0 }, segments.count { it.addedId == 2 })
        assertTrue(ms < 1_000, "took $ms ms")
    }
}
