package rag.sentencepiece

/**
 * Byte-pair encoding with byte fallback (SPEC §20.1), as Hugging Face's `BPE` with `fuse_unk` (Gemma's tokenizer).
 *
 * Construction:
 * 1. A map from piece to id (pieces in id order; for a repeated piece the first id wins).
 * 2. For each merge `(a, b)` at index `rank`: `ia`, `ib` and `inew` are the ids of `a`, `b` and `a + b`; if any is
 *    missing, IllegalArgumentException `merge <a> <b> is not in the vocabulary`. Map the pair `(ia, ib)` to
 *    `(rank, inew)`; for a repeated pair the first (lowest rank) wins. Key the map by `ia.toLong() shl 32 or ib.toLong()`.
 *
 * @param unkId the unknown piece's id, or -1 for none.
 * @param byteFallback a character without a piece becomes the pieces of its UTF-8 bytes, `<0x41>`-style.
 */
class BpeModel(pieces: Array<String>, merges: List<Pair<String, String>>, private val unkId: Int, private val byteFallback: Boolean) {
    private val ids = HashMap<String, Int>()
    private val mergeOf = HashMap<Long, Long>()          // (ia shl 32 or ib) -> (rank shl 32 or inew)

    init {
        pieces.forEachIndexed { i, p -> ids.putIfAbsent(p, i) }
        merges.forEachIndexed { rank, (a, b) ->
            val ia = ids[a]; val ib = ids[b]; val inew = ids[a + b]
            require(ia != null && ib != null && inew != null) { "merge $a $b is not in the vocabulary" }
            mergeOf.putIfAbsent(key(ia, ib), (rank.toLong() shl 32) or inew.toLong())
        }
    }

    private fun key(a: Int, b: Int) = (a.toLong() shl 32) or (b.toLong() and 0xFFFFFFFFL)

    /**
     * The ids of [word] (normalized: spaces are already `▁`; the whole segment is one word).
     * 1. Symbols, one per code point `c` (as a String) in order:
     *    - `c` has a piece: its id;
     *    - else, with [byteFallback], if every UTF-8 byte `x` of `c` has the piece `"<0x%02X>".format(x)`: one symbol per
     *      byte, those ids;
     *    - else, when `unkId >= 0`: `unkId`, but a run of consecutive unknown code points becomes ONE `unkId` symbol;
     *    - else the code point is dropped.
     * 2. Merges: repeatedly merge the adjacent pair with the lowest rank (ties: the leftmost pair) into its `inew`, until
     *    no adjacent pair has a merge. Use a priority queue of (rank, position) entries; when an entry comes out, skip it
     *    if its left symbol was merged away, has no right neighbour, or the pair now there no longer gives the same
     *    `inew`; after a merge, queue the new pairs with the left and the right neighbour.
     * 3. The symbols' ids, left to right.
     * Must stay fast for words of thousands of symbols (n log n, not n²): a 20,000-character word in well under a second.
     */
    fun encode(word: String): IntArray {
        // 1. symbols
        val sym = ArrayList<Int>()
        var inUnk = false
        var i = 0
        while (i < word.length) {
            val cp = word.codePointAt(i)
            val c = String(Character.toChars(cp))
            i += Character.charCount(cp)
            val id = ids[c]
            if (id != null) { sym += id; inUnk = false; continue }
            if (byteFallback) {
                val bytes = c.toByteArray(Charsets.UTF_8).map { ids["<0x%02X>".format(it.toInt() and 0xFF)] }
                if (bytes.all { it != null }) { bytes.forEach { sym += it!! }; inUnk = false; continue }
            }
            if (unkId >= 0) { if (!inUnk) sym += unkId; inUnk = true }
        }

        // 2. merges: a doubly linked list over sym, and a queue ordered by (rank, position)
        val n = sym.size
        val id = sym.toIntArray()
        val prev = IntArray(n) { it - 1 }
        val next = IntArray(n) { if (it + 1 < n) it + 1 else -1 }
        val alive = BooleanArray(n) { true }

        val queue = java.util.PriorityQueue<LongArray>(compareBy<LongArray>({ it[0] }, { it[1] }))   // [rank, pos, inew]

        fun push(pos: Int) {
            val nx = next[pos]
            if (nx < 0) return
            val m = mergeOf[key(id[pos], id[nx])] ?: return
            queue += longArrayOf(m ushr 32, pos.toLong(), m and 0xFFFFFFFFL)
        }

        for (p in 0 until n - 1) push(p)

        while (queue.isNotEmpty()) {
            val (rank, posL, inew) = queue.poll().let { Triple(it[0], it[1].toInt(), it[2].toInt()) }
            if (!alive[posL] || next[posL] < 0) continue
            val r = next[posL]
            val m = mergeOf[key(id[posL], id[r])] ?: continue
            if ((m and 0xFFFFFFFFL).toInt() != inew) continue
            id[posL] = inew
            alive[r] = false
            next[posL] = next[r]
            if (next[r] >= 0) prev[next[r]] = posL
            if (prev[posL] >= 0) push(prev[posL])
            push(posL)
        }

        // 3. ids left to right
        return (0 until n).filter { alive[it] }.map { id[it] }.toIntArray()
    }
}
