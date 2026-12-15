package rag.platform

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class BookInputTest {
    private val bytes = ByteArray(300) { it.toByte() }
    private val input = BookInput.of("a.bin", bytes)

    @Test
    fun `bytes in memory read by range`() {
        assertEquals(300L, input.size)
        assertNull(input.path)
        assertEquals("a.bin", input.label)
        assertContentEquals(bytes.copyOfRange(10, 20), input.read(10, 10))
        assertContentEquals(bytes.copyOfRange(295, 300), input.read(295, 10))
        assertEquals(0, input.read(300, 10).size)
        assertEquals(0, input.read(1000, 10).size)
        assertFailsWith<IllegalArgumentException> { input.read(-1, 1) }
    }

    @Test
    fun `readAll joins the chunks`() {
        assertContentEquals(bytes, input.readAll(chunkSize = 7))
        assertContentEquals(ByteArray(0), BookInput.of("e", ByteArray(0)).readAll())
    }

    @Test
    fun `a folder has a path and no bytes`() {
        val folder = BookInput.folder("/projects/app", "app")
        assertEquals(true, folder.isFolder)
        assertEquals("/projects/app", folder.label)
        assertEquals(0L, folder.size)
        assertEquals(0, folder.read(0, 10).size)
        assertEquals(false, input.isFolder)
    }
}
