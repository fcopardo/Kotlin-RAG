package rag.sample.ui

import android.graphics.Bitmap
import java.io.InputStream

/**
 * The book viewer (Phase 15 step 1): a PDF page with the hit highlighted, or an EPUB chapter scrolled to the passage.
 * An implementation builds the screen for one of the three cases and performs every change to it.
 */
interface BookViewerUi {

    /** A file the book viewer can serve to the EPUB page: its MIME type and its bytes. */
    class Resource(val mimeType: String, val data: InputStream)

    /** The whole screen is [message], padded (the file can't be shown). */
    fun showMessage(message: String)

    /** The PDF screen: [title], a bar with ◀, the page label and ▶ (taps run [onPrevious] and [onNext]), and the page. */
    fun showPdf(title: String, onPrevious: () -> Unit, onNext: () -> Unit)

    /**
     * Shows a rendered PDF page and its [label] ("PDF page 3 of 120"). When [highlightTop] is not null (the first
     * highlight's top, as a fraction of the page's height), scrolls so it sits 120 px below the top.
     */
    fun showPdfPage(label: String, page: Bitmap, highlightTop: Float?)

    /**
     * The EPUB screen: [title] above a web page. Requests to `https://[host]/…` are answered by [resource] with the
     * path (without its leading slash); null answers 404. Once a page has loaded, the first of [passages] found on it is
     * highlighted and scrolled into view (the next one is tried when one isn't found).
     */
    fun showEpub(title: String, host: String, resource: (path: String) -> Resource?, passages: List<String>)

    /** Loads [url] in the EPUB screen's web page. */
    fun loadEpub(url: String)
}
