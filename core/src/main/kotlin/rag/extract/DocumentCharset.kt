package rag.extract

/** Reads a text file as UTF-8, falling back to Latin-1 for files that are not valid UTF-8. A leading BOM is dropped. */
object DocumentCharset {
    fun decode(bytes: ByteArray): String = (strictUtf8(bytes) ?: latin1(bytes)).removePrefix("\uFEFF")

    /** [bytes] as UTF-8, or null when they aren't valid UTF-8. */
    fun strictUtf8(bytes: ByteArray): String? = try {
        bytes.decodeToString(throwOnInvalidSequence = true)
    } catch (e: CharacterCodingException) {
        null
    }

    /** [bytes] as ISO-8859-1 (Latin-1): each byte is the character with that code. */
    fun latin1(bytes: ByteArray): String = CharArray(bytes.size) { (bytes[it].toInt() and 0xFF).toChar() }.concatToString()
}
