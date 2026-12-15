package rag.platform

/**
 * A book's bytes, wherever they are (SPEC §23): a file by path on the JVM, Android and iOS, or bytes in memory, as a
 * browser hands over a picked file. Readers take one instead of a file so every platform can feed them. A code
 * project is a folder ([isFolder]): it has a path and no bytes of its own.
 */
interface BookInput {
    /** The file's name, e.g. `book.pdf`: for its extension and for messages. */
    val name: String

    /** Where the bytes live in a file system, or null for bytes in memory. JVM readers that need a file use it. */
    val path: String?

    /** The number of bytes. */
    val size: Long

    /**
     * Up to [length] bytes starting at [offset]: fewer only when the input ends first, none at or past the end.
     * It throws [IllegalArgumentException] for a negative [offset] or [length].
     */
    fun read(offset: Long, length: Int): ByteArray

    /** A folder (a code project, read through its [path]) rather than a file. */
    val isFolder: Boolean get() = false

    /** How the input is named in messages: its path, else its name. */
    val label: String get() = path ?: name

    companion object {
        /** [bytes] in memory, named [name]. */
        fun of(name: String, bytes: ByteArray): BookInput = BytesBookInput(name, bytes)

        /** The folder at [path], named [name]: no bytes ([size] 0). */
        fun folder(path: String, name: String): BookInput = FolderBookInput(path, name)
    }
}

/** All of [BookInput]'s bytes, in chunks of [chunkSize]. */
fun BookInput.readAll(chunkSize: Int = 64 * 1024): ByteArray {
    require(size <= Int.MAX_VALUE) { "$label is too large to read whole ($size bytes)" }
    val out = ByteArray(size.toInt())
    var at = 0
    while (at < out.size) {
        val chunk = read(at.toLong(), minOf(chunkSize, out.size - at))
        if (chunk.isEmpty()) break
        chunk.copyInto(out, at)
        at += chunk.size
    }
    return if (at == out.size) out else out.copyOf(at)
}

private class BytesBookInput(override val name: String, private val bytes: ByteArray) : BookInput {
    override val path: String? get() = null
    override val size: Long get() = bytes.size.toLong()

    override fun read(offset: Long, length: Int): ByteArray {
        require(offset >= 0 && length >= 0) { "negative offset or length: $offset, $length" }
        if (offset >= bytes.size) return ByteArray(0)
        val start = offset.toInt()
        return bytes.copyOfRange(start, minOf(bytes.size, start + length))
    }
}

private class FolderBookInput(override val path: String, override val name: String) : BookInput {
    override val size: Long get() = 0
    override val isFolder: Boolean get() = true

    override fun read(offset: Long, length: Int): ByteArray {
        require(offset >= 0 && length >= 0) { "negative offset or length: $offset, $length" }
        return ByteArray(0)
    }
}
