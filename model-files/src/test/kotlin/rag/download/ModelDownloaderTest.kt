package rag.download

import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [ModelDownloader] (Phase 12 step 3a). The first file is 200,000 bytes: chunks of 65,536 ×3 then 3,392. */
@Timeout(20)
class ModelDownloaderTest {
    @TempDir
    lateinit var dir: File

    private val model = bytes(200_000, 1)
    private val vocab = bytes(1_000, 2)
    private val build = buildOf("onnx/model.onnx" to model, "vocab.txt" to vocab)
    private val modelUrl = build.url(build.files[0])
    private val vocabUrl = build.url(build.files[1])
    private val http = FakeHttp(mapOf(modelUrl to model, vocabUrl to vocab))
    private var hashes = 0
    private val downloader = ModelDownloader(http) { hashes++; sha256Of(it) }

    private fun target(p: String) = File(dir, p)
    private fun part(p: String) = File(dir, "$p.part")

    private fun assertComplete() {
        assertContentEquals(model, target("onnx/model.onnx").readBytes())
        assertContentEquals(vocab, target("vocab.txt").readBytes())
        assertFalse(part("onnx/model.onnx").exists()); assertFalse(part("vocab.txt").exists())
    }

    @Test
    fun `a fresh download, chunk by chunk`() {
        val events = mutableListOf<DownloadProgress>()
        assertEquals(DownloadResult.DONE, downloader.download(build, dir, events::add))
        assertComplete()
        assertEquals(listOf(modelUrl to 0L, vocabUrl to 0L), http.requests)
        assertEquals(
            listOf(
                DownloadProgress("onnx/model.onnx", 65_536, 200_000, 65_536, 201_000),
                DownloadProgress("onnx/model.onnx", 131_072, 200_000, 131_072, 201_000),
                DownloadProgress("onnx/model.onnx", 196_608, 200_000, 196_608, 201_000),
                DownloadProgress("onnx/model.onnx", 200_000, 200_000, 200_000, 201_000),
                DownloadProgress("vocab.txt", 1_000, 1_000, 201_000, 201_000),
            ),
            events,
        )
        assertEquals(2, hashes)
    }

    @Test
    fun `files already in place are checked and kept`() {
        downloader.download(build, dir)
        http.requests.clear(); hashes = 0
        val events = mutableListOf<DownloadProgress>()
        assertEquals(DownloadResult.DONE, downloader.download(build, dir, events::add))
        assertEquals(emptyList(), http.requests)
        assertEquals(2, hashes)
        assertEquals(
            listOf(DownloadProgress("onnx/model.onnx", 200_000, 200_000, 200_000, 201_000), DownloadProgress("vocab.txt", 1_000, 1_000, 201_000, 201_000)),
            events,
        )
    }

    @Test
    fun `a wrong file in place is replaced`() {
        target("onnx").mkdirs()
        target("onnx/model.onnx").writeBytes(bytes(200_000, 99))
        target("vocab.txt").writeBytes(ByteArray(3))
        assertEquals(DownloadResult.DONE, downloader.download(build, dir))
        assertComplete()
        assertEquals(listOf(modelUrl to 0L, vocabUrl to 0L), http.requests)
    }

    @Test
    fun `a dropped connection keeps the part, and the next call resumes it`() {
        http.dropAfter = 70_000
        val e = assertFailsWith<DownloadException> { downloader.download(build, dir) }
        assertEquals("onnx/model.onnx: connection reset", e.message)
        assertEquals(70_000, part("onnx/model.onnx").length())
        assertFalse(target("onnx/model.onnx").exists())
        assertEquals(DownloadResult.DONE, downloader.download(build, dir))
        assertComplete()
        assertEquals(listOf(modelUrl to 0L, modelUrl to 70_000L, vocabUrl to 0L), http.requests)
    }

    @Test
    fun `a server that ignores the range sends the whole file again`() {
        target("onnx").mkdirs()
        part("onnx/model.onnx").writeBytes(model.copyOf(100_000))
        http.ignoreRange = true
        assertEquals(DownloadResult.DONE, downloader.download(build, dir))
        assertComplete()
        assertEquals(modelUrl to 100_000L, http.requests[0])
    }

    @Test
    fun `a part as long as the file, or longer, starts over`() {
        target("onnx").mkdirs()
        part("onnx/model.onnx").writeBytes(bytes(200_000, 5))
        assertEquals(DownloadResult.DONE, downloader.download(build, dir))
        assertComplete()
        assertEquals(modelUrl to 0L, http.requests[0])
    }

    @Test
    fun `a body that ends early keeps the part`() {
        http.truncateTo = 150_000
        val e = assertFailsWith<DownloadException> { downloader.download(build, dir) }
        assertEquals("onnx/model.onnx: 150000 of 200000 bytes", e.message)
        assertEquals(150_000, part("onnx/model.onnx").length())
    }

    @Test
    fun `a body longer than the file is refused and the part deleted`() {
        http.extraBytes = 10
        val e = assertFailsWith<DownloadException> { downloader.download(build, dir) }
        assertEquals("onnx/model.onnx: more than 200000 bytes", e.message)
        assertFalse(part("onnx/model.onnx").exists())
        assertFalse(target("onnx/model.onnx").exists())
    }

    @Test
    fun `bytes that don't match the catalog are deleted`() {
        http.corrupt = true
        val e = assertFailsWith<DownloadException> { downloader.download(build, dir) }
        assertEquals("onnx/model.onnx: SHA-256 does not match the catalog's", e.message)
        assertFalse(part("onnx/model.onnx").exists())
        assertFalse(target("onnx/model.onnx").exists())
    }

    @Test
    fun `an HTTP error keeps what was downloaded`() {
        target("onnx").mkdirs()
        part("onnx/model.onnx").writeBytes(model.copyOf(1_234))
        http.status = 404
        val e = assertFailsWith<DownloadException> { downloader.download(build, dir) }
        assertEquals("HTTP 404 for onnx/model.onnx", e.message)
        assertEquals(1_234, part("onnx/model.onnx").length())
    }

    @Test
    fun `no connection`() {
        http.failToConnect = true
        val e = assertFailsWith<DownloadException> { downloader.download(build, dir) }
        assertEquals("onnx/model.onnx: connection refused", e.message)
        assertTrue(e.cause is java.io.IOException)
    }

    @Test
    fun `cancelling keeps the part for later`() {
        var chunks = 0
        val result = downloader.download(build, dir, progress = { chunks++ }, cancelled = { chunks >= 2 })
        assertEquals(DownloadResult.CANCELLED, result)
        assertEquals(131_072, part("onnx/model.onnx").length())
        assertFalse(target("onnx/model.onnx").exists())
        assertEquals(DownloadResult.DONE, downloader.download(build, dir))
        assertComplete()
        assertEquals(modelUrl to 131_072L, http.requests[1])
    }
}
