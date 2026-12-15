package rag

import rag.extract.DocumentCharset
import rag.platform.BookInput
import rag.platform.Platform
import rag.platform.defaultPlatform
import rag.util.ZipDirectory
import rag.util.ZipFormatException

enum class BookFormat { PDF, EPUB, TEXT, HTML, DOCX, CODE }

/** What a book's pages are: PDF pages, printed pages from an EPUB page list, or synthetic locations. */
enum class PageKind { PDF, PRINT, LOCATION, FILE }

data class ReadOptions(
    /** PDF pages holding the table of contents (PDF only). */
    val tocPages: Set<Int>? = null,
    /** Characters per location for an EPUB without a page list (SPEC §16.5). */
    val locationSize: Int = DEFAULT_LOCATION_SIZE,
) {
    companion object {
        const val DEFAULT_LOCATION_SIZE = 2000
    }
}

/**
 * Turns a book into a [StructuredBook] (SPEC §16.6). Everything after this is format-independent. It reads a
 * [BookInput], so any platform can feed it; `java.io.File` callers have `rag.platform.jvm.read`.
 */
interface BookSource {
    val format: BookFormat

    /** Recorded with each book, e.g. "pdfbox-3.0.8/norm-v1": what produced its text. */
    val extractor: String

    fun read(input: BookInput, options: ReadOptions = ReadOptions()): StructuredBook

    /**
     * What identifies [input] for re-index detection (SPEC §18.4), or null for the SHA-256 of its bytes. A code
     * project is a folder, so its source gives a fingerprint over its files.
     */
    fun fingerprint(input: BookInput): String? = null
}

/**
 * The book sources the platform provides (SPEC §15.3): on the JVM, each format module registers its source in
 * `META-INF/services/rag.BookSource`, so the core never depends on PDFBox or jsoup.
 */
object BookSources {
    fun installed(platform: Platform = defaultPlatform): List<BookSource> = platform.plugins.installed(BookSource::class)
}

object BookFormats {
    private const val EPUB_MIMETYPE = "application/epub+zip"

    /**
     * Extensions read as source code when a [BookFormat.CODE] source is installed (SPEC §18.4). Kept equal
     * to the extensions of `rag.code.Language` (a test in `:code` checks it).
     */
    val CODE_EXTENSIONS = setOf(
        "kt", "kts", "java", "js", "jsx", "mjs", "cjs", "ts", "tsx", "mts", "cts", "c", "h", "cc", "cpp", "cxx",
        "hpp", "hh", "hxx", "cs", "go", "rs", "swift", "py", "pyi",
    )

    /** Enough of a document to tell its format; also enough to tell text from binary. */
    private const val HEAD_BYTES = 1024

    /**
     * Detects the format from the content, not the extension. An EPUB is a zip whose `mimetype` entry says so; one
     * whose `mimetype` is compressed (the EPUB rules say it mustn't be) counts as an EPUB when it has the
     * `META-INF/container.xml` every EPUB has, since reading it would need decompression.
     */
    fun sniff(input: BookInput): BookFormat {
        if (input.isFolder) throw RagException.BookUnreadable("Not a file: ${input.label}")
        val head = input.read(0, HEAD_BYTES)
        if (DocumentCharset.latin1(head).contains("%PDF-")) return BookFormat.PDF
        if (head.size >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) {
            val zipped = try {
                val entries = ZipDirectory.entries(input)
                val mimetype = entries.firstOrNull { it.name == "mimetype" }
                val stored = mimetype?.let { ZipDirectory.storedContent(input, it) }?.decodeToString()?.trim()
                when {
                    stored == EPUB_MIMETYPE -> BookFormat.EPUB
                    mimetype != null && stored == null && entries.any { it.name == "META-INF/container.xml" } -> BookFormat.EPUB
                    // A .docx is a zip whose main part is word/document.xml (SPEC §18.4).
                    entries.any { it.name == "word/document.xml" } -> BookFormat.DOCX
                    else -> null
                }
            } catch (e: ZipFormatException) {
                throw RagException.BookUnreadable("Damaged zip file: ${input.label} (${e.message})", e)
            }
            if (zipped != null) return zipped
        }
        textFormat(head)?.let { return it }
        throw RagException.BookUnreadable("Unsupported file (not a PDF, EPUB, Word, HTML or text file): ${input.label}")
    }

    /**
     * [BookFormat.HTML] or [BookFormat.TEXT] when [head] looks like text, else null. Text means no
     * NUL byte and either valid UTF-8 or almost all printable bytes (a Latin-1 file reads fine).
     */
    private fun textFormat(head: ByteArray): BookFormat? {
        if (head.isEmpty() || head.contains(0)) return null
        // Null for a truncated multi-byte char at the 1 KB boundary, or another charset.
        val utf8 = DocumentCharset.strictUtf8(head)
        val printable = head.count { val c = it.toInt() and 0xFF; c >= 0x20 || c == 0x09 || c == 0x0A || c == 0x0D }
        if (utf8 == null && printable < head.size * 95 / 100) return null
        val text = (utf8 ?: DocumentCharset.latin1(head)).trimStart('\uFEFF', ' ', '\t', '\n', '\r').lowercase()
        val html = text.startsWith("<!doctype html") || text.startsWith("<html") || text.startsWith("<?xml") &&
            (text.contains("<html") || text.contains("<body"))
        return if (html) BookFormat.HTML else BookFormat.TEXT
    }
}
