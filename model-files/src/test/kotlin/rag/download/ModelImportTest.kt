package rag.download

import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** [ModelImport] (Phase 12 step 3b): files the user got themselves, checked and put in place. */
@Timeout(20)
class ModelImportTest {
    @TempDir
    lateinit var tmp: File

    private val model = bytes(5_000, 1)
    private val data = bytes(20_000, 2)
    private val tokenizer = bytes(3_000, 3)
    private val build = buildOf("onnx/model.onnx" to model, "onnx/model.onnx_data" to data, "tokenizer.json" to tokenizer)
    private var hashes = 0
    private val import = ModelImport { hashes++; sha256Of(it) }
    private val dest by lazy { File(tmp, "models/repo") }

    private fun folder(name: String, vararg files: Pair<String, ByteArray>) =
        File(tmp, name).apply { files.forEach { (p, b) -> File(this, p).apply { parentFile.mkdirs(); writeBytes(b) } } }

    private fun assertImported() {
        assertContentEquals(model, File(dest, "onnx/model.onnx").readBytes())
        assertContentEquals(data, File(dest, "onnx/model.onnx_data").readBytes())
        assertContentEquals(tokenizer, File(dest, "tokenizer.json").readBytes())
        assertEquals(emptyList(), dest.walk().filter { it.name.endsWith(".part") }.map { it.path }.toList())
    }

    @Test
    fun `the repository's layout`() {
        val src = folder("download", "onnx/model.onnx" to model, "onnx/model.onnx_data" to data, "tokenizer.json" to tokenizer)
        assertEquals(emptyList(), import.check(build, src.path))
        assertEquals(3, hashes)
        assertEquals(emptyList(), import.import(build, src.path, dest.path))
        assertImported()
    }

    @Test
    fun `files saved flat from a browser`() {
        val src = folder("Downloads", "model.onnx" to model, "model.onnx_data" to data, "tokenizer.json" to tokenizer, "other.pdf" to ByteArray(9))
        assertEquals(File(src, "model.onnx").path, import.locate(build, src.path, build.files[0]))
        assertEquals(emptyList(), import.import(build, src.path, dest.path))
        assertImported()
    }

    @Test
    fun `the repository's path wins over a flat copy`() {
        val src = folder("both", "onnx/model.onnx" to model, "model.onnx" to ByteArray(1))
        assertEquals(File(src, "onnx/model.onnx").path, import.locate(build, src.path, build.files[0]))
    }

    @Test
    fun `what is wrong, one line per file, and nothing copied`() {
        val src = folder("bad", "model.onnx" to model.copyOf(4_999), "onnx/model.onnx_data" to bytes(20_000, 9))
        val problems = listOf(
            "onnx/model.onnx: 4999 bytes, expected 5000",
            "onnx/model.onnx_data: SHA-256 does not match the catalog's",
            "missing tokenizer.json",
        )
        hashes = 0
        assertEquals(problems, import.check(build, src.path))
        assertEquals(1, hashes, "only files of the right size are hashed")
        assertEquals(problems, import.import(build, src.path, dest.path))
        assertFalse(dest.exists() && dest.walk().any { it.isFile })
    }

    @Test
    fun `a flat name two files share finds neither`() {
        val twins = buildOf("a/x.bin" to model, "b/x.bin" to data)
        val src = folder("twins", "x.bin" to model)
        assertNull(import.locate(twins, src.path, twins.files[0]))
        assertEquals(listOf("missing a/x.bin", "missing b/x.bin"), import.check(twins, src.path))
    }

    @Test
    fun `an older file in the destination is replaced`() {
        folder("models/repo", "tokenizer.json" to bytes(3_000, 7))
        val src = folder("new", "onnx/model.onnx" to model, "onnx/model.onnx_data" to data, "tokenizer.json" to tokenizer)
        assertEquals(emptyList(), import.import(build, src.path, dest.path))
        assertImported()
    }

    @Test
    fun `importing from the destination itself keeps the files`() {
        folder("models/repo", "onnx/model.onnx" to model, "onnx/model.onnx_data" to data, "tokenizer.json" to tokenizer)
        assertEquals(emptyList(), import.import(build, dest.path, dest.path))
        assertImported()
    }

    @Test
    fun `plan matches picked files by the repository's layout, then by name at the top`() {
        val (m, d, t) = build.files
        assertEquals(mapOf(m to "onnx/model.onnx", d to "onnx/model.onnx_data", t to "tokenizer.json"),
            import.plan(build, setOf("onnx/model.onnx", "onnx/model.onnx_data", "tokenizer.json", "README.md")))
        assertEquals(mapOf(m to "model.onnx", d to "model.onnx_data", t to "tokenizer.json"),
            import.plan(build, setOf("model.onnx", "model.onnx_data", "tokenizer.json")))
        assertEquals(mapOf(m to "onnx/model.onnx", t to "tokenizer.json"),
            import.plan(build, setOf("onnx/model.onnx", "model.onnx", "tokenizer.json", "sub/model.onnx_data")), "the layout wins; a deeper copy isn't looked for")
        val twins = buildOf("a/x.bin" to ByteArray(1), "b/x.bin" to ByteArray(2))
        assertEquals(mapOf(twins.files[1] to "b/x.bin"), import.plan(twins, setOf("x.bin", "b/x.bin")), "a shared name is never taken flat")
    }
}
