package rag.download

import rag.catalog.Delivery
import rag.catalog.FilesSource
import rag.catalog.ModelFile
import rag.catalog.PoolingKind
import rag.catalog.TokenizerKind
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlin.random.Random

internal fun bytes(n: Int, seed: Int) = Random(seed).nextBytes(n)
internal fun hex(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

/** A build of the given files (path to content), pinned at a fixed revision of `org/repo`. */
internal fun buildOf(vararg files: Pair<String, ByteArray>) = FilesSource(
    storedName = "test", repository = "org/repo", revision = "0123456789abcdef0123456789abcdef01234567",
    files = files.map { (p, b) -> ModelFile(p, b.size.toLong(), hex(b)) },
    modelFile = files[0].first, tokenizerFile = files.last().first, tokenizer = TokenizerKind.WORDPIECE,
    pooling = PoolingKind.MEAN, delivery = Delivery.DOWNLOAD, parity = null, minDeviceMemoryBytes = 0,
)

/** Serves [files] by URL; each switch below breaks it one way. */
internal class FakeHttp(private val files: Map<String, ByteArray>) : HttpSource {
    val requests = mutableListOf<Pair<String, Long>>()
    var ignoreRange = false
    var status: Int? = null
    var failToConnect = false
    /** Throw after this many body bytes (one response only, then cleared). */
    var dropAfter: Int? = null
    /** Send only this many bytes of the body, then end normally. */
    var truncateTo: Int? = null
    var extraBytes = 0
    var corrupt = false

    override fun get(url: String, from: Long): HttpSource.Response {
        requests += url to from
        if (failToConnect) throw IOException("connection refused")
        status?.let { return HttpSource.Response(it, ByteArrayInputStream(ByteArray(0))) }
        var whole = files[url] ?: return HttpSource.Response(404, ByteArrayInputStream(ByteArray(0)))
        if (corrupt) whole = whole.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        val partial = from > 0 && !ignoreRange
        var body = if (partial) whole.copyOfRange(from.toInt(), whole.size) else whole
        truncateTo?.let { body = body.copyOf(it) }
        body += ByteArray(extraBytes) { 7 }
        val drop = dropAfter.also { dropAfter = null }
        return HttpSource.Response(if (partial) 206 else 200, if (drop == null) ByteArrayInputStream(body) else Dropping(body, drop))
    }

    /** Returns at most the bytes before [limit], then throws on the next read. */
    private class Dropping(private val data: ByteArray, private val limit: Int) : InputStream() {
        private var pos = 0
        override fun read(): Int = if (pos >= limit) throw IOException("connection reset") else data[pos++].toInt() and 0xff
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= limit) throw IOException("connection reset")
            val n = minOf(len, limit - pos, data.size - pos)
            if (n <= 0) return -1
            System.arraycopy(data, pos, b, off, n); pos += n; return n
        }
    }
}
