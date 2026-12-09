package rag.epub

import org.junit.jupiter.api.Timeout
import kotlin.test.Test
import kotlin.test.assertEquals

/** [EpubPackage.structuralTypes] (Phase 14 part 2a, SPEC §22). */
@Timeout(10)
class EpubStructuralTypesTest {
    private fun types(html: String) = EpubPackage.structuralTypes(html)

    private fun xhtml(body: String) = """<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
<head><title>T</title></head>
$body
</html>"""

    @Test
    fun `body and its first section, as Standard Ebooks writes them`() {
        val titlepage = xhtml("""<body epub:type="frontmatter">
	<section id="titlepage" epub:type="titlepage">
		<h1 epub:type="title">The Art of War</h1>
		<p>By <b epub:type="z3998:author z3998:personal-name">Sun Tzu</b>.</p>
	</section>
</body>""")
        assertEquals(setOf("frontmatter", "titlepage"), types(titlepage))
        val chapter = xhtml("""<body epub:type="bodymatter z3998:non-fiction"><section id="chapter-1" epub:type="chapter" role="doc-chapter"><h2 epub:type="title">I</h2></section></body>""")
        assertEquals(setOf("bodymatter", "z3998:non-fiction", "chapter", "doc-chapter"), types(chapter))
    }

    @Test
    fun `roles and types on article or div, with odd spacing`() {
        assertEquals(setOf("doc-colophon"), types(xhtml("""<body><article role="doc-colophon"><p>Set in Garamond.</p></article></body>""")))
        assertEquals(setOf("backmatter", "copyright-page", "doc-credits"),
            types(xhtml("<body epub:type=\"  backmatter \"><DIV epub:type=\"copyright-page\t\" role=\" doc-credits\"><p>x</p></DIV></body>")))
    }

    @Test
    fun `only the first element child counts, and only a section, article or div`() {
        // The first child is a heading: the section after it isn't read.
        assertEquals(setOf("frontmatter"),
            types(xhtml("""<body epub:type="frontmatter"><h1>Imprint</h1><section epub:type="imprint"><p>x</p></section></body>""")))
        // Nested deeper than the first child: not read.
        assertEquals(emptySet(),
            types(xhtml("""<body><div><section epub:type="colophon"><p>x</p></section></div></body>""")))
        // Text before the section doesn't stop it from being the first element child.
        assertEquals(setOf("imprint"), types(xhtml("""<body>Some text<section epub:type="imprint"><p>x</p></section></body>""")))
    }

    @Test
    fun `documents without types or without a body`() {
        assertEquals(emptySet(), types(xhtml("<body><p>Chapter I. LAYING PLANS</p></body>")))
        assertEquals(emptySet(), types(xhtml("<body epub:type=\"\" role=\" \"><section><p>x</p></section></body>")))
        assertEquals(emptySet(), types("<html><head><title>x</title></head></html>"))
        assertEquals(emptySet(), types(""))
    }
}
