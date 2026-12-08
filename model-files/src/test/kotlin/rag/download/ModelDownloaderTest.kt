package rag.download

import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [ModelDownloader] (Phase 12 step 3c). The first file is 200,000 bytes: reads of 65,536 ×3 then 3,392. */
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
    private fun download(): List<DownloadProgress> = runBlocking { downloader.download(build, dir.path).toList() }
    private fun fails(): DownloadException = assertFailsWith<DownloadException> { download() }

    private fun assertComplete() {
        assertContentEquals(model, target("onnx/model.onnx").readBytes())
        assertContentEquals(vocab, target("vocab.txt").readBytes())
        assertFalse(part("onnx/model.onnx").exists()); assertFalse(part("vocab.txt").exists())
    }

    @AfterEach
    fun everyResponseIsReleased() = assertEquals(0, http.open, "responses left open")

    @Test
    fun `nothing happens until the flow is collected`() {
        downloader.download(build, dir.path)
        assertEquals(emptyList(), http.requests)
        assertFalse(target("onnx").exists())
    }

    @Test
    fun `a fresh download, read by read`() {
        val events = download()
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
        download()
        http.requests.clear(); hashes = 0
        val events = download()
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
        download()
        assertComplete()
        assertEquals(listOf(modelUrl to 0L, vocabUrl to 0L), http.requests)
    }

    @Test
    fun `a dropped connection keeps the part, and the next collection resumes it`() {
        http.dropAfter = 70_000
        val e = fails()
        assertEquals("onnx/model.onnx: connection reset", e.message)
        assertTrue(e.cause is java.io.IOException)
        assertEquals(70_000, part("onnx/model.onnx").length())
        assertFalse(target("onnx/model.onnx").exists())
        download()
        assertComplete()
        assertEquals(listOf(modelUrl to 0L, modelUrl to 70_000L, vocabUrl to 0L), http.requests)
    }

    @Test
    fun `a server that ignores the range sends the whole file again`() {
        target("onnx").mkdirs()
        part("onnx/model.onnx").writeBytes(model.copyOf(100_000))
        http.ignoreRange = true
        download()
        assertComplete()
        assertEquals(modelUrl to 100_000L, http.requests[0])
    }

    @Test
    fun `a part as long as the file, or longer, starts over`() {
        target("onnx").mkdirs()
        part("onnx/model.onnx").writeBytes(bytes(200_000, 5))
        download()
        assertComplete()
        assertEquals(modelUrl to 0L, http.requests[0])
    }

    @Test
    fun `a body that ends early keeps the part`() {
        http.truncateTo = 150_000
        assertEquals("onnx/model.onnx: 150000 of 200000 bytes", fails().message)
        assertEquals(150_000, part("onnx/model.onnx").length())
    }

    @Test
    fun `a body longer than the file is refused and the part deleted`() {
        http.extraBytes = 10
        assertEquals("onnx/model.onnx: more than 200000 bytes", fails().message)
        assertFalse(part("onnx/model.onnx").exists())
        assertFalse(target("onnx/model.onnx").exists())
    }

    @Test
    fun `bytes that don't match the catalog are deleted`() {
        http.corrupt = true
        assertEquals("onnx/model.onnx: SHA-256 does not match the catalog's", fails().message)
        assertFalse(part("onnx/model.onnx").exists())
        assertFalse(target("onnx/model.onnx").exists())
    }

    @Test
    fun `an HTTP error keeps what was downloaded`() {
        target("onnx").mkdirs()
        part("onnx/model.onnx").writeBytes(model.copyOf(1_234))
        http.status = 404
        assertEquals("HTTP 404 for onnx/model.onnx", fails().message)
        assertEquals(1_234, part("onnx/model.onnx").length())
    }

    @Test
    fun `no connection`() {
        http.failToConnect = true
        val e = fails()
        assertEquals("onnx/model.onnx: connection refused", e.message)
        assertTrue(e.cause is java.io.IOException)
    }

    @Test
    fun `a collector that stops keeps exactly what it saw, and the next collection resumes`() {
        val seen = runBlocking { downloader.download(build, dir.path).take(2).toList() }
        assertEquals(131_072, seen.last().fileBytes)
        assertEquals(131_072, part("onnx/model.onnx").length())
        assertFalse(target("onnx/model.onnx").exists())
        download()
        assertComplete()
        assertEquals(modelUrl to 131_072L, http.requests[1])
    }

    @Test
    fun `cancelling the collecting coroutine stops the download`() = runBlocking {
        var events = 0
        val job = launch { downloader.download(build, dir.path).collect { events++; if (events == 1) yield() } }
        while (events == 0) yield()
        job.cancel(); job.join()
        assertTrue(job.isCancelled)
        assertTrue(part("onnx/model.onnx").length() in 65_536L..131_072L, "part: ${part("onnx/model.onnx").length()}")
        assertFalse(target("onnx/model.onnx").exists())
        assertEquals(listOf(modelUrl to 0L), http.requests)
    }
}
