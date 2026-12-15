package rag.sample.main

import rag.catalog.ModelOption
import rag.search.Hit

/**
 * Everything the main screen shows (Phase 15 step 2). Immutable: [MainModel] publishes a new one on every change and a
 * [rag.sample.ui.MainUi] renders it.
 */
data class MainState(
    /** The status line: the setup, then the job line or a message. */
    val status: String = "",
    val models: ModelSection = ModelSection.Empty,
    val form: SearchForm = SearchForm(),
    /** The result summary ("3 results in 12 ms. Tap one to open it.", "Search failed: …"); empty before any search. */
    val summary: String = "",
    val results: List<ResultSection> = emptyList(),
)

/** The model section: nothing (while the offer is being prepared), the first-run offer, or a way to choose again. */
sealed interface ModelSection {
    data object Empty : ModelSection
    data object ChooseAgain : ModelSection
    /** The first-run offer, recommended option first. */
    data class Offer(val entries: List<OfferEntry>) : ModelSection
}

/** One option of the offer: its button's [label], an optional [note] under it (with web links), and the [option]. */
data class OfferEntry(val label: String, val note: String?, val option: ModelOption)

/** The search form: the texts as typed, and indexes into [MainModel.KINDS] and [MainModel.LANGUAGES]. */
data class SearchForm(val query: String = "", val subject: String = "", val kindIndex: Int = 0, val languageIndex: Int = 0)

/** A run of results; [header] (e.g. "Books") only when results come in several kinds. */
data class ResultSection(val header: String?, val items: List<ResultItem>)

/** One result as shown ([text]: citation, match type, language, then up to 300 characters) and its [hit]. */
data class ResultItem(val text: String, val hit: Hit)
