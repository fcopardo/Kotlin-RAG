package rag.platform.jvm

import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import rag.platform.EntryKind
import java.io.File
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

@Timeout(10)
class JvmFileSystemTest {
    @TempDir
    lateinit var dir: File

    private val fs = JvmFileSystem

    @Test
    fun `kind tells files, folders and links apart without following links`() {
        val file = File(dir, "a.txt").apply { writeText("hi") }
        val folder = File(dir, "sub").apply { mkdir() }
        val fileLink = File(dir, "to-file")
        val folderLink = File(dir, "to-folder")
        Files.createSymbolicLink(fileLink.toPath(), file.toPath())
        Files.createSymbolicLink(folderLink.toPath(), folder.toPath())
        val dangling = File(dir, "dangling")
        Files.createSymbolicLink(dangling.toPath(), File(dir, "nothing").toPath())

        assertEquals(EntryKind.FILE, fs.kind(file.path))
        assertEquals(EntryKind.FOLDER, fs.kind(folder.path))
        assertEquals(EntryKind.FOLDER, fs.kind(dir.path))
        assertEquals(EntryKind.LINK, fs.kind(fileLink.path))
        assertEquals(EntryKind.LINK, fs.kind(folderLink.path))
        assertEquals(EntryKind.LINK, fs.kind(dangling.path))
        assertNull(fs.kind(File(dir, "missing").path))
        assertNull(fs.kind("bad\u0000path"))
    }

    @Test
    fun `list gives names, empty when not a folder`() {
        File(dir, "a.txt").writeText("a")
        File(dir, ".hidden").writeText("h")
        File(dir, "sub").mkdir()
        File(dir, "sub/b.txt").writeText("b")
        assertEquals(setOf("a.txt", ".hidden", "sub"), fs.list(dir.path).toSet())
        assertEquals(3, fs.list(dir.path).size)
        assertEquals(listOf("b.txt"), fs.list(File(dir, "sub").path))
        assertEquals(emptyList(), fs.list(File(dir, "a.txt").path))
        assertEquals(emptyList(), fs.list(File(dir, "missing").path))
    }

    @Test
    fun `child and name are File's`() {
        assertEquals(File(dir, "x.pdf").path, fs.child(dir.path, "x.pdf"))
        assertEquals(File("books", "x.pdf").path, fs.child("books", "x.pdf"))
        assertEquals("x.pdf", fs.name(File(dir, "x.pdf").path))
        assertEquals("x.pdf", fs.name("x.pdf"))
        assertEquals("books", fs.name("a/books"))
    }

    @Test
    fun `open reads a file by range`() {
        val bytes = Random(7).nextBytes(300_000)
        val file = File(dir, "book.bin").apply { writeBytes(bytes) }
        val input = fs.open(file.path)
        assertEquals("book.bin", input.name)
        assertEquals(file.path, input.path)
        assertEquals(file.path, input.label)
        assertEquals(300_000L, input.size)
        val random = Random(3)
        repeat(200) {
            val offset = random.nextLong(0, 300_100)
            val length = random.nextInt(0, 70_000)
            val from = minOf(offset, 300_000L).toInt()
            val to = minOf(300_000L, offset + length).toInt()
            assertContentEquals(bytes.copyOfRange(from, maxOf(from, to)), input.read(offset, length), "read($offset, $length)")
        }
        assertEquals(0, input.read(300_000, 10).size)
        assertEquals(0, input.read(0, 0).size)
        assertFailsWith<IllegalArgumentException> { input.read(-1, 10) }
        assertFailsWith<IllegalArgumentException> { input.read(0, -1) }
    }

    @Test
    fun `an empty file and a file opened through a link`() {
        val empty = File(dir, "empty").apply { writeBytes(ByteArray(0)) }
        assertEquals(0L, fs.open(empty.path).size)
        assertEquals(0, fs.open(empty.path).read(0, 100).size)
        val file = File(dir, "a.txt").apply { writeText("hello") }
        val link = File(dir, "link.txt")
        Files.createSymbolicLink(link.toPath(), file.toPath())
        val input = fs.open(link.path)
        assertEquals("link.txt", input.name)
        assertContentEquals("hello".encodeToByteArray(), input.read(0, 100))
    }

    @Test
    fun `open refuses what isn't a file`() {
        val folder = File(dir, "sub").apply { mkdir() }
        assertEquals("Not a file: ${folder.path}", assertFailsWith<IllegalArgumentException> { fs.open(folder.path) }.message)
        val missing = File(dir, "missing").path
        assertEquals("Not a file: $missing", assertFailsWith<IllegalArgumentException> { fs.open(missing) }.message)
    }

    @Test
    fun `the platform hands out these services`() {
        assertEquals(JvmFileSystem, JvmPlatform.files)
        assertEquals("é", JvmPlatform.unicode.nfc("é"))
        assertEquals("fi", JvmPlatform.unicode.nfkc("ﬁ"))
    }
}
