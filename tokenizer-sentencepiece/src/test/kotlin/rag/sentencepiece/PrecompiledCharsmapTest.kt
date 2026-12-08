package rag.sentencepiece

import org.junit.jupiter.api.Timeout
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** [PrecompiledCharsmap] (Phase 12 step 4c): a hand-built trie, then XLM-R's real map against `tokenizers`. */
@Timeout(30)
class PrecompiledCharsmapTest {
    /**
     * One key, "a" → offset 0 ("b"), and "q" → offset 2 ("" up to the end). Root unit 0: offset 256 (256 shl 10).
     * "a" (0x61): node 256 xor 0x61 = 353, label 0x61, has leaf, offset 1 → leaf 352 with value 0.
     * "q" (0x71): node 256 xor 0x71 = 369, label 0x71, has leaf, offset 1 → leaf 368 with value 2.
     */
    private fun blob(): ByteArray {
        val units = IntArray(370)
        units[0] = 256 shl 10
        units[353] = (1 shl 10) or 0x100 or 0x61
        units[352] = 0
        units[369] = (1 shl 10) or 0x100 or 0x71
        units[368] = 2
        val strings = byteArrayOf('b'.code.toByte(), 0, 'Z'.code.toByte())
        return ByteBuffer.allocate(4 + units.size * 4 + strings.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(units.size * 4); units.forEach { putInt(it) }; put(strings)
        }.array()
    }

    private val tiny = PrecompiledCharsmap(blob())

    @Test
    fun `a hand-built trie`() {
        assertContentEquals(intArrayOf(0), tiny.commonPrefixSearch("a".toByteArray()))
        assertContentEquals(intArrayOf(0), tiny.commonPrefixSearch("ab".toByteArray()))
        assertContentEquals(intArrayOf(), tiny.commonPrefixSearch("b".toByteArray()))
        assertContentEquals(intArrayOf(), tiny.commonPrefixSearch(ByteArray(0)))
        assertContentEquals(intArrayOf(), tiny.commonPrefixSearch(byteArrayOf(0, 'a'.code.toByte())))
        assertContentEquals(intArrayOf(2), tiny.commonPrefixSearch("q".toByteArray()))
        assertEquals("b", tiny.transform("a"))
        assertEquals("Z", tiny.transform("q"))   // no 0 byte after it: up to the end
        assertNull(tiny.transform("x"))
        assertEquals("xbxZ", tiny.normalize("xaxq"))
        assertEquals("ébé", tiny.normalize("éaé"))
        assertEquals("", tiny.normalize(""))
    }

    @Test
    fun `malformed blobs`() {
        for (bad in listOf(ByteArray(3), byteArrayOf(5, 0, 0, 0, 1, 2, 3, 4, 5), byteArrayOf(16, 0, 0, 0, 1, 2, 3, 4))) {
            val e = assertFailsWith<IllegalArgumentException> { PrecompiledCharsmap(bad) }
            assertEquals("bad precompiled charsmap", e.message)
        }
    }

    @Test
    fun `XLM-R's map normalizes as tokenizers does`() {
        val file = TestData.tokenizerJson(TestData.XLMR)
        val map = PrecompiledCharsmap(TokenizerJson.load(file).charsmap!!)
        val wrong = TestData.rows("charsmap").filter { map.normalize(it.text) != it.normalized }
            .map { "${TestData.show(it.text)} -> ${TestData.show(map.normalize(it.text))} (expected ${TestData.show(it.normalized!!)})" }
        assertEquals(emptyList(), wrong.take(10), "${wrong.size} of 188 differ")
        assertEquals("fi", map.normalize("ﬁ"))
        assertEquals("ABC", map.normalize("ＡＢＣ"))
    }
}
