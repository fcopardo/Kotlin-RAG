package rag.util

/**
 * SHA-256 (FIPS 180-4) in plain Kotlin (part 4c-3): the same digests as the JDK's `MessageDigest`, on every platform
 * (the browser's only SHA-256 is async). Feed it with [update], any number of times, then take [digest].
 *
 * State: the eight working words `h` (an `IntArray`, starting as [H0]), a 64-byte `block` buffer with `filled`
 * bytes in it, and `total`, the number of bytes fed so far (a `Long`). All arithmetic is on `Int`, wrapping.
 *
 * Rules:
 * 1. [update] checks `offset >= 0`, `length >= 0` and `offset + length <= bytes.size` (else
 *    `IllegalArgumentException`, from `require`), then copies the bytes into `block`; each time `block` is full
 *    (64 bytes) it compresses it (rule 3) and starts it again empty. `total += length`.
 * 2. [digest] pads: append the byte 0x80; append zero bytes until `filled == 56` (compressing a full block on the
 *    way when it fills); then the bit length `total * 8` as 8 bytes big-endian; that fills the block, which is
 *    compressed. The digest is the eight words of `h` as 4 bytes each, big-endian: 32 bytes. Then everything is reset
 *    to the initial state, so the object can hash again.
 * 3. Compressing a block: `w = IntArray(64)`; `w[t]` for t in 0..15 is block bytes 4t..4t+3 big-endian; for t in
 *    16..63, `w[t] = s1(w[t-2]) + w[t-7] + s0(w[t-15]) + w[t-16]` with
 *    `s0(x) = x.rotateRight(7) xor x.rotateRight(18) xor (x ushr 3)` and
 *    `s1(x) = x.rotateRight(17) xor x.rotateRight(19) xor (x ushr 10)`.
 *    Then `a..h` = `h[0]..h[7]`, and for t in 0..63:
 *    `t1 = h + S1(e) + ch(e, f, g) + K[t] + w[t]`, `t2 = S0(a) + maj(a, b, c)`,
 *    `h = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2`, with
 *    `S0(x) = x.rotateRight(2) xor x.rotateRight(13) xor x.rotateRight(22)`,
 *    `S1(x) = x.rotateRight(6) xor x.rotateRight(11) xor x.rotateRight(25)`,
 *    `ch(x, y, z) = (x and y) xor (x.inv() and z)`, `maj(x, y, z) = (x and y) xor (x and z) xor (y and z)`.
 *    Finally `h[0] += a` … `h[7] += h` (the working variable).
 *
 * Linear in the bytes fed: no allocation per byte, at most one `IntArray(64)` per block (or one reused).
 */
class Sha256 {
    private val h = H0.copyOf()
    private val block = ByteArray(64)
    private var filled = 0
    private var total = 0L
    private val w = IntArray(64)

    fun update(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): Unit {
        require(offset >= 0) { "offset must be >= 0" }
        require(length >= 0) { "length must be >= 0" }
        require(offset + length <= bytes.size) { "offset + length must be <= bytes.size" }
        for (i in 0 until length) absorb(bytes[offset + i].toInt() and 0xFF)
        total += length
    }

    fun digest(): ByteArray {
        val bits = total * 8
        absorb(0x80)
        while (filled != 56) absorb(0)
        for (i in 7 downTo 0) absorb(((bits ushr (8 * i)) and 0xFF).toInt())
        val out = ByteArray(32)
        for (i in 0 until 8) {
            val word = h[i]
            out[4 * i] = (word ushr 24).toByte()
            out[4 * i + 1] = (word ushr 16).toByte()
            out[4 * i + 2] = (word ushr 8).toByte()
            out[4 * i + 3] = word.toByte()
        }
        H0.copyInto(h)
        filled = 0
        total = 0
        return out
    }

    /** One byte into [block]; when it is full (64 bytes), compresses it and starts it again empty. */
    private fun absorb(b: Int) {
        block[filled] = b.toByte()
        filled++
        if (filled == 64) {
            compress()
            filled = 0
        }
    }

    /** Compresses [block] into [h] (rule 3 of the class KDoc). */
    private fun compress() {
        for (t in 0 until 16) {
            val i = 4 * t
            w[t] = ((block[i].toInt() and 0xFF) shl 24) or
                ((block[i + 1].toInt() and 0xFF) shl 16) or
                ((block[i + 2].toInt() and 0xFF) shl 8) or
                (block[i + 3].toInt() and 0xFF)
        }
        for (t in 16 until 64) {
            w[t] = s1(w[t - 2]) + w[t - 7] + s0(w[t - 15]) + w[t - 16]
        }
        var a = h[0]; var b = h[1]; var c = h[2]; var d = h[3]
        var e = h[4]; var f = h[5]; var g = h[6]; var hh = h[7] // hh: the eighth working word; h is the state
        for (t in 0 until 64) {
            val t1 = hh + S1(e) + ch(e, f, g) + K[t] + w[t]
            val t2 = S0(a) + maj(a, b, c)
            hh = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2
        }
        h[0] += a; h[1] += b; h[2] += c; h[3] += d
        h[4] += e; h[5] += f; h[6] += g; h[7] += hh
    }

    private fun s0(x: Int): Int = x.rotateRight(7) xor x.rotateRight(18) xor (x ushr 3)

    private fun s1(x: Int): Int = x.rotateRight(17) xor x.rotateRight(19) xor (x ushr 10)

    private fun S0(x: Int): Int = x.rotateRight(2) xor x.rotateRight(13) xor x.rotateRight(22)

    private fun S1(x: Int): Int = x.rotateRight(6) xor x.rotateRight(11) xor x.rotateRight(25)

    private fun ch(x: Int, y: Int, z: Int): Int = (x and y) xor (x.inv() and z)

    private fun maj(x: Int, y: Int, z: Int): Int = (x and y) xor (x and z) xor (y and z)

    companion object {
        /** The digest of [bytes]. */
        fun hash(bytes: ByteArray): ByteArray = Sha256().apply { update(bytes) }.digest()

        /** The round constants (FIPS 180-4 §4.2.2). */
        internal val K = intArrayOf(
            0x428a2f98.toInt(), 0x71374491.toInt(), 0xb5c0fbcf.toInt(), 0xe9b5dba5.toInt(), 0x3956c25b.toInt(),
            0x59f111f1.toInt(), 0x923f82a4.toInt(), 0xab1c5ed5.toInt(), 0xd807aa98.toInt(), 0x12835b01.toInt(),
            0x243185be.toInt(), 0x550c7dc3.toInt(), 0x72be5d74.toInt(), 0x80deb1fe.toInt(), 0x9bdc06a7.toInt(),
            0xc19bf174.toInt(), 0xe49b69c1.toInt(), 0xefbe4786.toInt(), 0x0fc19dc6.toInt(), 0x240ca1cc.toInt(),
            0x2de92c6f.toInt(), 0x4a7484aa.toInt(), 0x5cb0a9dc.toInt(), 0x76f988da.toInt(), 0x983e5152.toInt(),
            0xa831c66d.toInt(), 0xb00327c8.toInt(), 0xbf597fc7.toInt(), 0xc6e00bf3.toInt(), 0xd5a79147.toInt(),
            0x06ca6351.toInt(), 0x14292967.toInt(), 0x27b70a85.toInt(), 0x2e1b2138.toInt(), 0x4d2c6dfc.toInt(),
            0x53380d13.toInt(), 0x650a7354.toInt(), 0x766a0abb.toInt(), 0x81c2c92e.toInt(), 0x92722c85.toInt(),
            0xa2bfe8a1.toInt(), 0xa81a664b.toInt(), 0xc24b8b70.toInt(), 0xc76c51a3.toInt(), 0xd192e819.toInt(),
            0xd6990624.toInt(), 0xf40e3585.toInt(), 0x106aa070.toInt(), 0x19a4c116.toInt(), 0x1e376c08.toInt(),
            0x2748774c.toInt(), 0x34b0bcb5.toInt(), 0x391c0cb3.toInt(), 0x4ed8aa4a.toInt(), 0x5b9cca4f.toInt(),
            0x682e6ff3.toInt(), 0x748f82ee.toInt(), 0x78a5636f.toInt(), 0x84c87814.toInt(), 0x8cc70208.toInt(),
            0x90befffa.toInt(), 0xa4506ceb.toInt(), 0xbef9a3f7.toInt(), 0xc67178f2.toInt()
        )

        /** The initial hash value (FIPS 180-4 §5.3.3). */
        internal val H0 = intArrayOf(
            0x6a09e667.toInt(), 0xbb67ae85.toInt(), 0x3c6ef372.toInt(), 0xa54ff53a.toInt(), 0x510e527f.toInt(),
            0x9b05688c.toInt(), 0x1f83d9ab.toInt(), 0x5be0cd19.toInt()
        )
    }
}
