package rag.sample.ui

import android.graphics.Bitmap
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity

/** [BookViewerUi] with Android views, built in code, as `BookViewerActivity` built them before Phase 15. */
class BookViewerViews(private val activity: ComponentActivity) : BookViewerUi {

    private lateinit var image: ImageView
    private lateinit var scroll: ScrollView
    private lateinit var pageLabel: TextView
    private lateinit var web: WebView

    override fun showMessage(message: String) {
        activity.setContentView(TextView(activity).apply { setPadding(48, 48, 48, 48); text = message }.also(::padForSystemBars))
    }

    override fun showPdf(title: String, onPrevious: () -> Unit, onNext: () -> Unit) {
        val header = TextView(activity).apply { setPadding(32, 16, 32, 16); text = title }
        image = ImageView(activity).apply { adjustViewBounds = true }
        scroll = ScrollView(activity).apply { addView(image) }
        pageLabel = TextView(activity).apply { gravity = Gravity.CENTER }
        val previous = Button(activity).apply { text = "◀"; setOnClickListener { onPrevious() } }
        val next = Button(activity).apply { text = "▶"; setOnClickListener { onNext() } }
        val bar = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(previous)
            addView(pageLabel, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(next)
        }
        activity.setContentView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(header)
            addView(bar)
            addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        }.also(::padForSystemBars))
    }

    override fun showPdfPage(label: String, page: Bitmap, highlightTop: Float?) {
        pageLabel.text = label
        image.setImageBitmap(page)
        // Scroll so the highlight sits a little below the top.
        if (highlightTop != null) scroll.post { scroll.scrollTo(0, ((highlightTop * image.height) - 120).toInt().coerceAtLeast(0)) }
    }

    override fun showEpub(title: String, host: String, resource: (path: String) -> BookViewerUi.Resource?, passages: List<String>) {
        web = WebView(activity)
        activity.setContentView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(activity).apply { setPadding(32, 16, 32, 16); text = title })
            addView(web, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        }.also(::padForSystemBars))
        web.webViewClient = object : WebViewClient() {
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

    override fun loadEpub(url: String) = web.loadUrl(url)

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
