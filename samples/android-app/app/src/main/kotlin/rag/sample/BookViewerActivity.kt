package rag.sample

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rag.BookFormat
import rag.BookFormats
import rag.RagException
import rag.android.HitLocator
import rag.platform.jvm.sniff
import rag.sample.ui.BookViewerCompose
import rag.sample.ui.BookViewerUi
import rag.sample.ui.BookViewerViews
import rag.sample.ui.UiChoice
import rag.search.Hit
import java.io.File
import java.util.zip.ZipFile

/**
 * Opens a search hit in its book: a PDF at its page with the paragraph highlighted, or an EPUB at
 * its chapter document, scrolled to the passage and highlighted.
 */
class BookViewerActivity : ComponentActivity() {

    private lateinit var file: File
    private lateinit var paragraph: String
    private lateinit var sentence: String
    private lateinit var ui: BookViewerUi

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        file = File(intent.getStringExtra(EXTRA_FILE)!!)
        paragraph = intent.getStringExtra(EXTRA_PARAGRAPH).orEmpty()
        sentence = intent.getStringExtra(EXTRA_SENTENCE).orEmpty()
        title = intent.getStringExtra(EXTRA_TITLE)
        ui = if (UiChoice.compose(this)) BookViewerCompose(this) else BookViewerViews(this)
        // By content, not by name: documents picked through a content provider may have no extension.
        val format = try {
            BookFormats.sniff(file)
        } catch (e: RagException) {
            ui.showMessage("Can't open ${file.name}: ${e.message}")
            return
        }
        when (format) {
            BookFormat.PDF -> showPdf(intent.getIntExtra(EXTRA_PAGE, 1))
            BookFormat.EPUB -> showEpub()
            // Documents and code open in TextViewerActivity; this is only reached if the file changed format.
            else -> ui.showMessage("The sample viewer opens PDF and EPUB books only; ${file.name} is ${format.name.lowercase()}.\n\n$paragraph")
        }
    }

    // --- PDF: the page rendered by Android, the paragraph's lines highlighted ---

    private fun showPdf(hitPage: Int) {
        val renderer = PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY))
        var page = hitPage.coerceIn(1, renderer.pageCount)

        fun show() {
            val label = "PDF page $page of ${renderer.pageCount}"
            lifecycleScope.launch {
                // Highlights only on the hit's page; finding them reads the PDF, so off the main thread.
                val highlights = if (page == hitPage) withContext(Dispatchers.IO) { HitLocator(this@BookViewerActivity).pdfHighlights(file, page, paragraph) } else emptyList()
                ui.showPdfPage(label, render(renderer, page, highlights), highlights.firstOrNull()?.top)
            }
        }

        ui.showPdf(
            intent.getStringExtra(EXTRA_TITLE).orEmpty(),
            onPrevious = { if (page > 1) { page--; show() } },
            onNext = { if (page < renderer.pageCount) { page++; show() } },
        )
        show()
    }

    /** Renders [page] at twice the screen width (sharp when zoomed by the system), with highlights. */
    private fun render(renderer: PdfRenderer, page: Int, highlights: List<RectF>): Bitmap = renderer.openPage(page - 1).use { p ->
        val width = resources.displayMetrics.widthPixels * 2
        val height = (width.toFloat() * p.height / p.width).toInt()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        p.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        val paint = Paint().apply { color = Color.argb(90, 255, 213, 0) }
        val canvas = Canvas(bitmap)
        highlights.forEach { r -> canvas.drawRect(r.left * width, r.top * height, r.right * width, r.bottom * height, paint) }
        bitmap
    }

    // --- EPUB: the chapter's own XHTML, served from the zip, scrolled to the passage ---

    private fun showEpub() {
        val zip = ZipFile(file)
        // The sentence's first words, else the paragraph's: what the rendered page most likely contains verbatim.
        val passages = listOf(sentence, paragraph).map(::firstWords).filter { it.isNotBlank() }.distinct()
        ui.showEpub(intent.getStringExtra(EXTRA_TITLE).orEmpty(), HOST, { path ->
            zip.getEntry(path)?.let { BookViewerUi.Resource(mimeType(it.name), zip.getInputStream(it)) }
        }, passages)
        lifecycleScope.launch {
            val document = withContext(Dispatchers.IO) { HitLocator(this@BookViewerActivity).epubDocument(file, paragraph, intent.getStringExtra(EXTRA_CHAPTER)) }
            ui.loadEpub("https://$HOST/${document ?: zip.entries().asSequence().first { it.name.endsWith("html") }.name}")
        }
    }

    /** Up to six words without punctuation: what the rendered page most likely contains verbatim. */
    private fun firstWords(text: String): String =
        text.split(Regex("[\\s,;:.!?\"“”‘’()\\[\\]]+")).filter { it.isNotBlank() }.take(6).joinToString(" ")

    private fun mimeType(name: String): String = when (val ext = name.substringAfterLast('.').lowercase()) {
        "xhtml", "xht" -> "application/xhtml+xml"
        "css" -> "text/css"
        "svg" -> "image/svg+xml"
        else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    companion object {
        private const val HOST = "book.local"
        private const val EXTRA_FILE = "file"
        private const val EXTRA_PAGE = "page"
        private const val EXTRA_PARAGRAPH = "paragraph"
        private const val EXTRA_SENTENCE = "sentence"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_CHAPTER = "chapter"

        fun open(context: Context, file: File, hit: Hit, citation: String) {
            context.startActivity(Intent(context, BookViewerActivity::class.java)
                .putExtra(EXTRA_FILE, file.path)
                .putExtra(EXTRA_PAGE, hit.paragraph.pageStart)
                .putExtra(EXTRA_PARAGRAPH, hit.paragraph.text)
                .putExtra(EXTRA_SENTENCE, hit.phrase.text)
                .putExtra(EXTRA_TITLE, citation)
                .putExtra(EXTRA_CHAPTER, hit.chapter.title))
        }
    }
}
