package rag.sample

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import rag.sample.ui.TextViewerCompose
import rag.sample.ui.TextViewerUi
import rag.sample.ui.TextViewerViews
import rag.sample.ui.UiChoice
import rag.search.Hit

/**
 * Shows a hit in its section's stored text (RagEngine.sectionText), the paragraph highlighted and scrolled
 * into view: for documents and source files, which the book viewer doesn't render, and for any book whose
 * file isn't on this device. Code shows in a monospace font.
 */
class TextViewerActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val code = intent.getStringExtra(EXTRA_KIND) == "code"
        val ui: TextViewerUi = if (UiChoice.compose(this)) TextViewerCompose(this, title, code) else TextViewerViews(this, title, code)

        lifecycleScope.launch {
            val section = RagLibrary.withEngine(this@TextViewerActivity) {
                it.sectionText(
                    intent.getLongExtra(EXTRA_BOOK, -1),
                    intent.getStringExtra(EXTRA_SECTION).orEmpty(),
                    intent.getStringExtra(EXTRA_PARAGRAPH).orEmpty(),
                )
            }
            if (section == null) {
                ui.showMessage("This passage isn't in the index any more.")
                return@launch
            }
            val before = if (section.cutBefore) "…\n" else ""
            val text = before + section.text + if (section.cutAfter) "\n…" else ""
            ui.showText(text, before.length + section.highlightStart, before.length + section.highlightEnd)
            Log.i(TAG, "showing '${section.title}': ${section.text.length} chars, paragraph at " +
                "${section.highlightStart}–${section.highlightEnd}, cut before ${section.cutBefore}, after ${section.cutAfter}")
        }
    }

    companion object {
        private const val TAG = "RagSample"
        private const val EXTRA_BOOK = "book"
        private const val EXTRA_SECTION = "section"
        private const val EXTRA_PARAGRAPH = "paragraph"
        private const val EXTRA_KIND = "kind"
        private const val EXTRA_TITLE = "title"

        fun open(context: Context, hit: Hit, citation: String) {
            context.startActivity(Intent(context, TextViewerActivity::class.java)
                .putExtra(EXTRA_BOOK, hit.bookId)
                .putExtra(EXTRA_SECTION, hit.chapter.unitKey)
                .putExtra(EXTRA_PARAGRAPH, hit.paragraph.unitKey)
                .putExtra(EXTRA_KIND, hit.kind)
                .putExtra(EXTRA_TITLE, citation))
        }
    }
}
