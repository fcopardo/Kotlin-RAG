package rag.structure

import org.junit.jupiter.api.Timeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** [HeadingChapters]: numbered chapter headings in a PDF's pages (Phase 11 step 1). */
@Timeout(10)
class HeadingChaptersTest {
    private val body = "Era cerca de medianoche y el ministro estaba sentado solo en su oficina, leyendo un memorando largo. ".repeat(12)

    @Test
    fun `heading lines in several languages and numberings`() {
        assertEquals(4, HeadingChapters.chapterNumber("Capítulo 4: Horace Slughorn"))
        assertEquals(4, HeadingChapters.chapterNumber("  capitulo 4 - Horace  "))
        assertEquals(12, HeadingChapters.chapterNumber("CHAPTER 12"))
        assertEquals(4, HeadingChapters.chapterNumber("Chapitre IV — Le retour"))
        assertEquals(19, HeadingChapters.chapterNumber("Kapitel xix. Die Rückkehr"))
        assertEquals(3, HeadingChapters.chapterNumber("Capitolo 3 La tempesta"))
        assertEquals(3, HeadingChapters.chapterNumber("Chapter 3 The Storm"))
        assertEquals(7, HeadingChapters.chapterNumber("Chapter 007: Bond"))
        assertEquals(0, HeadingChapters.chapterNumber("Chapter 0"))
        assertEquals(1994, HeadingChapters.chapterNumber("Chapter MCMXCIV"))
        assertEquals(9, HeadingChapters.chapterNumber("Chapter ix – end"))
    }

    @Test
    fun `lines that only look like headings`() {
        listOf(
            "Chapter", "The chapter 4 shows the method", "Chapters 3 and 4", "Chapter four", "Capítulo uno: El niño",
            "Chapter 1234", "Chapter 4" + " x".repeat(60), "4. Results", "", "Chapter IIIIIIII",
        ).forEach { assertNull(HeadingChapters.chapterNumber(it), "'$it'") }
    }

    @Test
    fun `chapters in order become starts on their pages`() {
        val pages = listOf(
            "Harry Potter\nCapítulo 1: El Otro Ministro\n\n$body",
            body,
            "Capítulo 2: La Hilandera\n\n$body",
            "Capítulo 3: Lo Hará y No lo Hará\n$body",
            "$body\nCapítulo   4:   Horace Slughorn\n$body",
        )
        assertEquals(
            listOf(
                ChapterStart("Capítulo 1: El Otro Ministro", 1),
                ChapterStart("Capítulo 2: La Hilandera", 3),
                ChapterStart("Capítulo 3: Lo Hará y No lo Hará", 4),
                ChapterStart("Capítulo 4: Horace Slughorn", 5),
            ),
            HeadingChapters.find(pages),
        )
    }

    @Test
    fun `a repeated heading keeps its first place, and a table of contents is not chapters`() {
        val pages = listOf(
            "Contents\nChapter 1 The Boy\nChapter 2 The Glass\nChapter 3 The Letters\nChapter 4 The Keeper",
            "Foreword\n$body",
            "Chapter 1 The Boy\n$body",
            "Chapter 1 The Boy\n$body", // a running header on the chapter's second page
            "Chapter 2 The Glass\n$body",
            "Chapter 3 The Letters\n$body",
            "Chapter 4 The Keeper\n$body",
        )
        assertEquals(listOf(3, 5, 6, 7), HeadingChapters.find(pages)!!.map { it.pdfPage })
    }

    @Test
    fun `the longest run of consecutive numbers wins`() {
        val pages = listOf(
            "Chapter 7\n$body", // a stray reference, not in sequence
            "Chapter 1\n$body", "Chapter 2\n$body", "Chapter 3\n$body",
            "Chapter 9\n$body",
            "Chapter 4\n$body", // "4" after "9": the run 1-2-3 ends at "9"
        )
        assertEquals(listOf("Chapter 1", "Chapter 2", "Chapter 3"), HeadingChapters.find(pages)!!.map { it.title })
    }

    @Test
    fun `too few chapters, or none, give null`() {
        assertNull(HeadingChapters.find(listOf("Chapter 1\n$body", "Chapter 2\n$body")))
        assertNull(HeadingChapters.find(listOf(body, body, body)))
        assertNull(HeadingChapters.find(emptyList()))
    }

    @Test
    fun `many pages are read in linear time`() {
        val pages = (1..3000).map { if (it % 10 == 1) "Chapter ${it / 10 + 1}\n$body" else body }
        val t = System.nanoTime()
        assertEquals(300, HeadingChapters.find(pages)!!.size)
        assertEquals(true, (System.nanoTime() - t) / 1_000_000 < 3000)
    }
}
