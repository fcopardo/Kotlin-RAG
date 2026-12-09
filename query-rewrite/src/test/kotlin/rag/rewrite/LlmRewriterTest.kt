package rag.rewrite

import org.junit.jupiter.api.Timeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** [LlmRewriter] (Phase 13 step 5, part 5a) with a fake model. */
@Timeout(10)
class LlmRewriterTest {
    private class Fake(var answer: String = "", var fail: Boolean = false) {
        val calls = mutableListOf<Triple<String, String, Int>>()
        fun complete(system: String, prompt: String, maxTokens: Int): String {
            calls += Triple(system, prompt, maxTokens)
            if (fail) throw IllegalStateException("model not pulled")
            return answer
        }
    }

    private val q = "how does the engine remember each widget?"

    @Test
    fun `one call with the fixed prompts and limits`() {
        val f = Fake("a\nb\nc")
        LlmRewriter(f::complete).rewrites(q, 3)
        LlmRewriter(f::complete).hypotheticalAnswer(q)
        assertEquals(
            listOf(
                Triple(LlmRewriter.REWRITE_SYSTEM, LlmRewriter.rewritePrompt(q, 3), 180),
                Triple(LlmRewriter.HYDE_SYSTEM, LlmRewriter.hydePrompt(q), 150),
            ),
            f.calls,
        )
        assertEquals("Write 3 different ways to ask this question, with different words and the same meaning:\n$q", LlmRewriter.rewritePrompt(q, 3))
    }

    @Test
    fun `numbers, bullets, quotes and a preamble are cleaned away`() {
        val f = Fake("Here are three ways to ask it:\n1. What does the runtime keep for each UI routine?\n2) “Why can the toolkit rerun a component?”\n- 'Where is widget state stored'\n\n• How are UI pieces tracked")
        assertEquals(
            listOf("What does the runtime keep for each UI routine?", "Why can the toolkit rerun a component?", "Where is widget state stored"),
            LlmRewriter(f::complete).rewrites(q, 3),
        )
    }

    @Test
    fun `the question itself and repeats are dropped, and n is honoured`() {
        val f = Fake("How does the engine remember each widget\nWhat is kept per widget?\nwhat is KEPT per widget?\nWhere is it stored?\nWhy?")
        assertEquals(listOf("What is kept per widget?", "Where is it stored?"), LlmRewriter(f::complete).rewrites(q, 2))
        assertEquals(listOf("What is kept per widget?", "Where is it stored?", "Why?"), LlmRewriter(f::complete).rewrites(q, 5))
    }

    @Test
    fun `failures and blanks give nothing`() {
        val failing = Fake(fail = true)
        assertEquals(emptyList(), LlmRewriter(failing::complete).rewrites(q, 3))
        assertNull(LlmRewriter(failing::complete).hypotheticalAnswer(q))
        assertNull(LlmRewriter(Fake("   \n ")::complete).hypotheticalAnswer(q))
        val f = Fake("x")
        assertEquals(emptyList(), LlmRewriter(f::complete).rewrites(q, 0))
        assertEquals(emptyList(), f.calls)
    }

    @Test
    fun `the hypothetical answer is the trimmed text`() {
        assertEquals("The composer keeps a slot table.", LlmRewriter(Fake("\n The composer keeps a slot table.  \n")::complete).hypotheticalAnswer(q))
    }
}
