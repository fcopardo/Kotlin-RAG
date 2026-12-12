package rag.util

import org.junit.jupiter.api.Timeout
import java.security.MessageDigest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@Timeout(10)
class Sha256Test {
    private fun jdk(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    @Test
    fun `the FIPS 180-4 examples`() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Sha256.hash(ByteArray(0)).toHex())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Sha256.hash("abc".encodeToByteArray()).toHex())
        assertEquals(
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            Sha256.hash("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq".encodeToByteArray()).toHex(),
        )
    }

    @Test
    fun `every length up to three blocks, as the JDK`() {
        val random = Random(11)
        for (length in 0..200) {
            val bytes = random.nextBytes(length)
            assertEquals(jdk(bytes).toHex(), Sha256.hash(bytes).toHex(), "length $length")
        }
    }

    @Test
    fun `fed in random pieces, the same as whole`() {
        val random = Random(5)
        val bytes = random.nextBytes(1_000_003)
        val sha = Sha256()
        var at = 0
        while (at < bytes.size) {
            val n = minOf(bytes.size - at, random.nextInt(0, 5000))
            sha.update(bytes, at, n)
            at += n
        }
        assertContentEquals(jdk(bytes), sha.digest())
    }

    @Test
    fun `digest resets, so the object hashes again`() {
        val sha = Sha256()
        sha.update("abc".encodeToByteArray())
        sha.digest()
        sha.update("abc".encodeToByteArray())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sha.digest().toHex())
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", sha.digest().toHex())
    }

    @Test
    fun `update takes a range and checks it`() {
        val bytes = "xxabcxx".encodeToByteArray()
        val sha = Sha256()
        sha.update(bytes, 2, 3)
        assertEquals(Sha256.hash("abc".encodeToByteArray()).toHex(), sha.digest().toHex())
        assertFailsWith<IllegalArgumentException> { Sha256().update(bytes, -1, 2) }
        assertFailsWith<IllegalArgumentException> { Sha256().update(bytes, 5, 3) }
        assertFailsWith<IllegalArgumentException> { Sha256().update(bytes, 0, -1) }
    }

    @Test
    fun `fast enough for whole books`() {
        val bytes = Random(2).nextBytes(32 * 1024 * 1024)
        Sha256.hash(bytes.copyOf(1024 * 1024)) // warm-up
        val start = System.nanoTime()
        val digest = Sha256.hash(bytes)
        val seconds = (System.nanoTime() - start) / 1e9
        assertContentEquals(jdk(bytes), digest)
        assertTrue(seconds < 3.0, "32 MB took $seconds s")
    }
}
