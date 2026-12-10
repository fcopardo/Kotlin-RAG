package rag.sample.ui

import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient

/** The EPUB web page both book viewer implementations show (Phase 15): files served from the book, the passage found. */
object EpubWeb {

    /**
     * A WebView whose requests to `https://[host]/…` are answered by [resource] (404 when it has nothing); once a page
     * has loaded, the first of [passages] found on it is highlighted and scrolled into view.
     */
    fun create(context: Context, host: String, resource: (path: String) -> BookViewerUi.Resource?, passages: List<String>): WebView =
        WebView(context).apply {
            webViewClient = object : WebViewClient() {
                // The book's documents, styles and images, straight from the EPUB.
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    if (request.url.host != host) return null
                    val found = resource(request.url.path.orEmpty().removePrefix("/"))
                        ?: return WebResourceResponse("text/plain", "utf-8", 404, "Not found", null, null)
                    return WebResourceResponse(found.mimeType, null, found.data)
                }

                override fun onPageFinished(view: WebView, url: String) = findPassage(view, passages)
            }
        }

    /** Highlights the first passage found with the WebView's find, scrolling it into view. */
    private fun findPassage(web: WebView, candidates: List<String>) {
        var tried = 0
        web.setFindListener { _, matches, done ->
            if (!done) return@setFindListener
            if (matches > 0) {
                val before = web.scrollY
                web.findNext(true) // scrolls just enough to show the first match, i.e. to the bottom edge
                // When it had to scroll down, bring the match up to the middle.
                web.postDelayed({ if (web.scrollY > before) web.scrollBy(0, web.height / 2) }, 300)
            } else if (++tried < candidates.size) web.findAllAsync(candidates[tried])
        }
        candidates.firstOrNull()?.let(web::findAllAsync)
    }
}
