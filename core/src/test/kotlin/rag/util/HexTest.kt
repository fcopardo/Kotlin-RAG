package rag.util

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

class HexTest {
    @Test
    fun `same as the per-byte format it replaces`() {
        assertEquals("", ByteArray(0).toHex())
        assertEquals("00017f80ff", byteArrayOf(0, 1, 127, -128, -1).toHex())
        val random = Random(1)
        repeat(100) {
            val bytes = random.nextBytes(random.nextInt(0, 64))
            assertEquals(bytes.joinToString("") { "%02x".format(it) }, bytes.toHex())
        }
    }
}
