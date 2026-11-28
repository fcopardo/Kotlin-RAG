package rag.structure

/**
 * Chapters from numbered heading lines in a PDF's text (Phase 11 step 1, SPEC §19.4): for PDFs with no outline and no
 * table of contents, whose chapters start with lines like `Capítulo 4: Horace Slughorn`, `CHAPTER 12` or
 * `Chapitre IV — Le retour`. Pure: works on page texts.
 */
object HeadingChapters {
    /** Fewest chapters for a result; fewer means "no heading chapters here". */
    const val MIN_CHAPTERS = 3

    /** Consecutive headings closer than this many characters are a list (a table of contents), not chapter starts. */
    const val LIST_GAP_CHARS = 600

    private val CHAPTER_WORD = Regex(
        "^(chapter|cap[íi]tulo|chapitre|kapitel|capitolo)\\b",
        RegexOption.IGNORE_CASE,
    )

    private val SEPARATOR_CHARS = setOf(':', '.', '-', '–', '—')

    /**
     * The chapter number of [line] if it is a chapter heading, else null.
     *
     * The line, trimmed, must be at most 100 characters and read: a chapter word, whitespace, a number, then either
     * nothing, or a separator (`:`, `.`, `-`, `–`, `—`, with optional whitespace around it) and a title, or whitespace
     * and a title. Case doesn't matter.
     * - Chapter words: `chapter`, `capítulo`, `capitulo`, `chapitre`, `kapitel`, `capitolo`.
     * - Numbers: 1 to 3 digits (`4`, `012`), or a Roman numeral of the letters `i v x l c d m` (1 to 7 letters, any case),
     *   read with the usual subtractive rule (`iv` = 4, `xix` = 19). Digits may give 0 ("Chapter 0").
     * - A title is any non-blank text.
     * Examples: `Capítulo 4: Horace Slughorn` → 4; `CHAPTER 12` → 12; `Chapitre IV — Le retour` → 4;
     * `Chapter 3 The Storm` → 3. Not headings: `Chapter` (no number), `The chapter 4 shows…` (doesn't start with the
     * word), `Chapters 3 and 4` (another word), `Chapter four` (a number word), a line over 100 characters.
     */
    fun chapterNumber(line: String): Int? {
        val trimmed = line.trim()
        if (trimmed.length > 100) return null

        // Match chapter word at the start
        val wordMatch = CHAPTER_WORD.find(trimmed) ?: return null
        val afterWord = trimmed.length - wordMatch.range.last - 1

        // Must have whitespace after the word
        if (afterWord < 1) return null
        var i = wordMatch.range.last + 1
        if (!trimmed[i].isWhitespace()) return null

        // Skip all whitespace
        while (i < trimmed.length && trimmed[i].isWhitespace()) i++

        // Now we should be at the number (digits or Roman)
        if (i >= trimmed.length) return null

        val numberStart = i
        val romanChars = "ivxlcdmIVXLCDM"

        // Try digits first (1-3 digits)
        if (trimmed[i].isDigit()) {
            while (i < trimmed.length && trimmed[i].isDigit()) i++
            val digitCount = i - numberStart
            if (digitCount > 3) return null
            val num = trimmed.substring(numberStart, i).toIntOrNull() ?: return null

            // After digits, must be end, separator, or whitespace+title
            if (i < trimmed.length) {
                val ch = trimmed[i]
                if (!ch.isWhitespace() && !SEPARATOR_CHARS.contains(ch)) return null
            }
            return num
        }

        // Try Roman numeral (1-7 letters from i,v,x,l,c,d,m)
        if (romanChars.contains(trimmed[i])) {
            while (i < trimmed.length && romanChars.contains(trimmed[i])) i++
            val romanStr = trimmed.substring(numberStart, i)
            // Must be 1-7 letters
            if (romanStr.length > 7) return null
            val num = romanToInt(romanStr) ?: return null

            // After Roman numeral, must be end, separator, or whitespace+title
            if (i < trimmed.length) {
                val ch = trimmed[i]
                if (!ch.isWhitespace() && !SEPARATOR_CHARS.contains(ch)) return null
            }
            return num
        }

        return null
    }

    private fun romanToInt(s: String): Int? {
        val value = { c: Char ->
            when (c.lowercaseChar()) {
                'i' -> 1
                'v' -> 5
                'x' -> 10
                'l' -> 50
                'c' -> 100
                'd' -> 500
                'm' -> 1000
                else -> null
            }
        }
        var result = 0
        var idx = 0
        while (idx < s.length) {
            val v = value(s[idx]) ?: return null
            val nextV = if (idx + 1 < s.length) value(s[idx + 1]) else 0
            if (nextV != null && v < nextV) {
                result -= v
            } else {
                result += v
            }
            idx++
        }
        return result
    }

    /**
     * Chapter starts from [pages] (`pages[i]` is PDF page `i + 1`), or null when fewer than [MIN_CHAPTERS] are found.
     *
     * 1. Candidates: every line (split on `\n`) whose [chapterNumber] isn't null, with its page and its position in the
     *    whole text: the sum of the lengths of the pages before it, plus 1 per page boundary, plus its index in its page.
     * 2. Lists: a run of 3 or more candidates (in text order) where each is less than [LIST_GAP_CHARS] after the one
     *    before is a table of contents or a list: drop every candidate of such a run.
     * 3. For each chapter number keep only its first remaining candidate (a repeated heading, like a running header or
     *    a title page, keeps the first).
     * 4. In text order, find the longest stretch of consecutive candidates whose numbers go up by exactly 1 each time
     *    (e.g. 1, 2, 3, …); on a tie, the earliest. Fewer than [MIN_CHAPTERS] → null.
     * 5. Each kept candidate becomes `ChapterStart(title, page)`, the title being the line trimmed with runs of
     *    whitespace collapsed to one space.
     */
    fun find(pages: List<String>): List<ChapterStart>? {
        // Step 1: Build candidates from all pages
        data class Candidate(
            val number: Int,
            val title: String,
            val page: Int, // 1-based
            val charOffset: Int,
        )

        val allCandidates = mutableListOf<Candidate>()
        var runningOffset = 0

        for (pageIdx in pages.indices) {
            val pageText = pages[pageIdx]
            val lines = pageText.split('\n')
            val pdfPage = pageIdx + 1

            for (lineIdx in lines.indices) {
                val line = lines[lineIdx]
                val num = chapterNumber(line)
                if (num != null) {
                    val charPos = runningOffset + lineIdx
                    val title = line.trim().replace(Regex("\\s+"), " ")
                    allCandidates.add(Candidate(num, title, pdfPage, charPos))
                }
            }

            // Each page adds its text length + 1 (for the newline separator between pages)
            runningOffset += pageText.length + 1
        }

        if (allCandidates.isEmpty()) return null

        // Step 2: Drop runs of 3+ candidates where each is less than LIST_GAP_CHARS apart
        val kept = mutableListOf<Candidate>()
        var i = 0
        while (i < allCandidates.size) {
            // Find the run starting at i
            var j = i + 1
            while (j < allCandidates.size &&
                allCandidates[j].charOffset - allCandidates[j - 1].charOffset < LIST_GAP_CHARS
            ) {
                j++
            }
            val runLength = j - i
            if (runLength >= 3) {
                // Drop this entire run
            } else {
                for (k in i until j) kept.add(allCandidates[k])
            }
            i = j
        }

        if (kept.isEmpty()) return null

        // Step 3: For each chapter number, keep only the first candidate
        val firstSeen = mutableMapOf<Int, Candidate>()
        val deduped = mutableListOf<Candidate>()
        for (c in kept) {
            if (!firstSeen.containsKey(c.number)) {
                firstSeen[c.number] = c
                deduped.add(c)
            }
        }

        if (deduped.isEmpty()) return null

        // Step 4: Find the longest stretch of consecutive numbers (each = prev + 1)
        var bestStart = 0
        var bestLen = 0
        var curStart = 0
        var curLen = 1

        for (k in 1 until deduped.size) {
            if (deduped[k].number == deduped[k - 1].number + 1) {
                curLen++
            } else {
                if (curLen > bestLen) {
                    bestLen = curLen
                    bestStart = curStart
                }
                curStart = k
                curLen = 1
            }
        }
        // Check final run
        if (curLen > bestLen) {
            bestLen = curLen
            bestStart = curStart
        }

        if (bestLen < MIN_CHAPTERS) return null

        // Step 5: Map to ChapterStart
        return deduped.subList(bestStart, bestStart + bestLen).map {
            ChapterStart(it.title, it.page)
        }
    }
}
