package rag.embed

import org.junit.jupiter.api.Timeout
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** [Proto] (Phase 12 step 5x). */
@Timeout(10)
class ProtoTest {
    private fun b(vararg x: Int) = ByteArray(x.size) { x[it].toByte() }

    @Test
    fun `the four wire types`() {
        val fields = Proto.parse(b(0x08, 0x96, 0x01, 0x12, 0x03, 0x61, 0x62, 0x63, 0x19, 1, 2, 3, 4, 5, 6, 7, 8, 0x25, 9, 8, 7, 6))
        assertEquals(listOf(ProtoField(1, Proto.VARINT, varint = 150), Proto.len(2, "abc".toByteArray()), ProtoField(3, Proto.I64, bytes = b(1, 2, 3, 4, 5, 6, 7, 8)),
            ProtoField(4, Proto.I32, bytes = b(9, 8, 7, 6))), fields)
        assertEquals("abc", fields[1].string())
        assertEquals(emptyList(), Proto.parse(ByteArray(0)))
    }

    @Test
    fun `a slice, big field numbers and long varints`() {
        assertEquals(listOf(ProtoField(1, Proto.VARINT, varint = 1)), Proto.parse(b(0xFF, 0x08, 0x01, 0xFF), 1, 3))
        val big = ProtoField(300, Proto.VARINT, varint = -1)
        val bytes = Proto.write(listOf(big))
        assertContentEquals(b(0xE0, 0x12, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0x01), bytes)
        assertEquals(listOf(big), Proto.parse(bytes))
        assertContentEquals(b(0x08, 0x00), Proto.write(listOf(ProtoField(1, Proto.VARINT, varint = 0))))
        assertContentEquals(b(0x0A, 0x00), Proto.write(listOf(Proto.len(1, ByteArray(0)))))
        val long = Proto.len(2, ByteArray(300) { 7 })
        assertContentEquals(b(0x12, 0xAC, 0x02), Proto.write(listOf(long)).copyOf(3))
        assertEquals(listOf(long), Proto.parse(Proto.write(listOf(long))))
    }

    @Test
    fun `ONNX files come back byte for byte`() {
        for (name in listOf("dq-gather", "dq-gather-nozp", "dq-perrow", "dq-shared", "gather-dq")) {
            val bytes = javaClass.getResourceAsStream("/graphs/$name.pb")!!.readBytes()
            assertContentEquals(bytes, Proto.write(Proto.parse(bytes)), name)
            val graph = Proto.parse(bytes).single { it.number == 7 }
            assertContentEquals(graph.bytes, Proto.write(Proto.parse(graph.bytes)), "$name graph")
        }
    }

    @Test
    fun `malformed input`() {
        fun bad(message: String, vararg x: Int) = assertEquals(message, assertFailsWith<IllegalArgumentException> { Proto.parse(b(*x)) }.message)
        bad("truncated protobuf", 0x12, 0x05, 0x61)
        bad("truncated protobuf", 0x08)
        bad("truncated protobuf", 0x08, 0x96)
        bad("truncated protobuf", 0x19, 1, 2)
        bad("unsupported wire type 3", 0x0B)
        bad("bad field number", 0x00, 0x01)
        bad("bad varint", 0x08, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0x01)
    }
}
