package rag.platform.jvm

import rag.platform.BookInput
import rag.platform.EntryKind
import rag.platform.FileSystem
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Paths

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
    override fun kind(path: String): EntryKind? = try {
        val p = Paths.get(path)
        when {
            Files.isSymbolicLink(p) -> EntryKind.LINK
            Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS) -> EntryKind.FOLDER
            Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) -> EntryKind.FILE
            Files.exists(p, LinkOption.NOFOLLOW_LINKS) -> EntryKind.OTHER
            else -> null
        }
    } catch (_: InvalidPathException) {
        null
    }

    override fun list(folder: String): List<String> = File(folder).list()?.toList() ?: emptyList()

    override fun child(folder: String, name: String): String = File(folder, name).path

    override fun name(path: String): String = File(path).name

    override fun open(path: String): BookInput {
        require(File(path).isFile) { "Not a file: $path" }
        return FileBookInput(path)
    }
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
    override val name: String get() = File(path).name

    override val size: Long = File(path).length()

    override fun read(offset: Long, length: Int): ByteArray {
        require(offset >= 0 && length >= 0)
        if (offset >= size || length == 0) return ByteArray(0)
        val wanted = minOf(length.toLong(), size - offset).toInt()
        val buf = ByteArray(wanted)
        var got = 0
        RandomAccessFile(path, "r").use { f ->
            f.seek(offset)
            while (got < wanted) {
                val n = f.read(buf, got, wanted - got)
                if (n < 0) break
                got += n
            }
        }
        return buf.copyOf(got)
    }
}
