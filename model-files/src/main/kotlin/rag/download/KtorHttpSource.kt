package rag.download

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import java.io.IOException

/**
 * [HttpSource] over Ktor's client with the OkHttp engine. Internal: callers get it from [HttpSources.default], so the
 * HTTP library can change without touching them.
 */
internal class KtorHttpSource(
    private val connectTimeoutMillis: Long,
    private val readTimeoutMillis: Long,
    private val userAgent: String,
) : HttpSource {
    private val client by lazy {
        HttpClient(OkHttp) {
            expectSuccess = false
            followRedirects = true
            install(HttpTimeout) {
                connectTimeoutMillis = this@KtorHttpSource.connectTimeoutMillis
                socketTimeoutMillis = readTimeoutMillis
            }
            defaultRequest { header(HttpHeaders.UserAgent, userAgent) }
        }
    }

    override suspend fun <T> get(url: String, from: Long, block: suspend (HttpSource.Response) -> T): T {
        var fromBlock: Throwable? = null
        try {
            return client.prepareGet(url) { if (from > 0) header(HttpHeaders.Range, "bytes=$from-") }.execute { response ->
                val channel = response.bodyAsChannel()
                val wrapped = object : HttpSource.Response {
                    override val status = response.status.value
                    override suspend fun read(buffer: ByteArray): Int {
                        while (true) {
                            val n = try {
                                channel.readAvailable(buffer, 0, buffer.size)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: IOException) {
                                throw e
                            } catch (e: Exception) {
                                throw IOException(e.message, e)
                            }
                            if (n != 0) return n
                        }
                    }
                }
                try {
                    block(wrapped)
                } catch (e: Throwable) {
                    fromBlock = e
                    throw e
                }
            }
        } catch (e: Throwable) {
            if (e === fromBlock || e is CancellationException || e is IOException) throw e
            throw IOException(e.message, e)
        }
    }
}
