package rag.download

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** Fetches a URL, from a byte offset (SPEC §20.1). Behind an interface so downloads are tested without a network. */
interface HttpSource {
    /**
     * Opens [url] from byte [from]: a `Range: bytes=<from>-` request when [from] > 0. The response's [Response.status]
     * is 206 when the server honoured the range, 200 when it sends the whole file, anything else on error.
     * Throws [IOException] when the server can't be reached.
     */
    fun get(url: String, from: Long): Response

    /** A response: its status and body. Closing it releases the connection. */
    class Response(val status: Int, val body: InputStream, private val onClose: () -> Unit = {}) : Closeable {
        override fun close() {
            try { body.close() } finally { onClose() }
        }
    }
}

/** [HttpSource] over [HttpURLConnection]: follows redirects (Hugging Face sends files from a CDN), times out. */
class JdkHttpSource(
    private val connectTimeoutMillis: Int = 15_000,
    private val readTimeoutMillis: Int = 60_000,
    private val userAgent: String = "kotlin-rag",
) : HttpSource {
    override fun get(url: String, from: Long): HttpSource.Response {
        var target = URL(url)
        repeat(MAX_REDIRECTS) {
            val c = target.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = connectTimeoutMillis
            c.readTimeout = readTimeoutMillis
            c.setRequestProperty("User-Agent", userAgent)
            if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
            val status = c.responseCode
            if (status in 300..399) {
                val location = c.getHeaderField("Location") ?: throw IOException("HTTP $status without a Location for $target")
                c.disconnect()
                target = URL(target, location)
                return@repeat
            }
            val body = if (status >= 400) (c.errorStream ?: java.io.ByteArrayInputStream(ByteArray(0))) else c.inputStream
            return HttpSource.Response(status, body) { c.disconnect() }
        }
        throw IOException("more than $MAX_REDIRECTS redirects for $url")
    }

    private companion object {
        const val MAX_REDIRECTS = 5
    }
}
