package rag.sentencepiece

/** A piece of raw text: plain text to tokenize ([addedId] null), or an added token's matched text and id. */
data class Segment(val text: String, val addedId: Int?)

/**
 * A tokenizer.json added token. [lstrip]: whitespace right before it is part of its match; [rstrip]: whitespace right
 * after it is (XLM-R's `<mask>` has lstrip).
 */
data class AddedToken(val content: String, val id: Int, val lstrip: Boolean = false, val rstrip: Boolean = false)

/**
 * Splits raw text on a tokenizer's added tokens, as Hugging Face's `tokenizers` does for tokens that aren't normalized
 * (SPEC §20.1). Gemma has 6,415 of them, among them runs of newlines and tabs, so this runs on every paragraph.
 *
 * Construction: tokens with empty content are ignored; when two tokens have the same content, the first listed wins.
 * Keep a map from each token's first character to its tokens, longest first, so a lookup only tries tokens that can
 * match.
 */
class AddedTokens(tokens: List<AddedToken>) {
    private val byFirst: Map<Char, List<AddedToken>>

    init {
        val seen = HashSet<String>()
        val kept = ArrayList<AddedToken>()
        for (t in tokens) {
            if (t.content.isNotEmpty() && seen.add(t.content)) {
                kept += t
            }
        }
        byFirst = kept.groupBy { it.content[0] }
            .mapValues { (_, l) -> l.sortedByDescending { it.content.length } }
    }

    /**
     * Rules (leftmost-longest):
     * 1. Scan [text] from index 0. At index `i`, among the tokens whose content occurs in [text] starting at `i`, take
     *    the longest. If there is one, its match is `start = i`, `end = i + content.length`, then:
     *    - lstrip: while `start` is after the end of the previous match and `text[start - 1].isWhitespace()`, `start--`;
     *    - rstrip: while `end < text.length` and `text[end].isWhitespace()`, `end++`.
     *    Emit the plain text from the end of the previous match to `start` as `Segment(<that text>, null)`, unless it is
     *    empty; then `Segment(text.substring(start, end), <id>)`; continue at `end`.
     * 2. If no token starts at `i`, go on to `i + 1` (indices are UTF-16 chars, as in [String]).
     * 3. At the end, emit the remaining plain text as `Segment(<text>, null)` unless it is empty.
     * An empty [text] gives an empty list; a text with no added tokens gives one plain segment.
     * Linear in the text length times the candidates per first character; 100,000 characters take well under a second.
     */
    fun split(text: String): List<Segment> {
        val out = ArrayList<Segment>()
        var prevEnd = 0
        var i = 0
        while (i < text.length) {
            val t = byFirst[text[i]]?.firstOrNull { text.startsWith(it.content, i) }
            if (t == null) {
                i++
                continue
            }
            var start = i
            var end = i + t.content.length
            if (t.lstrip) {
                while (start > prevEnd && text[start - 1].isWhitespace()) start--
            }
            if (t.rstrip) {
                while (end < text.length && text[end].isWhitespace()) end++
            }
            if (start > prevEnd) {
                out += Segment(text.substring(prevEnd, start), null)
            }
            out += Segment(text.substring(start, end), t.id)
            prevEnd = end
            i = end
        }
        if (prevEnd < text.length) {
            out += Segment(text.substring(prevEnd), null)
        }
        return out
    }
}
