package rag.platform.jvm

import rag.platform.BookInput
import rag.platform.EntryKind
import rag.platform.FileSystem

/**
 * [FileSystem] over `java.io.File` and `java.nio.file.Files` (part 4c-2). Plain JVM APIs that Android 8 (API 26) has
 * too: `File`, `RandomAccessFile`, `java.nio.file.Files` and `Paths`; no `readNBytes`/`readAllBytes` (API 33).
 *
 * Rules:
 * 1. [kind]: with `p = Paths.get(path)`: `Files.isSymbolicLink(p)` → LINK; else
 *    `Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)` → FOLDER; else `Files.isRegularFile(p, NOFOLLOW_LINKS)` → FILE;
 *    else `Files.exists(p, NOFOLLOW_LINKS)` → OTHER; else null. An invalid path (`InvalidPathException`) → null.
 * 2. [list]: `File(folder).list()` as a list, or empty when that is null (not a folder, unreadable).
 * 3. [child]: `File(folder, name).path`. [name]: `File(path).name`.
 * 4. [open]: when `File(path).isFile` is false, throw `IllegalArgumentException("Not a file: $path")`; else a
 *    [FileBookInput] for [path].
 */
object JvmFileSystem : FileSystem {
    override fun kind(path: String): EntryKind? = TODO("part 4c-2")

    override fun list(folder: String): List<String> = TODO("part 4c-2")

    override fun child(folder: String, name: String): String = TODO("part 4c-2")

    override fun name(path: String): String = TODO("part 4c-2")

    override fun open(path: String): BookInput = TODO("part 4c-2")
}

/**
 * A file as a [BookInput] (part 4c-2). [name] is `File(path).name`, [size] the file's length when opened
 * (`File.length()`), [path] the path given.
 *
 * [read] (rules of [BookInput.read]): a negative [offset] or [length] → `IllegalArgumentException`; [offset] at or past
 * [size], or [length] 0 → an empty array; else opens the file with `RandomAccessFile(path, "r")`, seeks to [offset] and
 * reads until it has `min(length, size - offset)` bytes or the file ends (a `read` returning -1), closing the file
 * every time (`use`). Returns exactly the bytes read.
 */
class FileBookInput(override val path: String) : BookInput {
    override val name: String get() = TODO("part 4c-2")

    override val size: Long = 0L // part 4c-2: the file's length when opened

    override fun read(offset: Long, length: Int): ByteArray = TODO("part 4c-2")
}
