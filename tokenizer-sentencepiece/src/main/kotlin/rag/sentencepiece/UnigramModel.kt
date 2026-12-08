package rag.sentencepiece

/**
 * Unigram segmentation (SPEC §20.1), as Hugging Face's `Unigram.encode_optimized`: the most probable split of a word
 * into vocabulary pieces, found by Viterbi over code points.
 *
 * Construction: a map from piece to id (pieces in id order; for a repeated piece the first id wins; empty pieces are
 * left out), `maxPieceLength` = the longest piece in code points, and `unkScore = min(scores) - 10.0`.
 *
 * @param pieces piece `i` has id `i`; [scores] are their log probabilities.
 * @param unkId the unknown piece's id.
 */
class UnigramModel(pieces: Array<String>, scores: DoubleArray, private val unkId: Int) {
    private val ids = HashMap<String, Int>()
    private val scoreArr: DoubleArray = scores
    private val maxPieceLength: Int
    private val unkScore: Double

    init {
        var longest = 0
        pieces.forEachIndexed { i, p ->
            if (p.isNotEmpty() && p !in ids) {
                ids[p] = i
                longest = maxOf(longest, p.codePointCount(0, p.length))
            }
        }
        maxPieceLength = longest
        unkScore = (scores.minOrNull() ?: 0.0) - 10.0
    }

    /**
     * The ids of [word] (already normalized and pre-tokenized), best path first to last. With `n` code points and,
     * for each end position `e` in `0..n`, a best node (score, start, id; `e = 0` has score 0 and nothing else set):
     * ```
     * for s in 0 until n (code point positions), skipping positions no node ends at (s > 0 and best[s] unset):
     *     var single = false
     *     for len in 1..min(maxPieceLength, n - s), ascending:
     *         piece = code points s until s + len
     *         id = the piece's id, or skip this len when it has none
     *         candidate = best[s].score + scores[id]
     *         if best[s + len] is unset or candidate > best[s + len].score: best[s + len] = (candidate, s, id)
     *         if len == 1: single = true
     *     if not single:
     *         candidate = best[s].score + unkScore
     *         if best[s + len] is unset or candidate > best[s + 1].score: best[s + 1] = (candidate, s, unkId)
     * walk back from n through each node's start, collecting ids, and reverse them
     * then fuse: consecutive unkId ids become one unkId
     * ```
     * Ties keep the earlier candidate (strictly greater replaces). An empty word gives an empty array.
     */
    fun encode(word: String): IntArray {
        val cps = word.codePoints().toArray()
        val n = cps.size
        if (n == 0) return IntArray(0)

        val bestScore = DoubleArray(n + 1)
        val bestStart = IntArray(n + 1) { -1 }
        val bestId = IntArray(n + 1)

        bestStart[0] = 0 // position 0 is "set" with score 0

        for (s in 0 until n) {
            if (bestStart[s] < 0) continue

            var single = false
            val sb = StringBuilder()
            for (len in 1..minOf(maxPieceLength, n - s)) {
                sb.appendCodePoint(cps[s + len - 1])
                val id = ids[sb.toString()] ?: continue
                val candidate = bestScore[s] + scoreArr[id]
                if (bestStart[s + len] < 0 || candidate > bestScore[s + len]) {
                    bestScore[s + len] = candidate
                    bestStart[s + len] = s
                    bestId[s + len] = id
                }
                if (len == 1) single = true
            }
            if (!single) {
                val candidate = bestScore[s] + unkScore
                if (bestStart[s + 1] < 0 || candidate > bestScore[s + 1]) {
                    bestScore[s + 1] = candidate
                    bestStart[s + 1] = s
                    bestId[s + 1] = unkId
                }
            }
        }

        val path = ArrayList<Int>()
        var e = n
        while (e > 0) {
            path += bestId[e]
            e = bestStart[e]
        }
        path.reverse()

        val out = ArrayList<Int>(path.size)
        for (id in path) {
            if (!(id == unkId && out.isNotEmpty() && out.last() == unkId)) {
                out += id
            }
        }
        return out.toIntArray()
    }
}
