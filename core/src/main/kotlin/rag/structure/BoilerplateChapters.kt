package rag.structure

import java.util.Locale

/**
 * Which chapters of a book are boilerplate: title pages, imprints, colophons, copyright pages, licenses (SPEC §22).
 * Pure rules over titles and EPUB structural types; [Chapters.markBoilerplate] applies them to a book's chapters.
 * Prefaces, introductions, dedications, bibliographies, endnotes and indexes are never boilerplate (D4): they are not
 * in [TYPES] or [TITLES].
 */
object BoilerplateChapters {
    /** EPUB 3 structural types (`epub:type`, or a DPUB-ARIA `role` without its `doc-` prefix) of boilerplate (D1). */
    val TYPES: Set<String> = setOf("titlepage", "halftitlepage", "cover", "imprint", "colophon", "copyright-page")

    /** Normalized titles (see [normalize]) of boilerplate chapters, English and Spanish (D2). */
    val TITLES: Set<String> = setOf(
        "titlepage", "title page", "half title", "imprint", "colophon", "copyright", "copyright page", "uncopyright",
        "legal notice", "the full project gutenberg license", "project gutenberg license",
        "créditos", "página de créditos", "derechos de autor", "aviso legal",
    )

    /** A title counts only within the first or last [EDGE] chapters of a book (D2). */
    const val EDGE = 3

    /**
     * A chapter title reduced for comparison with [TITLES]:
     * 1. Keep only the text after the last `›` (U+203A), if there is one (a part's chapter: "Part › Colophon").
     * 2. Remove every `™` (U+2122) and `®` (U+00AE).
     * 3. Lowercase with `Locale.ROOT`.
     * 4. Replace every run of whitespace (`\s`, any length) with one space.
     * 5. Remove leading and trailing characters that are not letters or digits (`Char.isLetterOrDigit`), such as
     *    spaces, `.`, `:`, `—`, quotes and `*`.
     * Accents stay: "Créditos" becomes "créditos".
     */
    fun normalize(title: String): String {
        var s = title.substringAfterLast('›') // U+203A; the whole title when absent
        s = s.replace("™", "").replace("®", "")
        s = s.lowercase(Locale.ROOT)
        s = s.replace(Regex("\\s+"), " ")
        return s.trim { !it.isLetterOrDigit() }
    }

    /**
     * Whether a chapter titled [title], at 0-based position [index] among a book's [count] numbered chapters, is
     * boilerplate by its title:
     * 1. False when [index] is outside `0 until count`.
     * 2. False unless `index < EDGE` or `index >= count - EDGE` (the edges; with `count <= 2 * EDGE` every chapter is
     *    at an edge).
     * 3. Otherwise true exactly when `normalize(title)` is in [TITLES].
     */
    fun byTitle(title: String, index: Int, count: Int): Boolean {
        if (index < 0 || index >= count) return false
        if (index >= EDGE && index < count - EDGE) return false // the middle of the book
        return normalize(title) in TITLES
    }

    /**
     * Whether a document's structural types mark it as boilerplate: true when any type, lowercased with
     * `Locale.ROOT`, trimmed, and with a leading `doc-` removed, is in [TYPES]. Blank types are ignored.
     * Example: `{"frontmatter", "titlepage"}` and `{"doc-colophon"}` are boilerplate; `{"frontmatter", "preface"}` and
     * `{"backmatter"}` are not.
     */
    fun byTypes(types: Set<String>): Boolean = types.any {
        it.lowercase(Locale.ROOT).trim().removePrefix("doc-") in TYPES
    }
}
