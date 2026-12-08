package rag.download

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

/** [HttpSources.default] (Ktor over OkHttp; Phase 12 step 3c, part 3c-a), against servers on this machine. */
@Timeout(30)
class KtorHttpSourceTest {
    @TempDir
    lateinit var tmp: File

    private val file = bytes(300_000, 4)
    private val agents = mutableListOf<String?>()

    /** Serves `/file` (ranges honoured), `/gone` (404 "gone") and `/slow` (headers after 3 s). */
    private fun fileServer(): HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/file") { ex ->
            agents += ex.requestHeaders.getFirst("User-Agent")
            val range = ex.requestHeaders.getFirst("Range")
            val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
            val body = file.copyOfRange(from, file.size)
            ex.sendResponseHeaders(if (range != null) 206 else 200, body.size.toLong()); ex.responseBody.use { it.write(body) }
        }
        createContext("/gone") { ex -> val b = "gone".toByteArray(); ex.sendResponseHeaders(404, b.size.toLong()); ex.responseBody.use { it.write(b) } }
        createContext("/slow") { ex -> Thread.sleep(3_000); ex.sendResponseHeaders(200, 1); ex.responseBody.use { it.write(1) } }
        executor = java.util.concurrent.Executors.newCachedThreadPool()
        start()
    }

    /** A second server (another host:port) that redirects everything to [to]. */
    private fun redirector(to: String): HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex -> ex.responseHeaders.add("Location", to + ex.requestURI.path); ex.sendResponseHeaders(302, -1); ex.close() }
        start()
    }

    private fun HttpServer.base() = "http://127.0.0.1:${address.port}"

    private fun servers(block: suspend (base: String, moved: String) -> Unit) {
        val files = fileServer()
        val moved = redirector(files.base())
        try { runBlocking { block(files.base(), moved.base()) } } finally { moved.stop(0); files.stop(0) }
    }

    private suspend fun HttpSource.fetch(url: String, from: Long): Pair<Int, ByteArray> = get(url, from) { r ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8_192)
        while (true) { val n = r.read(buffer); if (n < 0) break; out.write(buffer, 0, n) }
        r.status to out.toByteArray()
    }

    @Test
    fun `whole files, ranges, redirects to another host, and error statuses`() = servers { base, moved ->
        val http = HttpSources.default(userAgent = "rag-test")
        http.fetch("$base/file", 0).let { (s, b) -> assertEquals(200, s); assertContentEquals(file, b) }
        http.fetch("$base/file", 250_000).let { (s, b) -> assertEquals(206, s); assertContentEquals(file.copyOfRange(250_000, 300_000), b) }
        http.fetch("$moved/file", 100_000).let { (s, b) -> assertEquals(206, s, "the range survives the redirect"); assertContentEquals(file.copyOfRange(100_000, 300_000), b) }
        http.fetch("$base/gone", 0).let { (s, b) -> assertEquals(404, s); assertEquals("gone", b.decodeToString()) }
        assertEquals<List<String?>>(listOf("rag-test", "rag-test", "rag-test"), agents)
    }

    @Test
    fun `an unreachable server and a silent one are IOExceptions`() = servers { base, _ ->
        assertFailsWith<IOException> { HttpSources.default().fetch("http://127.0.0.1:9/file", 0) }
        assertFailsWith<IOException> { HttpSources.default(readTimeoutMillis = 500).fetch("$base/slow", 0) }
    }

    @Test
    fun `what the block throws reaches the caller unchanged`() = servers { base, _ ->
        val thrown = IllegalStateException("from the block")
        val caught = assertFailsWith<IllegalStateException> { HttpSources.default().get<Unit>("$base/file", 0) { throw thrown } }
        assertSame(thrown, caught)
        val io = DownloadException("from the block too")
        assertSame(io, assertFailsWith<DownloadException> { HttpSources.default().get<Unit>("$base/file", 0) { throw io } })
    }

    @Test
    fun `a real download through it resumes a part and follows a redirect`() = servers { _, moved ->
        val build = buildOf("onnx/model.onnx" to file)
        val http = object : HttpSource {
            private val real = HttpSources.default()
            override suspend fun <T> get(url: String, from: Long, block: suspend (HttpSource.Response) -> T) = real.get("$moved/file", from, block)
        }
        val dir = File(tmp, "m")
        File(dir, "onnx").mkdirs(); File(dir, "onnx/model.onnx.part").writeBytes(file.copyOf(40_000))
        val events = ModelDownloader(http).download(build, dir.path).toList()
        assertContentEquals(file, File(dir, "onnx/model.onnx").readBytes())
        assertEquals(300_000, events.last().doneBytes)
    }
}
