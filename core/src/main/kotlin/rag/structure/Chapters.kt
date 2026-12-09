package rag.structure

import rag.extract.ExtractedBook

/**
 * A chapter's span in the book text. [charEnd] is inclusive. Chapter 0 is front matter. [boilerplate] marks a book's
 * title page, imprint, colophon, copyright page or license (SPEC §22), searched at front-matter weight.
 */
data class Chapter(
    val number: Int,
    val title: String,
    val charStart: Int,
    val charEnd: Int,
    val pageStart: Int,
    val pageEnd: Int,
    val boilerplate: Boolean = false,
)

/** Turns chapter start pages into char ranges of the assembled book text (SPEC §5.3). */
object Chapters {

    const val FRONT_MATTER = "Front matter"

    fun compute(book: ExtractedBook, starts: List<ChapterStart>): List<Chapter> {
        val text = book.text
        if (text.isEmpty()) return emptyList()

        // A chapter starts at its title line, or at the top of its page if the line isn't there.
        val offsets = mutableListOf<Pair<String, Int>>()
        starts.forEach { start ->
            val page = start.pdfPage.coerceIn(1, book.pageCount)
            val from = book.pageStarts[page - 1]
            val until = if (page < book.pageCount) book.pageStarts[page] else text.length
            // EPUB knows the exact offset; a PDF chapter ("Part › Chapter") is found by its own heading.
            val offset = start.charOffset?.coerceIn(0, text.length)
                ?: TitleMatcher.findLine(text, OutlineChapters.ownTitle(start.title), from, until) ?: from
            val previous = offsets.lastOrNull()?.second ?: -1
            when {
                offset >= text.length -> Unit
                offset > previous -> offsets += start.title to offset
                // Same position (e.g. a part whose intro page has no text, then its first chapter):
                // the later, more specific start wins.
                offset == previous -> offsets[offsets.size - 1] = start.title to offset
            }
        }
        if (offsets.isEmpty()) offsets += "Book" to 0

        val chapters = mutableListOf<Chapter>()
        val firstOffset = offsets.first().second
        if (firstOffset > 0 && text.substring(0, firstOffset).isNotBlank()) {
            chapters += chapter(book, 0, FRONT_MATTER, 0, firstOffset - 1)
        } else if (firstOffset > 0) {
            offsets[0] = offsets[0].first to 0 // only whitespace before: let chapter 1 absorb it
        }
        offsets.forEachIndexed { i, (title, offset) ->
            val end = if (i + 1 < offsets.size) offsets[i + 1].second - 1 else text.length - 1
            chapters += chapter(book, i + 1, title, offset, end)
        }
        return chapters
    }

    /**
     * Marks a book's boilerplate chapters (SPEC §22). Book sources (EPUB, PDF) call it; documents and code don't, so
     * papers, contracts and code are never marked.
     *
     * @param typedStarts char offsets where a document the book's markup types as boilerplate starts (EPUB, D1);
     *   empty for PDFs.
     *
     * Rules:
     * 1. Chapter 0 (front matter) is never marked: it is down-weighted already. Its flag is left as it is.
     * 2. Let `numbered` be the chapters with `number >= 1`, in list order, and `count` their number.
     * 3. The chapter at position `i` (0-based) in `numbered` is boilerplate when its `charStart` is in [typedStarts],
     *    or when `BoilerplateChapters.byTitle(title, i, count)` is true.
     * 4. Returns a list of the same size and order: each chapter copied with `boilerplate = true` where rule 3 holds,
     *    otherwise unchanged (a flag already true stays true). Nothing else changes.
     */
    fun markBoilerplate(chapters: List<Chapter>, typedStarts: Set<Int> = emptySet()): List<Chapter> {
        val count = chapters.count { it.number >= 1 }
        val marked = mutableListOf<Chapter>()
        var position = 0 // position among the numbered chapters only; chapter 0 is never counted
        for (c in chapters) {
            if (c.number < 1) {
                marked += c // rule 1: front matter is kept as it is
            } else {
                val mark = c.charStart in typedStarts || BoilerplateChapters.byTitle(c.title, position, count)
                position += 1
                marked += if (mark) c.copy(boilerplate = true) else c
            }
        }
        return marked
    }

    private fun chapter(book: ExtractedBook, number: Int, title: String, start: Int, end: Int) =
        Chapter(number, title, start, end, book.pageOf(start), book.pageOf(end))
}
