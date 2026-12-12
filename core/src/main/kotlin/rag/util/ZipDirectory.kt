package rag.util

import rag.platform.BookInput

/** A zip entry as the central directory lists it. [method]: 0 stored, 8 deflated. Sizes in bytes. */
data class ZipEntry(val name: String, val method: Int, val compressedSize: Long, val size: Long, val localHeaderOffset: Long)

/** A file that isn't a readable zip: no end record, or a record that points outside the file. */
class ZipFormatException(message: String) : Exception(message)

/**
 * Reads a zip's table of contents in plain Kotlin (part 4c-4): the entries' names and sizes, and the bytes of a stored
 * (uncompressed) entry. Enough to tell an EPUB (a stored `mimetype` entry) or a Word file from another zip without
 * `java.util.zip`; nothing here decompresses. Same names, methods and sizes as `java.util.zip.ZipFile`.
 *
 * All numbers in a zip are little-endian: `u16(at)` / `u32(at)` / `u64(at)` read 2 / 4 / 8 bytes, as `Int` / `Long` /
 * `Long` (unsigned, so `u32` of `FF FF FF FF` is `0xFFFFFFFFL`). Offsets below are relative to each record's start.
 *
 * [entries]:
 * 1. Read the tail: `tail = min(size, 22 + 65535)` bytes, `input.read(size - tail, tail)`. Scan it backwards, from
 *    position `tail - 22` down to 0, for the first position `e` where `u32(e) == 0x06054b50` and the record, with its
 *    comment, ends the file: `e + 22 + u16(e + 20) == tail` (so a signature inside the comment doesn't count). None
 *    (or a file under 22 bytes) → `ZipFormatException("No end of central directory")`.
 * 2. End record fields: `count = u16(+10)`, `cdSize = u32(+12)`, `cdOffset = u32(+16)`.
 * 3. Zip64, when `count == 0xFFFF` or `cdSize == 0xFFFFFFFF` or `cdOffset == 0xFFFFFFFF`: the 20-byte locator sits
 *    right before the end record (`endAt - 20`, `endAt` = the end record's position in the file); it needs
 *    `u32(+0) == 0x07064b50`, else `ZipFormatException("No zip64 locator")`. `recordAt = u64(+8)`. Read 56 bytes there;
 *    they need `u32(+0) == 0x06064b50`, else `ZipFormatException("No zip64 end record")`. Then `count = u64(+32)`,
 *    `cdSize = u64(+40)`, `cdOffset = u64(+48)`.
 * 4. `cdOffset + cdSize > size`, or `cdSize > Int.MAX_VALUE` → `ZipFormatException("Central directory outside the file")`.
 *    Read the `cdSize` bytes at `cdOffset`.
 * 5. Read `count` entries from position `p = 0`. Each needs `p + 46 <= cdSize` and `u32(p) == 0x02014b50`, else
 *    `ZipFormatException("Bad central directory entry")`. Fields: `method = u16(p+10)`, `compressed = u32(p+20)`,
 *    `size = u32(p+24)`, `nameLength = u16(p+28)`, `extraLength = u16(p+30)`, `commentLength = u16(p+32)`,
 *    `local = u32(p+42)`; the name is the `nameLength` bytes at `p + 46`, `decodeToString()` (UTF-8; a bad sequence
 *    becomes U+FFFD); the extra field follows the name. The entry must end inside the directory
 *    (`p + 46 + nameLength + extraLength + commentLength <= cdSize`), else the same "Bad central directory entry".
 * 6. An entry with `size`, `compressed` or `local` equal to `0xFFFFFFFF` (a zip64 entry, over 4 GB) →
 *    `ZipFormatException("Zip64 entries aren't supported")`: no book needs one.
 * 7. Return the entries in directory order; then `p += 46 + nameLength + extraLength + commentLength`.
 *
 * [storedContent]: null when `entry.method != 0`. Else read 30 bytes at `entry.localHeaderOffset`; they need
 * `u32(+0) == 0x04034b50`, else `ZipFormatException("Bad local header")`. The data starts at
 * `localHeaderOffset + 30 + u16(+26) + u16(+28)` (the local name and extra lengths, which may differ from the central
 * directory's) and is `entry.compressedSize` bytes long; fewer bytes there → `ZipFormatException("Truncated entry")`.
 *
 * Reads only the tail, the directory and the bytes asked for: never the whole input.
 */
object ZipDirectory {

    // The records' signatures, and the 32-bit field marker that says "the real number is elsewhere".
    private const val END_OF_CENTRAL_DIRECTORY = 0x06054b50L
    private const val ZIP64_END_OF_CENTRAL_DIRECTORY = 0x06064b50L
    private const val ZIP64_END_OF_CENTRAL_DIRECTORY_LOCATOR = 0x07064b50L
    private const val CENTRAL_DIRECTORY_ENTRY = 0x02014b50L
    private const val LOCAL_HEADER = 0x04034b50L
    private const val ZIP64 = 0xFFFFFFFFL

    // Records and their fixed parts, in bytes: the end record, a directory entry, a local header, and the zip64 pair.
    private const val END_RECORD = 22
    private const val ENTRY_HEADER = 46
    private const val LOCAL_HEADER_SIZE = 30
    private const val LOCATOR = 20
    private const val ZIP64_END_RECORD = 56

    /** The most the end record and its comment can take; past it there is only a zip64 record or another archive. */
    private const val TAIL = 22 + 65535L

    private const val STORED = 0

    fun entries(input: BookInput): List<ZipEntry> {
        val (tail, end) = endRecord(input)
        val count32 = tail.u16(end + 10)
        var count = count32.toLong()
        var cdSize = tail.u32(end + 12)
        var cdOffset = tail.u32(end + 16)
        if (count32 == 0xFFFF || cdSize == ZIP64 || cdOffset == ZIP64) {
            // Rule 3: the zip64 end record, and the locator that points at it from just before the end record.
            val endAt = input.size - tail.size + end
            val locator = readRange(input, endAt - LOCATOR, LOCATOR) ?: throw ZipFormatException("No zip64 locator")
            if (locator.u32(0) != ZIP64_END_OF_CENTRAL_DIRECTORY_LOCATOR) throw ZipFormatException("No zip64 locator")
            val zip64 = readRange(input, locator.u64(8), ZIP64_END_RECORD) ?: throw ZipFormatException("No zip64 end record")
            if (zip64.u32(0) != ZIP64_END_OF_CENTRAL_DIRECTORY) throw ZipFormatException("No zip64 end record")
            count = zip64.u64(32)
            cdSize = zip64.u64(40)
            cdOffset = zip64.u64(48)
        }
        if (cdOffset + cdSize > input.size || cdSize > Int.MAX_VALUE) {
            throw ZipFormatException("Central directory outside the file")
        }
        val directory = input.read(cdOffset, cdSize.toInt())
        val entries = ArrayList<ZipEntry>()
        var p = 0
        var read = 0L
        while (read < count) {
            if (p.toLong() + ENTRY_HEADER > directory.size || directory.u32(p) != CENTRAL_DIRECTORY_ENTRY) {
                throw ZipFormatException("Bad central directory entry")
            }
            val method = directory.u16(p + 10)
            val compressed = directory.u32(p + 20)
            val size = directory.u32(p + 24)
            val nameLength = directory.u16(p + 28)
            val extraLength = directory.u16(p + 30)
            val commentLength = directory.u16(p + 32)
            val local = directory.u32(p + 42)
            val next = p.toLong() + ENTRY_HEADER + nameLength + extraLength + commentLength
            if (next > directory.size) throw ZipFormatException("Bad central directory entry")
            if (size == ZIP64 || compressed == ZIP64 || local == ZIP64) {
                throw ZipFormatException("Zip64 entries aren't supported")
            }
            val name = directory.copyOfRange(p + ENTRY_HEADER, p + ENTRY_HEADER + nameLength).decodeToString()
            entries.add(ZipEntry(name, method, compressed, size, local))
            p = next.toInt()
            read++
        }
        return entries
    }

    fun storedContent(input: BookInput, entry: ZipEntry): ByteArray? {
        if (entry.method != STORED) return null
        val at = entry.localHeaderOffset
        val header = readRange(input, at, LOCAL_HEADER_SIZE) ?: throw ZipFormatException("Bad local header")
        if (header.u32(0) != LOCAL_HEADER) throw ZipFormatException("Bad local header")
        // The data starts past the local name and extra field, whose lengths may differ from the directory's.
        val dataAt = at + LOCAL_HEADER_SIZE + header.u16(26) + header.u16(28)
        val length = entry.compressedSize
        // Over 2 GB is out of reach of a read: rule 6 already refuses the zip64 entries that carry one.
        val bytes = if (length > Int.MAX_VALUE) null else readRange(input, dataAt, length.toInt())
        return bytes ?: throw ZipFormatException("Truncated entry")
    }

    /** Rule 1: the tail, and the end record's position in it; [ZipFormatException] when the file has none. */
    private fun endRecord(input: BookInput): Pair<ByteArray, Int> {
        val length = minOf(input.size, TAIL).toInt()
        val tail = input.read(input.size - length, length)
        for (e in tail.size - END_RECORD downTo 0) {
            if (tail.u32(e) == END_OF_CENTRAL_DIRECTORY && e + END_RECORD + tail.u16(e + 20) == tail.size) return tail to e
        }
        throw ZipFormatException("No end of central directory")
    }

    /** [length] bytes at [at], or null when the input doesn't hold them all: never a short read, never a throw. */
    private fun readRange(input: BookInput, at: Long, length: Int): ByteArray? {
        if (at < 0 || length < 0) return null
        val bytes = input.read(at, length)
        return if (bytes.size == length) bytes else null
    }

    private fun ByteArray.u16(at: Int): Int = (this[at].toInt() and 0xFF) or ((this[at + 1].toInt() and 0xFF) shl 8)

    private fun ByteArray.u32(at: Int): Long = u16(at).toLong() or (u16(at + 2).toLong() shl 16)

    private fun ByteArray.u64(at: Int): Long = u32(at) or (u32(at + 4) shl 32)
}
