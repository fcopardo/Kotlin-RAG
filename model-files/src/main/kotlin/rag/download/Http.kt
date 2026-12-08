package rag.download

import java.io.IOException

/**
 * Fetches a URL from a byte offset (SPEC §20.1). Behind an interface so downloads are tested without a network, and so
 * no caller sees the HTTP library ([HttpSources.default] picks it).
 */
interface HttpSource {
    /**
     * Opens [url] from byte [from] (a `Range: bytes=<from>-` request when [from] > 0, none otherwise), runs [block]
     * with the response, and releases the connection when [block] returns or throws. The response's
     * [Response.status] is 206 when the server honoured the range, 200 when it sends the whole file, anything else on
     * error (the body then holds the server's message). Throws [IOException] when the server can't be reached or
     * doesn't answer in time.
     */
    suspend fun <T> get(url: String, from: Long, block: suspend (Response) -> T): T

    /** A response, valid only inside [get]'s block. */
    interface Response {
        val status: Int

        /** Reads up to `buffer.size` bytes of the body into [buffer]: the count read, or -1 at its end. Throws [IOException] when the connection fails. */
        suspend fun read(buffer: ByteArray): Int
    }
}

/** The [HttpSource] the library uses unless given another. */
object HttpSources {
    /**
     * Follows redirects (Hugging Face sends files from a CDN, keeping the range), times out connecting after
     * [connectTimeoutMillis] and when no byte arrives for [readTimeoutMillis], and names itself [userAgent].
     */
    fun default(
        connectTimeoutMillis: Long = 15_000,
        readTimeoutMillis: Long = 60_000,
        userAgent: String = "kotlin-rag",
    ): HttpSource = KtorHttpSource(connectTimeoutMillis, readTimeoutMillis, userAgent)
}
