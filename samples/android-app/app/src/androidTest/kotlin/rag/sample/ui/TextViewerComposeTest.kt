package rag.sample.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** [TextViewerCompose] on a device (Phase 15 step 3): the title, a message, then a long text scrolled to its highlight. */
@RunWith(AndroidJUnit4::class)
class TextViewerComposeTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun titleMessageAndHighlightedText() {
        lateinit var ui: TextViewerCompose
        rule.runOnUiThread { ui = TextViewerCompose(rule.activity, "RagEngine.kt › RagEngine.kt", code = true) }
        rule.waitForIdle() // the composition attaches after setContent returns
        rule.onNodeWithText("RagEngine.kt › RagEngine.kt").assertIsDisplayed()
        rule.runOnUiThread { ui.showMessage("This passage isn't in the index any more.") }
        rule.onNodeWithText("This passage isn't in the index any more.").assertIsDisplayed()
        // 300 lines, the highlight near the end: it must be scrolled into view.
        val lines = (1..300).joinToString("\n") { "line $it" }
        val start = lines.indexOf("line 290")
        rule.runOnUiThread { ui.showText(lines, start, start + "line 290".length) }
        rule.waitForIdle()
        rule.onNodeWithText(lines).assertExists()
        rule.onNodeWithText("This passage isn't in the index any more.").assertDoesNotExist()
    }
}
