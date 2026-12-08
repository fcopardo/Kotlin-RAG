package rag.download

import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [sha256Of] and [ModelDirs] (Phase 12 step 3; paths since 3c). */
@Timeout(20)
class HttpAndDirsTest {
    @TempDir
    lateinit var tmp: File

    private val file = bytes(10_000, 4)

    @Test
    fun `sha256 of known inputs`() {
        val abc = File(tmp, "abc").apply { writeText("abc") }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sha256Of(abc.path))
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", sha256Of(File(tmp, "empty").apply { writeBytes(ByteArray(0)) }.path))
        val big = bytes(3_000_000, 8)
        assertEquals(hex(big), sha256Of(File(tmp, "big").apply { writeBytes(big) }.path))
    }

    @Test
    fun `a build's folder and whether its files are there`() {
        val build = buildOf("onnx/model.onnx" to file, "vocab.txt" to ByteArray(10))
        val root = File(tmp, "models").path
        assertEquals(File(root, "repo").path, ModelDirs.dirOf(root, build))
        assertFalse(ModelDirs.present(root, build))
        File(root, "repo/onnx").mkdirs(); File(root, "repo/onnx/model.onnx").writeBytes(file); File(root, "repo/vocab.txt").writeBytes(ByteArray(9))
        assertFalse(ModelDirs.present(root, build), "wrong size")
        File(root, "repo/vocab.txt").writeBytes(ByteArray(10))
        assertTrue(ModelDirs.present(root, build))
    }
}
