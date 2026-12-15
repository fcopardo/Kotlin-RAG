package rag.sample.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp

/**
 * [TextViewerUi] with Compose (Phase 15 step 3): the same screen as [TextViewerViews]. Sizes in px are converted with
 * the screen's density (`with(LocalDensity.current) { 32.toDp() }`).
 *
 * Construction: a private `body = mutableStateOf<Body>(Body.Empty)`, where `Body` is a private sealed interface with
 * `Empty`, `Message(text)` and `Highlighted(text, start, end)`. In `init`, `activity.setContent { MaterialTheme {
 * Screen(body.value) } }`. [showMessage] sets `Body.Message(message)`; [showText] sets
 * `Body.Highlighted(text, highlightStart, highlightEnd)`.
 *
 * `Screen` (rules 1–4): a `Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars))` holding
 * 1. `Text(title, Modifier.padding(start = 32px, top = 16px, end = 32px, bottom = 16px))`;
 * 2. a `Column(Modifier.weight(1f).verticalScroll(scroll).padding(start = 32px, top = 16px, end = 32px, bottom = 48px))`
 *    (`scroll = rememberScrollState()`) holding the body inside a `SelectionContainer`;
 * 3. the body: `Empty` shows nothing; `Message` a plain `Text(text)`; `Highlighted` a `Text` of
 *    `buildAnnotatedString { append(text); addStyle(SpanStyle(background = Color(255, 213, 0, 90)), start, end) }`; when
 *    [code] is true every body `Text` gets `fontFamily = FontFamily.Monospace, fontSize = 13.sp`;
 * 4. scrolling to the highlight: the `Highlighted` `Text` keeps its layout from `onTextLayout = { layout = it }` (a
 *    `remember`ed `mutableStateOf<TextLayoutResult?>(null)`), and
 *    `LaunchedEffect(layout) { layout?.let { l -> scroll.scrollTo((l.getLineTop(l.getLineForOffset(start)) - 120)
 *    .toInt().coerceAtLeast(0)) } }` puts the highlight's first line 120 px below the top (the body's top padding is
 *    inside the scrolled column, so it is already counted).
 */
class TextViewerCompose(
    private val activity: ComponentActivity,
    private val title: String,
    private val code: Boolean,
) : TextViewerUi {

    private sealed interface Body {
        data object Empty : Body
        data class Message(val text: String) : Body
        data class Highlighted(val text: String, val start: Int, val end: Int) : Body
    }

    private val body = mutableStateOf<Body>(Body.Empty)

    init {
        activity.setContent { MaterialTheme { Screen(body.value) } }
    }

    override fun showMessage(message: String) { body.value = Body.Message(message) }

    override fun showText(text: String, highlightStart: Int, highlightEnd: Int) {
        body.value = Body.Highlighted(text, highlightStart, highlightEnd)
    }

    @Composable
    private fun px(value: Int): Dp = with(LocalDensity.current) { value.toDp() }

    @Composable
    private fun Screen(body: Body) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars)) {
            Text(title, Modifier.padding(start = px(32), top = px(16), end = px(32), bottom = px(16)))
            val scroll = rememberScrollState()
            Column(Modifier.weight(1f).verticalScroll(scroll)
                    .padding(start = px(32), top = px(16), end = px(32), bottom = px(48))) {
                SelectionContainer {
                    when (body) {
                        Body.Empty -> Unit
                        is Body.Message -> BodyText(AnnotatedString(body.text))
                        is Body.Highlighted -> HighlightedText(body, scroll)
                    }
                }
            }
        }
    }

    /** A body `Text`: monospace 13 sp when showing code. */
    @Composable
    private fun BodyText(text: AnnotatedString, onTextLayout: (TextLayoutResult) -> Unit = {}) {
        if (code) {
            Text(text, fontFamily = FontFamily.Monospace, fontSize = 13.sp, onTextLayout = onTextLayout)
        } else {
            Text(text, onTextLayout = onTextLayout)
        }
    }

    /** The highlighted body; once laid out, its highlight's first line sits 120 px below the top. */
    @Composable
    private fun HighlightedText(highlighted: Body.Highlighted, scroll: ScrollState) {
        var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
        val annotated = buildAnnotatedString {
            append(highlighted.text)
            addStyle(SpanStyle(background = Color(255, 213, 0, 90)), highlighted.start, highlighted.end)
        }
        BodyText(annotated, onTextLayout = { layout = it })
        // The body's top padding is inside the scrolled column, so it is already counted.
        LaunchedEffect(layout) {
            layout?.let { l ->
                scroll.scrollTo((l.getLineTop(l.getLineForOffset(highlighted.start)) - 120).toInt().coerceAtLeast(0))
            }
        }
    }
}
