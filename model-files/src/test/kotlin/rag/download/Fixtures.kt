package rag.download

import rag.catalog.Delivery
import rag.catalog.FilesSource
import rag.catalog.ModelFile
import rag.catalog.PoolingKind
import rag.catalog.TokenizerKind
import java.io.IOException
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

/** Serves [files] by URL; each switch below breaks it one way. Counts open responses (each must be released). */
internal class FakeHttp(private val files: Map<String, ByteArray>) : HttpSource {
    val requests = mutableListOf<Pair<String, Long>>()
    var open = 0
    var ignoreRange = false
    var status: Int? = null
    var failToConnect = false
    /** Throw after this many body bytes (one response only, then cleared). */
    var dropAfter: Int? = null
    /** Send only this many bytes of the body, then end normally. */
    var truncateTo: Int? = null
    var extraBytes = 0
    var corrupt = false

    override suspend fun <T> get(url: String, from: Long, block: suspend (HttpSource.Response) -> T): T {
        requests += url to from
        if (failToConnect) throw IOException("connection refused")
        val code: Int
        var body: ByteArray
        val whole = files[url]
        if (status != null || whole == null) {
            code = status ?: 404; body = ByteArray(0)
        } else {
            val data = if (corrupt) whole.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() } else whole
            val partial = from > 0 && !ignoreRange
            code = if (partial) 206 else 200
            body = if (partial) data.copyOfRange(from.toInt(), data.size) else data
            truncateTo?.let { body = body.copyOf(it) }
            body += ByteArray(extraBytes) { 7 }
        }
        val limit = dropAfter.also { dropAfter = null }
        val response = object : HttpSource.Response {
            private var pos = 0
            override val status = code
            override suspend fun read(buffer: ByteArray): Int {
                if (limit != null && pos >= limit) throw IOException("connection reset")
                val end = minOf(body.size, limit ?: body.size)
                if (pos >= end) return -1
                val n = minOf(buffer.size, end - pos)
                body.copyInto(buffer, 0, pos, pos + n); pos += n
                return n
            }
        }
        open++
        try { return block(response) } finally { open-- }
    }
}
