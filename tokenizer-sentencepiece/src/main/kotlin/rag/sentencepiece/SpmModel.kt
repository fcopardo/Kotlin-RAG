package rag.sentencepiece

/** The model of a SentencePiece tokenizer. */
enum class SpmKind { UNIGRAM, BPE }

/**
 * Everything a [SentencePieceTokenizer] needs, read from a tokenizer.json by [TokenizerJson] (SPEC §20.1). Two
 * pipelines are supported, the ones of the catalog's builds:
 * - Unigram (XLM-R): [charsmap] normalization, then [collapseSpaces]; [metaspace] pre-tokenizing; Viterbi.
 * - BPE (Gemma): [spaceToMeta] normalization; the whole segment is one word; merges with [byteFallback].
 * Both split the raw text on [added] tokens first and wrap the ids in [bosId] … [eosId].
 *
 * @param pieces the vocabulary: piece `i` has id `i`.
 * @param scores Unigram: each piece's log probability; empty for BPE.
 * @param merges BPE: merges in priority order (rank = index); empty for Unigram.
 * @param unkId the unknown token's id, or -1 when there is none.
 * @param added added tokens, matched in the raw text before anything else.
 * @param charsmap the Precompiled normalizer's blob, or null.
 * @param collapseSpaces replace runs of 2 or more spaces with one (after [charsmap]).
 * @param metaspace spaces become `▁`, `▁` is prepended when missing, and words start at each `▁`.
 * @param spaceToMeta spaces become `▁` (BPE).
 * @param maxLength the longest encoding, special tokens included.
 */
class SpmModel(
    val kind: SpmKind,
    val pieces: Array<String>,
    val scores: DoubleArray,
    val merges: List<Pair<String, String>>,
    val unkId: Int,
    val byteFallback: Boolean,
    val added: List<AddedToken>,
    val charsmap: ByteArray?,
    val collapseSpaces: Boolean,
    val metaspace: Boolean,
    val spaceToMeta: Boolean,
    val bosId: Int,
    val eosId: Int,
    val maxLength: Int,
) {
    init {
        require(kind != SpmKind.UNIGRAM || scores.size == pieces.size) { "Unigram needs a score per piece" }
        require(maxLength >= 2) { "maxLength must leave room for the special tokens" }
    }
}
