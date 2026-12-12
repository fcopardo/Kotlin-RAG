package rag

import rag.platform.BookInput
import rag.util.Sha256
import rag.util.toHex

/**
 * Reads any supported book, picking the [BookSource] by the file's content. By default it uses the
 * sources installed on the classpath (PDF and EPUB on desktop).
 */
class BookReader(private val sources: List<BookSource> = BookSources.installed()) {
    fun read(input: BookInput, tocPages: Set<Int>? = null, options: ReadOptions = ReadOptions(tocPages = tocPages)): StructuredBook {
        val source = sourceFor(input)
        if (source.format != BookFormat.PDF && options.tocPages != null) {
            throw IllegalArgumentException("--toc-pages only applies to PDFs")
        }
        return source.read(input, options)
    }

    /** What identifies [input] for re-index detection: its source's fingerprint, else the SHA-256 of its bytes. */
    fun fingerprint(input: BookInput): String = sourceFor(input).fingerprint(input) ?: sha256(input)

    /**
     * The source for [input]. Checked before content sniffing, which would call every `.kt` file plain text:
     * a folder, or a file with a source extension ([BookFormats.CODE_EXTENSIONS]), goes to the code source
     * when one is installed. Everything else is picked by its content, as before.
     */
    fun sourceFor(input: BookInput): BookSource {
        val code = sources.firstOrNull { it.format == BookFormat.CODE }
        if (input.isFolder) {
            return code ?: throw RagException.BookUnreadable("Reading a folder needs the code reader (:code): ${input.label}")
        }
        if (code != null && extension(input.name) in BookFormats.CODE_EXTENSIONS) return code
        val format = BookFormats.sniff(input)
        return sources.firstOrNull { it.format == format }
            ?: throw RagException.BookUnreadable("No ${format.name} reader is installed: ${input.label}")
    }

    companion object {
        /** The SHA-256 of [input]'s bytes, as hex, read in 64 KB chunks. */
        fun sha256(input: BookInput): String {
            val sha = Sha256()
            var at = 0L
            while (at < input.size) {
                val chunk = input.read(at, 64 * 1024)
                if (chunk.isEmpty()) break
                sha.update(chunk)
                at += chunk.size
            }
            return sha.digest().toHex()
        }

        /** A file name's extension, lower-cased, as `File.extension` gives it: what follows the last dot. */
        fun extension(name: String): String = name.substringAfterLast('.', "").lowercase()

        /** Parses `--toc-pages` values like "5-8" or "2-3,5". */
        fun parsePageRanges(spec: String): Set<Int> = spec.split(',').filter { it.isNotBlank() }.flatMap { part ->
            val bounds = part.trim().split('-').map { it.trim().toInt() }
            require(bounds.size in 1..2 && bounds.all { it >= 1 }) { "bad page range: '$part'" }
            (bounds.first()..bounds.last()).toList()
        }.toSet()
    }
}
