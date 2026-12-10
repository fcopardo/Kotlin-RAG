package rag.sample.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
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

/**
 * [MainCompose] on a device (Phase 15 step 3): the same scenarios as [MainViewsTest], read through Compose's
 * semantics instead of views.
 */
@RunWith(AndroidJUnit4::class)
class MainComposeTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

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

    private val state = MainState(
        status = "Tier test, keyword search only",
        models = ModelSection.Offer(listOf(
            OfferEntry("Recommended: Keyword search only, no model", null, ModelOption.KeywordsOnly),
            OfferEntry("Something else", "See https://example.org", ModelOption.KeywordsOnly),
        )),
        form = SearchForm("coroutines", "android", 4, 2),
        summary = "2 results in 5 ms. Tap one to open it.",
        results = listOf(ResultSection("Books", listOf(ResultItem("Book › One, p. 1", hit("One")))), ResultSection("Code", listOf(ResultItem("Book › Two, p. 1", hit("Two"))))),
    )

    private val recorder = Recorder()

    /** Builds [MainCompose] in the rule's activity and renders [first]. */
    private fun start(first: MainState = state): MainCompose {
        lateinit var ui: MainCompose
        rule.runOnUiThread {
            ui = MainCompose(rule.activity, MainModel.KINDS.map { it.first }, MainModel.LANGUAGES.map { it.first }, recorder)
            ui.render(first)
        }
        rule.waitForIdle()
        return ui
    }

    private fun shown(text: String) = rule.onNodeWithText(text).performScrollTo().assertIsDisplayed()

    @Test
    fun aStateShowsAsBefore() {
        start()
        for (t in listOf(
            "Tier test, keyword search only", "Choose a search model (you can change it later)",
            "Recommended: Keyword search only, no model", "Something else", "See https://example.org",
            "Add a book, document or source file", "Index the books folder", "coroutines", "android",
            "Code", "Spanish", // the filters show their selected labels
            "Search", "2 results in 5 ms. Tap one to open it.", "Books", "Book › One, p. 1", "Book › Two, p. 1",
        )) rule.onAllNodesWithText(t)[0].performScrollTo().assertIsDisplayed()
    }

    @Test
    fun chooseAgainReplacesTheOffer() {
        val ui = start()
        rule.runOnUiThread { ui.render(state.copy(models = ModelSection.ChooseAgain)) }
        rule.onAllNodesWithText("Choose a search model (you can change it later)").assertCountEquals(0)
        shown("Choose another search model").performClick()
        rule.runOnUiThread { ui.render(state.copy(models = ModelSection.Empty)) }
        rule.onAllNodesWithText("Choose another search model").assertCountEquals(0)
        assertEquals("chooseAgain", recorder.events.last())
    }

    @Test
    fun tapsAndTypingBecomeEvents() {
        start()
        rule.waitForIdle()
        recorder.events.clear()
        shown("Recommended: Keyword search only, no model").performClick()
        shown("Add a book, document or source file").performClick()
        shown("Index the books folder").performClick()
        shown("Search").performClick()
        shown("Book › Two, p. 1").performClick()
        rule.onNodeWithText("coroutines").performScrollTo().performTextReplacement("snapshots")
        rule.onNodeWithText("android").performScrollTo().performTextReplacement("")
        rule.waitForIdle()
        assertEquals(
            listOf("choose KeywordsOnly", "addFile", "indexFolder", "search", "open Two", "query snapshots", "subject "),
            recorder.events,
        )
    }

    @Test
    fun renderingTheSameStateSendsNoEvents() {
        val ui = start()
        recorder.events.clear()
        rule.runOnUiThread { ui.render(state.copy(status = "Tier test, keyword search only\nIndexing: 50%")) }
        rule.waitForIdle()
        shown("Tier test, keyword search only\nIndexing: 50%")
        shown("coroutines")
        assertEquals(emptyList(), recorder.events, "no echo of the form")
    }
}
