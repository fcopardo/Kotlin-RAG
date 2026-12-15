package rag.platform.jvm

import rag.platform.BookInput
import rag.platform.readAll
import java.io.File

/**
 * [this] as a file, for JVM readers whose libraries open files (PDFBox, `ZipFile`): its own file when it has a
 * [BookInput.path], else its bytes copied to a temporary file with the same extension, deleted when the JVM exits.
 */
fun BookInput.file(): File = path?.let(::File) ?: File.createTempFile("rag-", "." + name.substringAfterLast('.', "bin")).apply {
    deleteOnExit()
    writeBytes(readAll())
}

/** [this] file or folder as a [BookInput]; a path that is neither throws `IllegalArgumentException("Not a file: …")`. */
fun File.toBookInput(): BookInput = if (isDirectory) BookInput.folder(path, name) else JvmFileSystem.open(path)
