package rag.sample.ui

import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity

/**
 * [TextViewerUi] with Android views, built in code, exactly as `TextViewerActivity` built them before Phase 15.
 *
 * Construction (in `init`):
 * 1. `header`: a TextView with `setPadding(32, 16, 32, 16)` and `text = title`.
 * 2. `body`: a TextView with `setPadding(32, 16, 32, 48)` and `setTextIsSelectable(true)`; when [code] is true, also
 *    `typeface = Typeface.MONOSPACE` and `textSize = 13f`.
 * 3. `scroll`: a ScrollView holding body.
 * 4. `activity.setContentView(...)` with a vertical LinearLayout holding header, then scroll with
 *    `LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)`, passed through `.also(::padForSystemBars)`.
 *
 * Methods:
 * - [showMessage]: `body.text = message`.
 * - [showText]: a `SpannableStringBuilder(text)` with
 *   `BackgroundColorSpan(Color.argb(90, 255, 213, 0))` over `highlightStart until highlightEnd`
 *   (`Spanned.SPAN_EXCLUSIVE_EXCLUSIVE`) becomes `body.text`; then `body.post { ... }`: if `body.layout` is null do
 *   nothing, else take `line = layout.getLineForOffset(highlightStart)` and
 *   `scroll.scrollTo(0, (layout.getLineTop(line) + body.paddingTop - 120).coerceAtLeast(0))`.
 */
class TextViewerViews(
    private val activity: ComponentActivity,
    private val title: String,
    private val code: Boolean,
) : TextViewerUi {

    private val header: TextView
    private val body: TextView
    private val scroll: ScrollView

    init {
        header = TextView(activity).apply {
            setPadding(32, 16, 32, 16)
            text = title
        }
        body = TextView(activity).apply {
            setPadding(32, 16, 32, 48)
            setTextIsSelectable(true)
            if (code) {
                typeface = Typeface.MONOSPACE
                textSize = 13f
            }
        }
        scroll = ScrollView(activity).apply { addView(body) }
        activity.setContentView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(header)
            addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }.also(::padForSystemBars))
    }

    override fun showMessage(message: String) {
        body.text = message
    }

    override fun showText(text: String, highlightStart: Int, highlightEnd: Int) {
        val spanned = SpannableStringBuilder(text)
        spanned.setSpan(BackgroundColorSpan(Color.argb(90, 255, 213, 0)), highlightStart, highlightEnd,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        body.text = spanned
        body.post {
            val layout = body.layout ?: return@post
            val line = layout.getLineForOffset(highlightStart)
            scroll.scrollTo(0, (layout.getLineTop(line) + body.paddingTop - 120).coerceAtLeast(0))
        }
    }
}
