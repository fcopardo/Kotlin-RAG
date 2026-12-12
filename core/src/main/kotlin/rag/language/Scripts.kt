package rag.language

/** The writing systems the language detector tells apart (SPEC §19); everything else is [OTHER]. */
enum class Script { LATIN, HAN, HIRAGANA, KATAKANA, HANGUL, CYRILLIC, ARABIC, GREEK, HEBREW, DEVANAGARI, THAI, OTHER }

/**
 * The [Script] of a character, in plain Kotlin (Phase 15 step 4, replacing `Character.UnicodeScript` in `core`): the
 * same answer as the JDK 21 `Character.UnicodeScript.of(ch.code)` gives for every letter of the Basic Multilingual
 * Plane (U+0000–U+FFFF), mapped by name to [Script], with any script not in [Script] as [Script.OTHER].
 *
 * Design:
 * 1. [RANGES] is a list of inclusive code-point ranges with their script, sorted by start and not overlapping, covering
 *    the BMP code points of the 11 named scripts (characters of other scripts, and unassigned ones, are in no range).
 *    Write it as `IntArray`s or a `List<Triple<Int, Int, Script>>`, one range per line, e.g. `0x0041 to 0x005A`.
 * 2. [of]: binary search [RANGES] for the range holding `ch.code`; [Script.OTHER] when none does.
 * 3. Only a lookup: no Java classes, no regular expressions, no tables built at run time from the JDK.
 */
object Scripts {

    /** Inclusive ranges, sorted, not overlapping: see the design. */
    private val RANGES: List<Triple<Int, Int, Script>> = listOf(
        Triple(0x0041, 0x005A, Script.LATIN),
        Triple(0x0061, 0x007A, Script.LATIN),
        Triple(0x00AA, 0x00AA, Script.LATIN),
        Triple(0x00BA, 0x00BA, Script.LATIN),
        Triple(0x00C0, 0x00D6, Script.LATIN),
        Triple(0x00D8, 0x00F6, Script.LATIN),
        Triple(0x00F8, 0x02B8, Script.LATIN),
        Triple(0x02E0, 0x02E4, Script.LATIN),
        Triple(0x0370, 0x0373, Script.GREEK),
        Triple(0x0375, 0x0377, Script.GREEK),
        Triple(0x037A, 0x037D, Script.GREEK),
        Triple(0x037F, 0x037F, Script.GREEK),
        Triple(0x0384, 0x0384, Script.GREEK),
        Triple(0x0386, 0x0386, Script.GREEK),
        Triple(0x0388, 0x038A, Script.GREEK),
        Triple(0x038C, 0x038C, Script.GREEK),
        Triple(0x038E, 0x03A1, Script.GREEK),
        Triple(0x03A3, 0x03E1, Script.GREEK),
        Triple(0x03F0, 0x03FF, Script.GREEK),
        Triple(0x0400, 0x0484, Script.CYRILLIC),
        Triple(0x0487, 0x052F, Script.CYRILLIC),
        Triple(0x0591, 0x05C7, Script.HEBREW),
        Triple(0x05D0, 0x05EA, Script.HEBREW),
        Triple(0x05EF, 0x05F4, Script.HEBREW),
        Triple(0x0600, 0x0604, Script.ARABIC),
        Triple(0x0606, 0x060B, Script.ARABIC),
        Triple(0x060D, 0x061A, Script.ARABIC),
        Triple(0x061C, 0x061E, Script.ARABIC),
        Triple(0x0620, 0x063F, Script.ARABIC),
        Triple(0x0641, 0x064A, Script.ARABIC),
        Triple(0x0656, 0x066F, Script.ARABIC),
        Triple(0x0671, 0x06DC, Script.ARABIC),
        Triple(0x06DE, 0x06FF, Script.ARABIC),
        Triple(0x0750, 0x077F, Script.ARABIC),
        Triple(0x0870, 0x088E, Script.ARABIC),
        Triple(0x0890, 0x0891, Script.ARABIC),
        Triple(0x0898, 0x08E1, Script.ARABIC),
        Triple(0x08E3, 0x08FF, Script.ARABIC),
        Triple(0x0900, 0x0950, Script.DEVANAGARI),
        Triple(0x0955, 0x0963, Script.DEVANAGARI),
        Triple(0x0966, 0x097F, Script.DEVANAGARI),
        Triple(0x0E01, 0x0E3A, Script.THAI),
        Triple(0x0E40, 0x0E5B, Script.THAI),
        Triple(0x1100, 0x11FF, Script.HANGUL),
        Triple(0x1C80, 0x1C88, Script.CYRILLIC),
        Triple(0x1D00, 0x1D25, Script.LATIN),
        Triple(0x1D26, 0x1D2A, Script.GREEK),
        Triple(0x1D2B, 0x1D2B, Script.CYRILLIC),
        Triple(0x1D2C, 0x1D5C, Script.LATIN),
        Triple(0x1D5D, 0x1D61, Script.GREEK),
        Triple(0x1D62, 0x1D65, Script.LATIN),
        Triple(0x1D66, 0x1D6A, Script.GREEK),
        Triple(0x1D6B, 0x1D77, Script.LATIN),
        Triple(0x1D78, 0x1D78, Script.CYRILLIC),
        Triple(0x1D79, 0x1DBE, Script.LATIN),
        Triple(0x1DBF, 0x1DBF, Script.GREEK),
        Triple(0x1E00, 0x1EFF, Script.LATIN),
        Triple(0x1F00, 0x1F15, Script.GREEK),
        Triple(0x1F18, 0x1F1D, Script.GREEK),
        Triple(0x1F20, 0x1F45, Script.GREEK),
        Triple(0x1F48, 0x1F4D, Script.GREEK),
        Triple(0x1F50, 0x1F57, Script.GREEK),
        Triple(0x1F59, 0x1F59, Script.GREEK),
        Triple(0x1F5B, 0x1F5B, Script.GREEK),
        Triple(0x1F5D, 0x1F5D, Script.GREEK),
        Triple(0x1F5F, 0x1F7D, Script.GREEK),
        Triple(0x1F80, 0x1FB4, Script.GREEK),
        Triple(0x1FB6, 0x1FC4, Script.GREEK),
        Triple(0x1FC6, 0x1FD3, Script.GREEK),
        Triple(0x1FD6, 0x1FDB, Script.GREEK),
        Triple(0x1FDD, 0x1FEF, Script.GREEK),
        Triple(0x1FF2, 0x1FF4, Script.GREEK),
        Triple(0x1FF6, 0x1FFE, Script.GREEK),
        Triple(0x2071, 0x2071, Script.LATIN),
        Triple(0x207F, 0x207F, Script.LATIN),
        Triple(0x2090, 0x209C, Script.LATIN),
        Triple(0x2126, 0x2126, Script.GREEK),
        Triple(0x212A, 0x212B, Script.LATIN),
        Triple(0x2132, 0x2132, Script.LATIN),
        Triple(0x214E, 0x214E, Script.LATIN),
        Triple(0x2160, 0x2188, Script.LATIN),
        Triple(0x2C60, 0x2C7F, Script.LATIN),
        Triple(0x2DE0, 0x2DFF, Script.CYRILLIC),
        Triple(0x2E80, 0x2E99, Script.HAN),
        Triple(0x2E9B, 0x2EF3, Script.HAN),
        Triple(0x2F00, 0x2FD5, Script.HAN),
        Triple(0x3005, 0x3005, Script.HAN),
        Triple(0x3007, 0x3007, Script.HAN),
        Triple(0x3021, 0x3029, Script.HAN),
        Triple(0x302E, 0x302F, Script.HANGUL),
        Triple(0x3038, 0x303B, Script.HAN),
        Triple(0x3041, 0x3096, Script.HIRAGANA),
        Triple(0x309D, 0x309F, Script.HIRAGANA),
        Triple(0x30A1, 0x30FA, Script.KATAKANA),
        Triple(0x30FD, 0x30FF, Script.KATAKANA),
        Triple(0x3131, 0x318E, Script.HANGUL),
        Triple(0x31F0, 0x31FF, Script.KATAKANA),
        Triple(0x3200, 0x321E, Script.HANGUL),
        Triple(0x3260, 0x327E, Script.HANGUL),
        Triple(0x32D0, 0x32FE, Script.KATAKANA),
        Triple(0x3300, 0x3357, Script.KATAKANA),
        Triple(0x3400, 0x4DBF, Script.HAN),
        Triple(0x4E00, 0x9FFF, Script.HAN),
        Triple(0xA640, 0xA69F, Script.CYRILLIC),
        Triple(0xA722, 0xA787, Script.LATIN),
        Triple(0xA78B, 0xA7CA, Script.LATIN),
        Triple(0xA7D0, 0xA7D1, Script.LATIN),
        Triple(0xA7D3, 0xA7D3, Script.LATIN),
        Triple(0xA7D5, 0xA7D9, Script.LATIN),
        Triple(0xA7F2, 0xA7FF, Script.LATIN),
        Triple(0xA8E0, 0xA8FF, Script.DEVANAGARI),
        Triple(0xA960, 0xA97C, Script.HANGUL),
        Triple(0xAB30, 0xAB5A, Script.LATIN),
        Triple(0xAB5C, 0xAB64, Script.LATIN),
        Triple(0xAB65, 0xAB65, Script.GREEK),
        Triple(0xAB66, 0xAB69, Script.LATIN),
        Triple(0xAC00, 0xD7A3, Script.HANGUL),
        Triple(0xD7B0, 0xD7C6, Script.HANGUL),
        Triple(0xD7CB, 0xD7FB, Script.HANGUL),
        Triple(0xF900, 0xFA6D, Script.HAN),
        Triple(0xFA70, 0xFAD9, Script.HAN),
        Triple(0xFB00, 0xFB06, Script.LATIN),
        Triple(0xFB1D, 0xFB36, Script.HEBREW),
        Triple(0xFB38, 0xFB3C, Script.HEBREW),
        Triple(0xFB3E, 0xFB3E, Script.HEBREW),
        Triple(0xFB40, 0xFB41, Script.HEBREW),
        Triple(0xFB43, 0xFB44, Script.HEBREW),
        Triple(0xFB46, 0xFB4F, Script.HEBREW),
        Triple(0xFB50, 0xFBC2, Script.ARABIC),
        Triple(0xFBD3, 0xFD3D, Script.ARABIC),
        Triple(0xFD40, 0xFD8F, Script.ARABIC),
        Triple(0xFD92, 0xFDC7, Script.ARABIC),
        Triple(0xFDCF, 0xFDCF, Script.ARABIC),
        Triple(0xFDF0, 0xFDFF, Script.ARABIC),
        Triple(0xFE2E, 0xFE2F, Script.CYRILLIC),
        Triple(0xFE70, 0xFE74, Script.ARABIC),
        Triple(0xFE76, 0xFEFC, Script.ARABIC),
        Triple(0xFF21, 0xFF3A, Script.LATIN),
        Triple(0xFF41, 0xFF5A, Script.LATIN),
        Triple(0xFF66, 0xFF6F, Script.KATAKANA),
        Triple(0xFF71, 0xFF9D, Script.KATAKANA),
        Triple(0xFFA0, 0xFFBE, Script.HANGUL),
        Triple(0xFFC2, 0xFFC7, Script.HANGUL),
        Triple(0xFFCA, 0xFFCF, Script.HANGUL),
        Triple(0xFFD2, 0xFFD7, Script.HANGUL),
        Triple(0xFFDA, 0xFFDC, Script.HANGUL),
    )

    fun of(ch: Char): Script {
        val code = ch.code
        var low = 0
        var high = RANGES.lastIndex
        while (low <= high) {
            val mid = (low + high) / 2
            val (start, end, script) = RANGES[mid]
            when {
                code < start -> high = mid - 1
                code > end -> low = mid + 1
                else -> return script
            }
        }
        return Script.OTHER
    }
}