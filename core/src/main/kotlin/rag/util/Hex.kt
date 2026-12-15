package rag.util

private const val HEX_DIGITS = "0123456789abcdef"

/** The bytes as lower-case hex, two digits each: what `"%02x".format` gave per byte. */
fun ByteArray.toHex(): String {
    val out = CharArray(size * 2)
    for (i in indices) {
        val b = this[i].toInt() and 0xFF
        out[2 * i] = HEX_DIGITS[b ushr 4]
        out[2 * i + 1] = HEX_DIGITS[b and 0x0F]
    }
    return out.concatToString()
}
