package rag.embed

/**
 * One protobuf field as it is on the wire (SPEC §20.1): its [number], [wireType] and value, [varint] for
 * [Proto.VARINT], [bytes] otherwise (8 bytes for [Proto.I64], 4 for [Proto.I32], the payload for [Proto.LEN]).
 * Kept raw, so a message is written back byte for byte except where a field was replaced.
 */
class ProtoField(val number: Int, val wireType: Int, val varint: Long = 0, val bytes: ByteArray = ByteArray(0)) {
    /** A [Proto.LEN] field's payload as UTF-8 (strings). */
    fun string(): String = String(bytes, Charsets.UTF_8)

    override fun equals(other: Any?) = other is ProtoField && number == other.number && wireType == other.wireType &&
        varint == other.varint && bytes.contentEquals(other.bytes)
    override fun hashCode() = (number * 31 + wireType) * 31 + varint.hashCode() * 31 + bytes.contentHashCode()
    override fun toString() = "#$number/$wireType=" + if (wireType == Proto.VARINT) "$varint" else "${bytes.size}b"
}

/** The protobuf wire format, just enough to edit an ONNX graph without a protobuf library (SPEC §20.1). */
object Proto {
    const val VARINT = 0
    const val I64 = 1
    const val LEN = 2
    const val I32 = 5

    /**
     * The fields of the message in `bytes[from until to]`, in order. Per field:
     * 1. A key varint: `number = key ushr 3`, `wireType = key and 7`; number 0: IllegalArgumentException `bad field number`.
     * 2. [VARINT]: a varint. [I64]: the next 8 bytes. [I32]: the next 4. [LEN]: a varint length, then that many bytes.
     *    Any other wire type: IllegalArgumentException `unsupported wire type <wireType>`.
     * 3. A varint is little-endian base 128: each byte gives its low 7 bits (`(b and 0x7F).toLong() shl shift`, shift
     *    0, 7, 14, ...), and continues while its high bit (0x80) is set; more than 10 bytes: IllegalArgumentException
     *    `bad varint`.
     * 4. Reading past `to` anywhere: IllegalArgumentException `truncated protobuf`.
     */
    fun parse(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): List<ProtoField> {
        val out = ArrayList<ProtoField>()
        var p = from
        fun need(n: Int) { require(n >= 0 && p + n <= to) { "truncated protobuf" } }
        fun varint(): Long {
            var result = 0L; var shift = 0; var count = 0
            while (true) {
                need(1)
                val b = bytes[p++].toInt() and 0xFF
                count++
                require(count <= 10) { "bad varint" }
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
            }
        }
        while (p < to) {
            val key = varint()
            val number = (key ushr 3).toInt(); val wire = (key and 7).toInt()
            require(number != 0) { "bad field number" }
            out += when (wire) {
                VARINT -> ProtoField(number, wire, varint = varint())
                I64 -> { need(8); ProtoField(number, wire, bytes = bytes.copyOfRange(p, p + 8)).also { p += 8 } }
                I32 -> { need(4); ProtoField(number, wire, bytes = bytes.copyOfRange(p, p + 4)).also { p += 4 } }
                LEN -> { val n = varint(); require(n in 0..Int.MAX_VALUE.toLong()) { "truncated protobuf" }; need(n.toInt())
                         ProtoField(number, wire, bytes = bytes.copyOfRange(p, p + n.toInt())).also { p += n.toInt() } }
                else -> throw IllegalArgumentException("unsupported wire type $wire")
            }
        }
        return out
    }

    /**
     * The inverse of [parse]: per field, the key varint `(number shl 3) or wireType`, then the varint ([VARINT]), the
     * bytes as they are ([I64], [I32]), or the length as a varint and the bytes ([LEN]). Varints are written in as few
     * bytes as possible, the value taken as unsigned (`ushr`), so `write(parse(b))` equals `b` for any message a
     * protobuf library wrote.
     */
    fun write(fields: List<ProtoField>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun varint(v: Long) { var x = v; while (x and 0x7FL.inv() != 0L) { out.write(((x and 0x7F) or 0x80).toInt()); x = x ushr 7 }; out.write(x.toInt()) }
        for (f in fields) {
            varint((f.number.toLong() shl 3) or f.wireType.toLong())
            when (f.wireType) {
                VARINT -> varint(f.varint)
                LEN -> { varint(f.bytes.size.toLong()); out.write(f.bytes) }
                else -> out.write(f.bytes)
            }
        }
        return out.toByteArray()
    }

    /** A [LEN] field. */
    fun len(number: Int, bytes: ByteArray) = ProtoField(number, LEN, bytes = bytes)

    /** A string field. */
    fun string(number: Int, value: String) = len(number, value.toByteArray(Charsets.UTF_8))
}
