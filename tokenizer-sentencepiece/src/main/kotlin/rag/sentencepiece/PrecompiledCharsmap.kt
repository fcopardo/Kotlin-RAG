package rag.sentencepiece

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * SentencePiece's precompiled normalization map (the `Precompiled` normalizer of a tokenizer.json, nmt_nfkc for XLM-R),
 * as the `spm_precompiled` crate reads it (SPEC §20.1): a double-array trie (darts-clone) from UTF-8 byte sequences to
 * offsets of replacement strings.
 *
 * Construction rules (failures: IllegalArgumentException `bad precompiled charsmap`):
 * 1. Bytes 0..3 of [blob]: `trieSize`, unsigned 32-bit little-endian, a count of bytes. It must be a multiple of 4
 *    and `4 + trieSize <= blob.size`.
 * 2. Bytes `4 until 4 + trieSize`: the trie's units, `trieSize / 4` of them, each unsigned 32-bit little-endian
 *    (kept as an IntArray; the bit operations below work on its 32 bits).
 * 3. The rest: the replacement strings, UTF-8, each ended by a 0 byte (kept as a ByteArray).
 */
class PrecompiledCharsmap(blob: ByteArray) {
    private val units: IntArray
    private val strings: ByteArray

    init {
        require(blob.size >= 4) { "bad precompiled charsmap" }
        val bb = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN)
        val trieSize = bb.getInt(0).toLong() and 0xFFFFFFFFL
        require(trieSize % 4 == 0L && 4 + trieSize <= blob.size) { "bad precompiled charsmap" }
        units = IntArray((trieSize / 4).toInt()) { bb.getInt(4 + it * 4) }
        strings = blob.copyOfRange(4 + trieSize.toInt(), blob.size)
    }

    private fun hasLeaf(u: Int) = (u ushr 8) and 1 == 1
    private fun value(u: Int) = u and 0x7FFFFFFF
    private fun label(u: Int) = u and (0x80000000.toInt() or 0xFF)
    private fun offset(u: Int) = (u ushr 10) shl ((u and (1 shl 9)) ushr 6)

    /**
     * The values of the trie's keys that are prefixes of [key], shortest first. With `u` a unit:
     * `hasLeaf(u) = (u ushr 8) and 1 == 1`, `value(u) = u and 0x7FFFFFFF`, `label(u) = u and (0x80000000 or 0xFF)` (as Int),
     * `offset(u) = (u ushr 10) shl ((u and (1 shl 9)) ushr 6)`.
     * ```
     * var node = 0
     * node = node xor offset(units[node])
     * for each byte b of key (as 0..255):
     *     if b == 0: stop
     *     node = node xor b
     *     if node is outside units: stop
     *     val u = units[node]
     *     if label(u) != b: stop
     *     node = node xor offset(u)
     *     if hasLeaf(u) and node is inside units: add value(units[node]) to the results
     * ```
     */
    fun commonPrefixSearch(key: ByteArray): IntArray {
        val results = ArrayList<Int>()
        if (units.isEmpty()) return IntArray(0)
        var node = offset(units[0])            // 0 xor offset(units[0])
        for (byte in key) {
            val b = byte.toInt() and 0xFF
            if (b == 0) break
            node = node xor b
            if (node !in units.indices) break
            val u = units[node]
            if (label(u) != b) break
            node = node xor offset(u)
            if (hasLeaf(u) && node in units.indices) results += value(units[node])
        }
        return results.toIntArray()
    }

    /**
     * The replacement for [chunk], or null: `r = commonPrefixSearch(chunk as UTF-8)`; empty gives null; otherwise the
     * replacement strings' bytes from index `r[0]` up to, not including, the next 0 byte (or the end), decoded as UTF-8.
     * (`r[0]` is the shortest matching key, as in `spm_precompiled`.)
     */
    fun transform(chunk: String): String? {
        val r = commonPrefixSearch(chunk.toByteArray(Charsets.UTF_8))
        if (r.isEmpty()) return null
        var end = r[0]; while (end < strings.size && strings[end] != 0.toByte()) end++
        return String(strings, r[0], end - r[0], Charsets.UTF_8)
    }

    /**
     * [text] normalized, grapheme by grapheme (`java.text.BreakIterator.getCharacterInstance(Locale.ROOT)`):
     * 1. A grapheme shorter than 6 bytes in UTF-8 whose [transform] is not null becomes that replacement.
     * 2. Otherwise each code point of the grapheme becomes its own [transform], or stays itself when that is null.
     */
    fun normalize(text: String): String {
        val out = StringBuilder(text.length)
        val it = java.text.BreakIterator.getCharacterInstance(java.util.Locale.ROOT)
        it.setText(text)
        var start = it.first()
        var end = it.next()
        while (end != java.text.BreakIterator.DONE) {
            val g = text.substring(start, end)
            val whole = if (g.toByteArray(Charsets.UTF_8).size < 6) transform(g) else null
            if (whole != null) out.append(whole)
            else {
                var i = 0
                while (i < g.length) {
                    val cp = g.codePointAt(i)
                    val c = String(Character.toChars(cp))
                    out.append(transform(c) ?: c)
                    i += Character.charCount(cp)
                }
            }
            start = end
            end = it.next()
        }
        return out.toString()
    }
}
