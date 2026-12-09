package rag.structure

import org.junit.jupiter.api.Timeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [BoilerplateChapters] (Phase 14 part 1a, SPEC §22). */
@Timeout(10)
class BoilerplateChaptersTest {

    @Test
    fun `normalize keeps the chapter's own title, drops marks, case, extra spaces and edge punctuation`() {
        assertEquals("the full project gutenberg license", BoilerplateChapters.normalize("THE FULL PROJECT GUTENBERG™ LICENSE"))
        assertEquals("colophon", BoilerplateChapters.normalize("The Art of War › Colophon"))
        assertEquals("colophon", BoilerplateChapters.normalize("A › B › Colophon"))
        assertEquals("title page", BoilerplateChapters.normalize("  Title\t\n  Page.  "))
        assertEquals("imprint", BoilerplateChapters.normalize("— “Imprint”: "))
        assertEquals("créditos", BoilerplateChapters.normalize("CRÉDITOS"))
        assertEquals("página de créditos", BoilerplateChapters.normalize("Página de créditos"))
        assertEquals("copyright", BoilerplateChapters.normalize("Copyright®"))
        assertEquals("chapter 1 laying plans", BoilerplateChapters.normalize("*** Chapter   1 laying plans ***"))
        assertEquals("i: laying plans", BoilerplateChapters.normalize("I: Laying Plans"))
        assertEquals("", BoilerplateChapters.normalize(" ... "))
        assertEquals("", BoilerplateChapters.normalize(""))
    }

    @Test
    fun `every listed title matches at the edges, in any case and with marks`() {
        for (t in BoilerplateChapters.TITLES) {
            assertTrue(BoilerplateChapters.byTitle(t, 0, 20), t)
            assertTrue(BoilerplateChapters.byTitle(t.uppercase() + ".", 19, 20), t)
        }
        assertTrue(BoilerplateChapters.byTitle("Titlepage", 0, 27))
        assertTrue(BoilerplateChapters.byTitle("Imprint", 1, 27))
        assertTrue(BoilerplateChapters.byTitle("Colophon", 25, 27))
        assertTrue(BoilerplateChapters.byTitle("Uncopyright", 26, 27))
        assertTrue(BoilerplateChapters.byTitle("THE FULL PROJECT GUTENBERG™ LICENSE", 22, 23))
        assertTrue(BoilerplateChapters.byTitle("Derechos de autor", 0, 30))
        assertTrue(BoilerplateChapters.byTitle("Aviso legal", 29, 30))
    }

    @Test
    fun `titles count only in the first or last three chapters`() {
        assertTrue(BoilerplateChapters.byTitle("Copyright", 2, 20))
        assertFalse(BoilerplateChapters.byTitle("Copyright", 3, 20))
        assertFalse(BoilerplateChapters.byTitle("Copyright", 10, 20))
        assertFalse(BoilerplateChapters.byTitle("Copyright", 16, 20))
        assertTrue(BoilerplateChapters.byTitle("Copyright", 17, 20))
        // Six chapters or fewer: every chapter is at an edge.
        for (i in 0 until 6) assertTrue(BoilerplateChapters.byTitle("Imprint", i, 6), "index $i")
        assertFalse(BoilerplateChapters.byTitle("Imprint", 3, 7))
        assertTrue(BoilerplateChapters.byTitle("Imprint", 4, 7))
    }

    @Test
    fun `positions outside the book never match`() {
        assertFalse(BoilerplateChapters.byTitle("Colophon", -1, 10))
        assertFalse(BoilerplateChapters.byTitle("Colophon", 10, 10))
        assertFalse(BoilerplateChapters.byTitle("Colophon", 0, 0))
    }

    @Test
    fun `content-like front and back matter and near misses never match`() {
        val content = listOf(
            "Preface", "Preface by Lionel Giles", "Foreword", "Introduction", "INTRODUCTION Sun Wu and his Book",
            "Dedication", "Epigraph", "Bibliography", "Endnotes 1–500", "Footnotes", "Index", "Acknowledgments",
            "Contents", "Table of Contents", "Prólogo", "Introducción", "Dedicatoria", "Bibliografía", "Notas",
            "Copyright Law", "The Imprint of the Past", "Colophons of medieval manuscripts", "Half", "Title",
            "Preface to the Project Gutenberg Etext", "The Art of War",
        )
        for (t in content) assertFalse(BoilerplateChapters.byTitle(t, 0, 5), t)
    }

    @Test
    fun `boilerplate types, with or without doc-, in any case`() {
        for (t in BoilerplateChapters.TYPES) {
            assertTrue(BoilerplateChapters.byTypes(setOf(t)), t)
            assertTrue(BoilerplateChapters.byTypes(setOf("doc-$t")), t)
            assertTrue(BoilerplateChapters.byTypes(setOf(" ${t.uppercase()} ")), t)
        }
        assertTrue(BoilerplateChapters.byTypes(setOf("frontmatter", "titlepage")))
        assertTrue(BoilerplateChapters.byTypes(setOf("backmatter", "copyright-page")))
        assertTrue(BoilerplateChapters.byTypes(setOf("doc-colophon")))
    }

    @Test
    fun `other types never match`() {
        val other = listOf(
            setOf(), setOf(""), setOf("  "), setOf("frontmatter"), setOf("backmatter"), setOf("bodymatter", "chapter"),
            setOf("frontmatter", "preface"), setOf("introduction"), setOf("dedication"), setOf("epigraph"),
            setOf("bibliography"), setOf("endnotes", "footnotes"), setOf("toc"), setOf("doc-preface"), setOf("doc-"),
            setOf("cover-image"), setOf("titlepage-x"), setOf("z3998:non-fiction"),
        )
        for (t in other) assertFalse(BoilerplateChapters.byTypes(t), t.toString())
    }
}
