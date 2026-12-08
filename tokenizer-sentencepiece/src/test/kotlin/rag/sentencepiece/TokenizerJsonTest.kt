package rag.sentencepiece

import org.junit.jupiter.api.Timeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** [TokenizerJson] (Phase 12 step 4, Claude's part): the two pipelines read, anything else refused. */
@Timeout(60)
class TokenizerJsonTest {
    private fun load(json: String) = TokenizerJson.load(json.byteInputStream())

    private val post = """"post_processor": {"type": "TemplateProcessing", "single": [{"SpecialToken": {"id": "<s>", "type_id": 0}},
        {"Sequence": {"id": "A", "type_id": 0}}, {"SpecialToken": {"id": "</s>", "type_id": 0}}],
        "special_tokens": {"<s>": {"id": "<s>", "ids": [0]}, "</s>": {"id": "</s>", "ids": [2]}}}"""
    private val unigram = """{"added_tokens": [{"id": 0, "content": "<s>", "normalized": false}],
        "normalizer": {"type": "Replace", "pattern": {"Regex": " {2,}"}, "content": " "},
        "pre_tokenizer": {"type": "Metaspace", "replacement": "▁", "add_prefix_space": true, "prepend_scheme": "always"},
        $post, "truncation": {"max_length": 128},
        "model": {"type": "Unigram", "unk_id": 1, "vocab": [["<s>", 0.0], ["<unk>", 0.0], ["</s>", 0.0], ["▁a", -1.5]]}}"""

    @Test
    fun `a small Unigram tokenizer`() {
        val m = load(unigram)
        assertEquals(SpmKind.UNIGRAM, m.kind)
        assertEquals(listOf("<s>", "<unk>", "</s>", "▁a"), m.pieces.toList())
        assertEquals(-1.5, m.scores[3])
        assertEquals(listOf(AddedToken("<s>", 0)), m.added)
        assertTrue(m.collapseSpaces && m.metaspace && !m.spaceToMeta && m.charsmap == null)
        assertEquals(listOf(1, 0, 2, 128), listOf(m.unkId, m.bosId, m.eosId, m.maxLength))
    }

    @Test
    fun `what isn't one of the two pipelines is refused`() {
        fun refused(json: String, what: String) {
            val e = assertFailsWith<IllegalArgumentException> { load(json) }
            assertTrue(e.message!!.startsWith("unsupported tokenizer.json: $what"), e.message)
        }
        refused(unigram.replace("\"Unigram\"", "\"WordLevel\""), "model WordLevel")
        refused(unigram.replace("\"Regex\": \" {2,}\"", "\"Regex\": \"x\""), "normalizer")
        refused(unigram.replace("\"Metaspace\"", "\"Whitespace\""), "pre_tokenizer")
        refused(unigram.replace("\"normalized\": false", "\"normalized\": true"), "normalized added token <s>")
        refused(unigram.replace("\"normalized\": false", "\"normalized\": false, \"single_word\": true"), "single_word added token <s>")
        refused(unigram.replace("\"type\": \"TemplateProcessing\"", "\"type\": \"RobertaProcessing\""), "post_processor RobertaProcessing")
    }

    @Test
    fun `XLM-R's and Gemma's tokenizer json`() {
        val x = TokenizerJson.load(TestData.tokenizerJson(TestData.XLMR))
        assertEquals(SpmKind.UNIGRAM, x.kind)
        assertEquals(250_002, x.pieces.size)
        assertEquals(listOf(3, 0, 2, 512), listOf(x.unkId, x.bosId, x.eosId, x.maxLength))
        assertEquals(237_539, x.charsmap!!.size)
        assertTrue(x.collapseSpaces && x.metaspace && !x.byteFallback)
        assertEquals(5, x.added.size)
        assertEquals(AddedToken("<mask>", 250_001, lstrip = true), x.added.single { it.content == "<mask>" })

        val g = TokenizerJson.load(TestData.tokenizerJson(TestData.GEMMA))
        assertEquals(SpmKind.BPE, g.kind)
        assertEquals(262_144, g.pieces.size)
        assertEquals(514_906, g.merges.size)
        assertEquals(listOf(3, 2, 1, 2048), listOf(g.unkId, g.bosId, g.eosId, g.maxLength))
        assertTrue(g.spaceToMeta && g.byteFallback && !g.metaspace && g.charsmap == null)
        assertEquals(6_415, g.added.size)
        assertEquals(AddedToken("\n\n", 108), g.added.single { it.content == "\n\n" })
    }
}
