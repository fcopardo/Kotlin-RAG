package rag.sample.ui

/**
 * The main screen (Phase 15 step 1): everything `MainActivity` shows, and the only way it touches the screen. An
 * implementation builds the screen once, when created, and performs every change to it; the activity keeps no views.
 *
 * The screen, top to bottom: the status line; the model section; "Add a book, document or source file"; "Index the
 * books folder"; the query field; the subject field; the kind filter; the language filter; "Search"; the result
 * summary; the result list.
 */
interface MainUi {

    /** What the screen's three buttons do. */
    interface Actions {
        fun addFile()
        fun indexFolder()
        fun search()
    }

    /** The search form as the user left it: trimmed texts are the caller's job; indexes into the filter labels. */
    data class SearchForm(val query: String, val subject: String, val kindIndex: Int, val languageIndex: Int)

    /**
     * One option of the first-run model offer: [label] is its button's text; [note], when not null, is a small text
     * under the button (12 sp, web links clickable); [onClick] runs when the button is tapped.
     */
    data class OfferEntry(val label: String, val note: String?, val onClick: () -> Unit)

    /** Replaces the status line's text. */
    fun showStatus(text: String)

    /** Empties the model section. */
    fun clearModelSection()

    /** Adds the "Choose another search model" button to the model section; a tap runs [onClick]. */
    fun showChooseAgain(onClick: () -> Unit)

    /**
     * Adds the first-run offer to the model section: the text "Choose a search model (you can change it later)", then
     * per entry, in order, its button and, when it has one, its note.
     */
    fun showModelOffer(entries: List<OfferEntry>)

    /** The search form's current contents. */
    fun searchForm(): SearchForm

    /**
     * Fills the search form (scripts do this): the query and subject texts, and the filters' selections when
     * [kindIndex] or [languageIndex] is not null (null leaves that filter as it is).
     */
    fun setSearchForm(query: String, subject: String, kindIndex: Int?, languageIndex: Int?)

    /** Empties the result list. */
    fun clearResults()

    /** Replaces the result summary's text ("3 results in 12 ms. Tap one to open it.", "Search failed: …"). */
    fun showResultSummary(text: String)

    /** Adds a section header to the result list: [label] in bold, 18 sp, with space above it. */
    fun addSectionHeader(label: String)

    /** Adds a result to the result list: [text], tappable with the system's ripple; a tap runs [onClick]. */
    fun addResult(text: String, onClick: () -> Unit)
}
