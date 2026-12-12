package rag.util

import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import rag.platform.BookInput
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import java.util.zip.ZipEntry as JdkEntry

@Timeout(30)
class ZipDirectoryTest {
    @TempDir
    lateinit var dir: File

    /** What ZipFile says, in our terms, plus each stored entry's bytes. */
    private fun jdk(file: File): Pair<List<ZipEntry>, Map<String, ByteArray>> = ZipFile(file).use { zip ->
        val entries = zip.entries().toList()
        val stored = entries.filter { it.method == JdkEntry.STORED && !it.isDirectory }
            .associate { e -> e.name to zip.getInputStream(e).use { it.readBytes() } }
        entries.map { ZipEntry(it.name, it.method, it.compressedSize, it.size, -1) } to stored
    }

    /** Ours, with the offsets blanked (ZipFile doesn't expose them), and the stored entries' bytes. */
    private fun ours(file: File): Pair<List<ZipEntry>, Map<String, ByteArray>> {
        val input = BookInput.of(file.name, file.readBytes())
        val entries = ZipDirectory.entries(input)
        val stored = entries.filter { it.method == 0 && !it.name.endsWith("/") }
            .associate { it.name to ZipDirectory.storedContent(input, it)!! }
        entries.filter { it.method != 0 }.forEach { assertNull(ZipDirectory.storedContent(input, it), it.name) }
        return entries.map { it.copy(localHeaderOffset = -1) } to stored
    }

    private fun assertSameAsJdk(file: File) {
        val (jdkEntries, jdkStored) = jdk(file)
        val (ourEntries, ourStored) = ours(file)
        assertEquals(jdkEntries.joinToString("\n"), ourEntries.joinToString("\n"), file.name)
        assertEquals(jdkStored.keys, ourStored.keys)
        jdkStored.forEach { (name, bytes) -> assertContentEquals(bytes, ourStored[name], name) }
    }

    private fun zip(name: String, comment: String? = null, write: ZipOutputStream.() -> Unit): File =
        File(dir, name).apply { ZipOutputStream(outputStream()).use { out -> comment?.let(out::setComment); out.write() } }

    private fun ZipOutputStream.stored(name: String, bytes: ByteArray) {
        val crc = CRC32().apply { update(bytes) }
        putNextEntry(JdkEntry(name).apply { method = JdkEntry.STORED; size = bytes.size.toLong(); compressedSize = size; this.crc = crc.value })
        write(bytes)
        closeEntry()
    }

    private fun ZipOutputStream.deflated(name: String, bytes: ByteArray) {
        putNextEntry(JdkEntry(name))
        write(bytes)
        closeEntry()
    }

    @Test
    fun `the EPUB and Word fixtures`() {
        val resources = File("../integration-tests/src/test/resources")
        listOf("epub/pg132.epub", "epub/sun-tzu_the-art-of-war_lionel-giles.epub", "documents/contracts/mutual-nda.docx",
            "documents/papers/code-guide.docx").forEach { assertSameAsJdk(File(resources, it)) }
        val epub = File(resources, "epub/pg132.epub")
        val input = BookInput.of(epub.name, epub.readBytes())
        val mimetype = ZipDirectory.entries(input).first { it.name == "mimetype" }
        assertEquals("application/epub+zip", ZipDirectory.storedContent(input, mimetype)!!.decodeToString())
    }

    @Test
    fun `stored and deflated entries, folders, UTF-8 names and an archive comment`() {
        val random = Random(4)
        val file = zip("mixed.zip", comment = "made by a test, with PK\u0005\u0006 inside") {
            stored("mimetype", "application/epub+zip".encodeToByteArray())
            putNextEntry(JdkEntry("folder/")); closeEntry()
            deflated("folder/text.txt", "hello ".repeat(1000).encodeToByteArray())
            stored("niño/ñandú.bin", random.nextBytes(5000))
            deflated("random.bin", random.nextBytes(20_000))
            stored("empty", ByteArray(0))
        }
        assertSameAsJdk(file)
        assertEquals(
            listOf("mimetype", "folder/", "folder/text.txt", "niño/ñandú.bin", "random.bin", "empty"),
            ZipDirectory.entries(BookInput.of("mixed.zip", file.readBytes())).map { it.name },
        )
    }

    @Test
    fun `zip64, as ZipOutputStream writes past 65535 entries`() {
        val file = zip("many.zip") {
            for (i in 0 until 70_000) stored("e$i", if (i % 1000 == 0) "x$i".encodeToByteArray() else ByteArray(0))
        }
        assertSameAsJdk(file)
        assertEquals(70_000, ZipDirectory.entries(BookInput.of("many.zip", file.readBytes())).size)
    }

    @Test
    fun `a long comment holding the end record's signature`() {
        val file = zip("comment.zip", comment = "PK\u0005\u0006" + "-".repeat(300) + "PK\u0005\u0006 again " + "+".repeat(100)) {
            stored("a.txt", "a".encodeToByteArray())
            deflated("b.txt", "b".repeat(500).encodeToByteArray())
        }
        assertSameAsJdk(file)
    }

    @Test
    fun `an empty zip`() {
        val file = zip("empty.zip") {}
        assertEquals(emptyList(), ZipDirectory.entries(BookInput.of("empty.zip", file.readBytes())))
        assertEquals(0, ZipFile(file).use { it.size() })
    }

    @Test
    fun `what ZipFile refuses, we refuse`() {
        val good = zip("good.zip") { deflated("a.txt", "hello".repeat(100).encodeToByteArray()) }.readBytes()
        val cases = mapOf(
            "not a zip" to "PK but nothing else, just text that goes on for a while".encodeToByteArray(),
            "tiny" to byteArrayOf(0x50, 0x4b),
            "empty" to ByteArray(0),
            "cut in the directory" to good.copyOf(good.size - 30),
            "directory offset out of the file" to good.copyOf().also { b ->
                val end = good.size - 22
                b[end + 16] = 0x7f; b[end + 17] = 0x7f
            },
        )
        cases.forEach { (what, bytes) ->
            val file = File(dir, "bad.zip").apply { writeBytes(bytes) }
            assertFailsWith<ZipException>(what) { ZipFile(file).use { it.entries().toList() } }
            assertFailsWith<ZipFormatException>(what) { ZipDirectory.entries(BookInput.of("bad.zip", bytes)) }
        }
    }

    @Test
    fun `reads only what it needs`() {
        val file = zip("big.zip") {
            stored("mimetype", "application/epub+zip".encodeToByteArray())
            stored("big.bin", Random(1).nextBytes(3_000_000))
        }
        val bytes = file.readBytes()
        var read = 0L
        val counting = object : BookInput {
            override val name = "big.zip"
            override val path: String? = null
            override val size = bytes.size.toLong()
            override fun read(offset: Long, length: Int): ByteArray =
                BookInput.of(name, bytes).read(offset, length).also { read += it.size }
        }
        val mimetype = ZipDirectory.entries(counting).first { it.name == "mimetype" }
        assertEquals("application/epub+zip", ZipDirectory.storedContent(counting, mimetype)!!.decodeToString())
        assertTrue(read < 100_000, "read $read bytes of ${bytes.size}")
    }
}
