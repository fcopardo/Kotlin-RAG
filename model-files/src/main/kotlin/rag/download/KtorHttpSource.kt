package rag.download

/**
 * [HttpSource] over Ktor's client with the OkHttp engine. Internal: callers get it from [HttpSources.default], so the
 * HTTP library can change without touching them.
 *
 * Rules:
 * 1. One `HttpClient(OkHttp)` per instance, created lazily on the first [get], configured with:
 *    - the `HttpTimeout` plugin: `connectTimeoutMillis` = [connectTimeoutMillis], `socketTimeoutMillis` =
 *      [readTimeoutMillis], no request timeout (a file may take minutes);
 *    - redirects followed (Ktor's default `followRedirects = true`), for GET, also to another host;
 *    - `expectSuccess = false`, so a 404 or 500 is a status, not an exception;
 *    - a `User-Agent` header of [userAgent] on every request.
 * 2. [get]: `client.prepareGet(url) { Range header "bytes=<from>-" only when from > 0 }.execute { response -> ... }`;
 *    inside, call [block] once with a [HttpSource.Response] whose `status` is `response.status.value` and whose
 *    `read(buffer)` reads from `response.bodyAsChannel()` with `readAvailable(buffer, 0, buffer.size)` (-1 at the end;
 *    a 0 from `readAvailable` is not the end: read again). Return what [block] returns.
 * 3. Errors: an exception from connecting, a timeout, or a failed read reaches the caller as an
 *    [java.io.IOException] (Ktor's timeout exceptions already are; wrap any other non-cancellation exception from
 *    the engine in `IOException(<its message>, it)`). [kotlinx.coroutines.CancellationException] and exceptions
 *    thrown by [block] itself pass through unchanged. Suggested shape: call [block] inside its own `try`, keep what it
 *    threw in a local variable and rethrow it as is; wrap only what the engine threw outside that `try`.
 */
internal class KtorHttpSource(
    private val connectTimeoutMillis: Long,
    private val readTimeoutMillis: Long,
    private val userAgent: String,
) : HttpSource {
    override suspend fun <T> get(url: String, from: Long, block: suspend (HttpSource.Response) -> T): T = TODO("part 3c-a")
}
