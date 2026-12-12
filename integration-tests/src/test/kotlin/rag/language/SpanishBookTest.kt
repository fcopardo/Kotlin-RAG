package rag.language

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Timeout
import rag.BookReader
import rag.platform.jvm.read
import rag.structure.ChapterStrategy
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The Spanish book (opt-in, `RAG_BOOK_ES_PDF`): its 30 chapters come from its "Capítulo N: …" headings (Phase 11 step 1). */
@Timeout(120)
class SpanishBookTest {
    @Test
    fun `the Spanish book has its 30 chapters`() {
        val pdf = System.getenv("RAG_BOOK_ES_PDF")?.let(::File)
        assumeTrue(pdf?.isFile == true, "needs RAG_BOOK_ES_PDF")
        val book = BookReader().read(pdf!!)
        assertEquals(ChapterStrategy.HEADINGS, book.plan.strategy)
        val chapters = book.chapters.filter { it.number > 0 }
        assertEquals(30, chapters.size, chapters.joinToString("\n") { "${it.number} ${it.title} p.${it.pageStart}" })
        // The book writes most as "Capítulo 4: …", others "Capítulo 8. …", "CAPÍTULO 10: …" or "Capitulo 13: …".
        chapters.forEachIndexed { i, c -> assertTrue(Regex("^cap[ií]tulo ${i + 1}[:.] \\S", RegexOption.IGNORE_CASE).containsMatchIn(c.title), c.title) }
        assertTrue(chapters.zipWithNext().all { (a, b) -> a.pageStart <= b.pageStart })
        assertEquals("es", book.kind.let { LanguageDetector.detectDocument(book.book.text) })
    }
}
