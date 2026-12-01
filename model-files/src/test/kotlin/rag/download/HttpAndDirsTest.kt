package rag.download

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [JdkHttpSource], [sha256Of] and [ModelDirs] (Phase 12 step 3, Claude's parts). */
@Timeout(20)
class HttpAndDirsTest {
    @TempDir
    lateinit var tmp: File

    private val file = bytes(10_000, 4)

    private fun serve(block: (String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/file") { ex ->
            val range = ex.requestHeaders.getFirst("Range")
            val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
            val body = file.copyOfRange(from, file.size)
            ex.sendResponseHeaders(if (range != null) 206 else 200, body.size.toLong()); ex.responseBody.use { it.write(body) }
        }
        server.createContext("/moved") { ex -> ex.responseHeaders.add("Location", "/file"); ex.sendResponseHeaders(302, -1); ex.close() }
        server.createContext("/gone") { ex -> val b = "gone".toByteArray(); ex.sendResponseHeaders(404, b.size.toLong()); ex.responseBody.use { it.write(b) } }
        server.start()
        try { block("http://127.0.0.1:${server.address.port}") } finally { server.stop(0) }
    }

    @Test
    fun `whole files, ranges, redirects and errors`() = serve { base ->
        val http = JdkHttpSource()
        http.get("$base/file", 0).use { assertEquals(200, it.status); assertContentEquals(file, it.body.readBytes()) }
        http.get("$base/file", 9_000).use { assertEquals(206, it.status); assertContentEquals(file.copyOfRange(9_000, 10_000), it.body.readBytes()) }
        http.get("$base/moved", 0).use { assertEquals(200, it.status); assertContentEquals(file, it.body.readBytes()) }
        http.get("$base/gone", 0).use { assertEquals(404, it.status) }
        assertFailsWith<IOException> { http.get("http://127.0.0.1:9/file", 0) }
    }

    @Test
    fun `a real download through the HTTP source`() = serve { base ->
        val build = buildOf("onnx/model.onnx" to file)
        val http = object : HttpSource {
            override fun get(url: String, from: Long) = JdkHttpSource().get("$base/file", from)
        }
        val dir = File(tmp, "m")
        File(dir, "onnx").mkdirs(); File(dir, "onnx/model.onnx.part").writeBytes(file.copyOf(4_000))
        assertEquals(DownloadResult.DONE, ModelDownloader(http).download(build, dir))
        assertContentEquals(file, File(dir, "onnx/model.onnx").readBytes())
    }

    @Test
    fun `sha256 of known inputs`() {
        val abc = File(tmp, "abc").apply { writeText("abc") }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sha256Of(abc))
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", sha256Of(File(tmp, "empty").apply { writeBytes(ByteArray(0)) }))
        val big = bytes(3_000_000, 8)
        assertEquals(hex(big), sha256Of(File(tmp, "big").apply { writeBytes(big) }))
    }

    @Test
    fun `a build's folder and whether its files are there`() {
        val build = buildOf("onnx/model.onnx" to file, "vocab.txt" to ByteArray(10))
        val root = File(tmp, "models")
        assertEquals(File(root, "repo"), ModelDirs.dirOf(root, build))
        assertFalse(ModelDirs.present(root, build))
        File(root, "repo/onnx").mkdirs(); File(root, "repo/onnx/model.onnx").writeBytes(file); File(root, "repo/vocab.txt").writeBytes(ByteArray(9))
        assertFalse(ModelDirs.present(root, build), "wrong size")
        File(root, "repo/vocab.txt").writeBytes(ByteArray(10))
        assertTrue(ModelDirs.present(root, build))
    }
}
