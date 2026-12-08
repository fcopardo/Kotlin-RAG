package rag.sentencepiece

import rag.embed.Encoding
import rag.embed.Tokenizer
import java.io.File

/**
 * A SentencePiece tokenizer as Hugging Face's `tokenizers` runs it from a tokenizer.json (SPEC §20.1): same ids,
 * checked against its output. Pure Kotlin, for the JVM and Android.
 *
 * Pipeline per text:
 * 1. Split the raw text on added tokens ([AddedTokens]); an added token is its id.
 * 2. Each other segment: Unigram: [PrecompiledCharsmap.normalize], collapse runs of spaces, then Metaspace (spaces
 *    become `▁`, `▁` is prepended when missing, a word starts at each `▁`), each word through [UnigramModel]. BPE: spaces
 *    become `▁`, the whole segment through [BpeModel]. An empty segment gives no ids.
 * 3. Keep the first `maxLength - 2` ids, then wrap them in `bos … eos`.
 */
class SentencePieceTokenizer(private val model: SpmModel) : Tokenizer {
    override val maxLength: Int get() = model.maxLength

    private val added = AddedTokens(model.added)
    private val charsmap = model.charsmap?.let(::PrecompiledCharsmap)
    private val unigram = if (model.kind == SpmKind.UNIGRAM) UnigramModel(model.pieces, model.scores, model.unkId) else null
    private val bpe = if (model.kind == SpmKind.BPE) BpeModel(model.pieces, model.merges, model.unkId, model.byteFallback) else null

    override fun encode(text: String): Encoding {
        val ids = ids(text)
        val kept = if (ids.size > maxLength - 2) ids.subList(0, maxLength - 2) else ids
        val all = LongArray(kept.size + 2)
        all[0] = model.bosId.toLong()
        kept.forEachIndexed { i, id -> all[i + 1] = id.toLong() }
        all[all.size - 1] = model.eosId.toLong()
        return Encoding(all, LongArray(all.size) { 1L })
    }

    /** The ids of [text] without the special tokens and without truncation. */
    fun ids(text: String): List<Int> {
        val out = ArrayList<Int>()
        for (segment in added.split(text)) {
            if (segment.addedId != null) out += segment.addedId else encodeSegment(segment.text, out)
        }
        return out
    }

    /** The pieces of [text], for tests and debugging. */
    fun pieces(text: String): List<String> = ids(text).map { model.pieces.getOrElse(it) { "#$it" } }

    private fun encodeSegment(text: String, out: MutableList<Int>) {
        if (unigram != null) {
            var n = charsmap?.normalize(text) ?: text
            if (model.collapseSpaces) n = SPACES.replace(n, " ")
            if (n.isEmpty()) return
            n = n.replace(' ', META)
            if (!n.startsWith(META)) n = META + n
            var start = 0
            for (i in 1..n.length) {
                if (i == n.length || n[i] == META) {
                    unigram.encode(n.substring(start, i)).forEach { out += it }
                    start = i
                }
            }
        } else {
            val n = if (model.spaceToMeta) text.replace(' ', META) else text
            if (n.isEmpty()) return
            bpe!!.encode(n).forEach { out += it }
        }
    }

    companion object {
        private const val META = '▁'
        private val SPACES = Regex(" {2,}")

        fun load(tokenizerJson: File) = SentencePieceTokenizer(TokenizerJson.load(tokenizerJson))
    }
}
