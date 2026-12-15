package rag.sample.ui

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith
import rag.catalog.ModelOption
import rag.sample.main.MainModel
import rag.sample.main.MainState
import rag.sample.main.ModelSection
import rag.sample.main.OfferEntry
import rag.sample.main.ResultItem
import rag.sample.main.ResultSection
import rag.sample.main.SearchForm
import rag.search.ChapterRef
import rag.search.Hit
import rag.search.MatchType
import rag.search.UnitRef
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** [MainViews] on a device (Phase 15 step 2d): a state in, the expected views out; taps and typing become events. */
@RunWith(AndroidJUnit4::class)
class MainViewsTest {

    private class Recorder : MainUi.Events {
        val events = mutableListOf<String>()
        override fun queryChanged(text: String) { events += "query $text" }
        override fun subjectChanged(text: String) { events += "subject $text" }
        override fun kindChanged(index: Int) { events += "kind $index" }
        override fun languageChanged(index: Int) { events += "language $index" }
        override fun addFile() { events += "addFile" }
        override fun indexFolder() { events += "indexFolder" }
        override fun search() { events += "search" }
        override fun choose(option: ModelOption) { events += "choose $option" }
        override fun chooseAgain() { events += "chooseAgain" }
        override fun open(hit: Hit) { events += "open ${hit.chapter.title}" }
    }

    private fun hit(chapter: String) = Hit(
        1.0, MatchType.LEXICAL, UnitRef("p", "x", 1, 1, "1", "1"), UnitRef("g", "x", 1, 1, "1", "1"),
        ChapterRef(1, chapter, 1, 1, "c", "1", "1"), 1, "Book", "location", "book",
    )

    private val hitA = hit("One")
    private val hitB = hit("Two")
    private val state = MainState(
        status = "Tier test, keyword search only",
        models = ModelSection.Offer(listOf(
            OfferEntry("Recommended: Keyword search only, no model", null, ModelOption.KeywordsOnly),
            OfferEntry("Something else", "See https://example.org", ModelOption.KeywordsOnly),
        )),
        form = SearchForm("coroutines", "android", 4, 2),
        summary = "2 results in 5 ms. Tap one to open it.",
        results = listOf(ResultSection("Books", listOf(ResultItem("Book › One, p. 1", hitA))), ResultSection("Code", listOf(ResultItem("Book › Two, p. 1", hitB)))),
    )

    /** Builds [MainViews] in a bare activity, then runs [block] on the main thread. */
    private fun withViews(block: (ComponentActivity, MainViews, Recorder) -> Unit) {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val recorder = Recorder()
                val views = MainViews(activity, MainModel.KINDS.map { it.first }, MainModel.LANGUAGES.map { it.first }, recorder)
                block(activity, views, recorder)
            }
        }
    }

    /** [view] and its descendants, in order; a spinner's insides (its label, shown after layout) are left out. */
    private fun all(view: View): List<View> =
        listOf(view) + if (view is ViewGroup && view !is Spinner) (0 until view.childCount).flatMap { all(view.getChildAt(it)) } else emptyList()
    private fun root(activity: ComponentActivity): View = activity.findViewById(android.R.id.content)
    private fun texts(activity: ComponentActivity) = all(root(activity)).filterIsInstance<TextView>()
        .filter { it !is EditText }.map { it.text.toString() }.filter { it.isNotEmpty() }
    private fun button(activity: ComponentActivity, text: String) = all(root(activity)).filterIsInstance<Button>().single { it.text.toString() == text }
    private fun textView(activity: ComponentActivity, text: String) = all(root(activity)).filterIsInstance<TextView>().single { it.text.toString() == text }

    @Test
    fun aStateShowsAsBefore() = withViews { activity, views, _ ->
        views.render(state)
        assertEquals(
            listOf(
                "Tier test, keyword search only",
                "Choose a search model (you can change it later)", "Recommended: Keyword search only, no model",
                "Something else", "See https://example.org",
                "Add a book, document or source file", "Index the books folder",
                "Search", "2 results in 5 ms. Tap one to open it.",
                "Books", "Book › One, p. 1", "Code", "Book › Two, p. 1",
            ),
            texts(activity),
        )
        val fields = all(root(activity)).filterIsInstance<EditText>()
        assertEquals(listOf("coroutines", "android"), fields.map { it.text.toString() })
        assertEquals(listOf(4, 2), all(root(activity)).filterIsInstance<Spinner>().map { it.selectedItemPosition })
        val sp18 = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 18f, activity.resources.displayMetrics)
        assertEquals(sp18, textView(activity, "Books").textSize, 0.01f)
    }

    @Test
    fun chooseAgainReplacesTheOffer() = withViews { activity, views, recorder ->
        views.render(state)
        views.render(state.copy(models = ModelSection.ChooseAgain))
        assertTrue("Choose a search model (you can change it later)" !in texts(activity))
        button(activity, "Choose another search model").performClick()
        views.render(state.copy(models = ModelSection.Empty))
        assertTrue(all(root(activity)).filterIsInstance<Button>().none { it.text.toString() == "Choose another search model" })
        assertEquals("chooseAgain", recorder.events.last())
    }

    @Test
    fun tapsAndTypingBecomeEvents() = withViews { activity, views, recorder ->
        views.render(state)
        recorder.events.clear()
        button(activity, "Recommended: Keyword search only, no model").performClick()
        button(activity, "Add a book, document or source file").performClick()
        button(activity, "Index the books folder").performClick()
        button(activity, "Search").performClick()
        textView(activity, "Book › Two, p. 1").performClick()
        val (query, subject) = all(root(activity)).filterIsInstance<EditText>()
        query.setText("snapshots")
        subject.setText("")
        assertEquals(
            listOf("choose KeywordsOnly", "addFile", "indexFolder", "search", "open Two", "query snapshots", "subject "),
            recorder.events,
        )
    }

    @Test
    fun renderingTheSameStateTouchesNothing() = withViews { activity, views, recorder ->
        views.render(state)
        val result = textView(activity, "Book › One, p. 1")
        val query = all(root(activity)).filterIsInstance<EditText>().first()
        query.setSelection(3)
        recorder.events.clear()
        views.render(state.copy(status = "Tier test, keyword search only\nIndexing: 50%"))
        assertSame(result, textView(activity, "Book › One, p. 1"), "the results aren't rebuilt")
        assertEquals(3, query.selectionStart, "the cursor stays")
        assertEquals(emptyList(), recorder.events, "no echo of the form")
        assertTrue("Tier test, keyword search only\nIndexing: 50%" in texts(activity))
    }
}
