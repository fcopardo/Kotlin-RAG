package rag.sample.ui

import android.graphics.Bitmap
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.viewinterop.AndroidView

/** [BookViewerUi] with Compose (Phase 15 step 3): the same screens as [BookViewerViews]; the EPUB page is the same WebView. */
class BookViewerCompose(private val activity: ComponentActivity) : BookViewerUi {

    private sealed interface Screen {
        data class Message(val text: String) : Screen
        class Pdf(val title: String, val onPrevious: () -> Unit, val onNext: () -> Unit) : Screen
        class Epub(val title: String, val web: WebView) : Screen
    }

    private class Page(val label: String, val bitmap: Bitmap, val highlightTop: Float?)

    private val screen = mutableStateOf<Screen?>(null)
    private val page = mutableStateOf<Page?>(null)

    init {
        activity.setContent { MaterialTheme { Content(screen.value, page.value) } }
    }

    override fun showMessage(message: String) { screen.value = Screen.Message(message) }
    override fun showPdf(title: String, onPrevious: () -> Unit, onNext: () -> Unit) { screen.value = Screen.Pdf(title, onPrevious, onNext) }
    override fun showPdfPage(label: String, page: Bitmap, highlightTop: Float?) { this.page.value = Page(label, page, highlightTop) }

    override fun showEpub(title: String, host: String, resource: (path: String) -> BookViewerUi.Resource?, passages: List<String>) {
        screen.value = Screen.Epub(title, EpubWeb.create(activity, host, resource, passages))
    }

    override fun loadEpub(url: String) {
        (screen.value as? Screen.Epub)?.web?.loadUrl(url)
    }

    @Composable
    private fun px(value: Int): Dp = with(LocalDensity.current) { value.toDp() }

    @Composable
    private fun Content(screen: Screen?, page: Page?) {
        val insets = Modifier.windowInsetsPadding(WindowInsets.systemBars)
        when (screen) {
            null -> Unit
            is Screen.Message -> MessageContent(screen.text, insets)
            is Screen.Pdf -> PdfContent(screen, page, insets)
            is Screen.Epub -> EpubContent(screen, insets)
        }
    }

    /** The whole screen is a message (the file can't be shown). */
    @Composable
    private fun MessageContent(text: String, modifier: Modifier = Modifier) {
        Text(text, modifier.padding(px(48)))
    }

    /** The PDF screen: the title, the page bar, then the page. */
    @Composable
    private fun PdfContent(screen: Screen.Pdf, page: Page?, modifier: Modifier = Modifier) {
        Column(modifier.fillMaxSize()) {
            Title(screen.title)
            PageBar(page?.label.orEmpty(), screen.onPrevious, screen.onNext)
            PageImage(page, Modifier.weight(1f))
        }
    }

    /** ◀, the page label, ▶. */
    @Composable
    private fun PageBar(label: String, onPrevious: () -> Unit, onNext: () -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Button(onClick = onPrevious) { Text("◀") }
            Text(label, Modifier.weight(1f), textAlign = TextAlign.Center)
            Button(onClick = onNext) { Text("▶") }
        }
    }

    /** The rendered page, scrolled so its highlight (if any) sits a little below the top. */
    @Composable
    private fun PageImage(page: Page?, modifier: Modifier = Modifier) {
        val scroll = rememberScrollState()
        var height by remember { mutableIntStateOf(0) }
        Box(modifier.fillMaxWidth().verticalScroll(scroll)) {
            page?.let {
                Image(it.bitmap.asImageBitmap(), contentDescription = it.label, contentScale = ContentScale.FillWidth,
                    modifier = Modifier.fillMaxWidth().onSizeChanged { size -> height = size.height })
            }
        }
        // Once the page has its height.
        LaunchedEffect(page, height) {
            val top = page?.highlightTop ?: return@LaunchedEffect
            if (height > 0) scroll.scrollTo((top * height - 120).toInt().coerceAtLeast(0))
        }
    }

    /** The EPUB screen: the title above the chapter's web page. */
    @Composable
    private fun EpubContent(screen: Screen.Epub, modifier: Modifier = Modifier) {
        Column(modifier.fillMaxSize()) {
            Title(screen.title)
            AndroidView(factory = { screen.web }, modifier = Modifier.weight(1f).fillMaxWidth())
        }
    }

    /** A screen's title line: the citation. */
    @Composable
    private fun Title(text: String) {
        Text(text, Modifier.padding(start = px(32), top = px(16), end = px(32), bottom = px(16)))
    }
}
