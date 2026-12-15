package rag.sample

import rag.BookFormat
import rag.BookFormats
import rag.RagException
import rag.platform.jvm.sniff
import java.io.File

/** Which files of the books folder the library can read (no Android API: plain files). */
object BookFiles {
    fun isSourceFile(name: String) = name.substringAfterLast('.', "").lowercase() in BookFormats.CODE_EXTENSIONS

    /** The file's format: [BookFormat.CODE] for a source file name, else by content; null if unreadable. */
    fun formatOf(file: File): BookFormat? = if (isSourceFile(file.name)) BookFormat.CODE else try {
        BookFormats.sniff(file)
    } catch (e: RagException) {
        null
    }

    /** Every book, document and source file in [dir], by name. */
    fun inFolder(dir: File): List<File> = dir.listFiles().orEmpty().filter { it.isFile && formatOf(it) != null }.sortedBy { it.name }
}
