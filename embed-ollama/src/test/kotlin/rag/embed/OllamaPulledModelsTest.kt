package rag.embed

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Timeout
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [OllamaEmbedder.pulledModels] and [OllamaEmbedder.serves] (Phase 12 step 2). */
@Timeout(20)
class OllamaPulledModelsTest {
    private fun serve(status: Int, body: String, block: (String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/tags") { ex ->
            val bytes = body.toByteArray(); ex.sendResponseHeaders(status, bytes.size.toLong()); ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try { block("http://127.0.0.1:${server.address.port}") } finally { server.stop(0) }
    }

    @Test
    fun `pulled names come from the tags`() = serve(200, """{"models":[{"name":"embeddinggemma:latest","size":1},{"name":"qwen3-embedding:0.6b"}]}""") {
        assertEquals(setOf("embeddinggemma:latest", "qwen3-embedding:0.6b"), OllamaEmbedder.pulledModels("$it/"))
    }

    @Test
    fun `unreachable or failing Ollama gives null`() {
        assertNull(OllamaEmbedder.pulledModels("http://127.0.0.1:9"))
        serve(500, "oops") { assertNull(OllamaEmbedder.pulledModels(it)) }
        serve(200, "not json") { assertNull(OllamaEmbedder.pulledModels(it)) }
    }

    @Test
    fun `a tag serves its model`() {
        assertTrue(OllamaEmbedder.serves("embeddinggemma:latest", "embeddinggemma"))
        assertTrue(OllamaEmbedder.serves("embeddinggemma", "embeddinggemma"))
        assertTrue(OllamaEmbedder.serves("qwen3-embedding:0.6b", "qwen3-embedding:0.6b"))
        assertFalse(OllamaEmbedder.serves("qwen3-embedding:4b", "qwen3-embedding:0.6b"))
        assertFalse(OllamaEmbedder.serves("embeddinggemma-x:latest", "embeddinggemma"))
    }
}
