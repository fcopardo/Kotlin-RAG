package rag.structure

import org.junit.jupiter.api.Timeout
import kotlin.test.Test
import kotlin.test.assertEquals

/** [Chapters.markBoilerplate] (Phase 14 part 1b, SPEC §22). */
@Timeout(10)
class ChaptersBoilerplateTest {

    private fun ch(number: Int, title: String, start: Int, boilerplate: Boolean = false) =
        Chapter(number, title, start, start + 9, number + 1, number + 1, boilerplate)

    private fun flags(chapters: List<Chapter>) = chapters.map { it.boilerplate }

    /** The Standard Ebooks Art of War's 27 chapter titles, 10 characters apart. */
    private val artOfWar = listOf(
        "Titlepage", "Imprint", "Dedication", "Preface by Lionel Giles", "Sun Wu and His Book", "The Text of Sun Tzǔ",
        "The Commentators", "Appreciations of Sun Tzǔ", "Apologies for War", "Bibliography",
    ) + (1..13).map { "The Art of War › Chapter $it" } + listOf("Endnotes 1–500", "Endnotes 501–794", "Colophon", "Uncopyright")

    @Test
    fun `titles at the edges mark the Standard Ebooks boilerplate and nothing else`() {
        val chapters = artOfWar.mapIndexed { i, t -> ch(i + 1, t, i * 10) }
        val marked = Chapters.markBoilerplate(chapters)
        assertEquals(listOf("Titlepage", "Imprint", "Colophon", "Uncopyright"), marked.filter { it.boilerplate }.map { it.title })
        assertEquals(chapters.map { it.copy(boilerplate = false) }, marked.map { it.copy(boilerplate = false) }, "nothing else changes")
    }

    @Test
    fun `typed starts mark chapters anywhere, titles only at the edges`() {
        val chapters = (1..10).map { ch(it, "Chapter $it", it * 100) }.toMutableList()
        chapters[5] = ch(6, "Colophon", 600) // the middle: a title alone doesn't count
        assertEquals(List(10) { false }, flags(Chapters.markBoilerplate(chapters)))
        assertEquals(List(10) { it == 4 || it == 5 }, flags(Chapters.markBoilerplate(chapters, setOf(500, 600))))
        assertEquals(List(10) { false }, flags(Chapters.markBoilerplate(chapters, setOf(501, 99))), "only exact starts")
    }

    @Test
    fun `front matter is not counted, never marked, and keeps its flag`() {
        val withFront = listOf(ch(0, Chapters.FRONT_MATTER, 0)) + (1..8).map { ch(it, if (it == 3) "Imprint" else "C$it", it * 10) }
        // Imprint is the 3rd numbered chapter (index 2): at the edge. Chapter 0 doesn't shift the positions.
        assertEquals(List(9) { it == 3 }, flags(Chapters.markBoilerplate(withFront, setOf(0))))
        val front = ch(0, "Colophon", 0, boilerplate = true)
        assertEquals(true, Chapters.markBoilerplate(listOf(front) + (1..8).map { ch(it, "C$it", it * 10) })[0].boilerplate)
        val unflagged = ch(0, "Colophon", 0)
        assertEquals(false, Chapters.markBoilerplate(listOf(unflagged, ch(1, "One", 10)), setOf(0))[0].boilerplate)
        // The 4th numbered chapter of 8 is not at an edge, with or without chapter 0.
        val middle = listOf(ch(0, Chapters.FRONT_MATTER, 0)) + (1..8).map { ch(it, if (it == 4) "Imprint" else "C$it", it * 10) }
        assertEquals(List(9) { false }, flags(Chapters.markBoilerplate(middle)))
    }

    @Test
    fun `a flag already set stays set, and the order and size are kept`() {
        val chapters = (1..9).map { ch(it, "C$it", it * 10, boilerplate = it == 5) }
        val marked = Chapters.markBoilerplate(chapters)
        assertEquals(List(9) { it == 4 }, flags(marked))
        assertEquals(chapters.map { it.number }, marked.map { it.number })
    }

    @Test
    fun `empty and single-chapter books`() {
        assertEquals(emptyList(), Chapters.markBoilerplate(emptyList()))
        assertEquals(listOf(false), flags(Chapters.markBoilerplate(listOf(ch(1, "Book", 0)))))
        assertEquals(listOf(true), flags(Chapters.markBoilerplate(listOf(ch(1, "Colophon", 0)))))
    }

    @Test
    fun `the Gutenberg license at the end`() {
        val titles = listOf("Preface to the Project Gutenberg Etext", "Preface by Lionel Giles") +
            (1..13).map { "Chapter $it" } + "THE FULL PROJECT GUTENBERG™ LICENSE"
        val marked = Chapters.markBoilerplate(titles.mapIndexed { i, t -> ch(i + 1, t, i * 10) })
        assertEquals(listOf("THE FULL PROJECT GUTENBERG™ LICENSE"), marked.filter { it.boilerplate }.map { it.title })
    }
}
