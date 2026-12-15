package rag.sample.ui

import rag.catalog.ModelOption
import rag.sample.main.MainState
import rag.search.Hit

/**
 * The main screen (Phase 15): renders a [MainState] and reports what the user does. An implementation builds the
 * screen once, when created, and performs every change to it; the activity keeps no views.
 *
 * The screen, top to bottom: the status line; the model section; "Add a book, document or source file"; "Index the
 * books folder"; the query field; the subject field; the kind filter; the language filter; "Search"; the result
 * summary; the result list.
 */
interface MainUi {

    /** What the user does on the screen. */
    interface Events {
        fun queryChanged(text: String)
        fun subjectChanged(text: String)
        fun kindChanged(index: Int)
        fun languageChanged(index: Int)
        fun addFile()
        fun indexFolder()
        fun search()
        fun choose(option: ModelOption)
        fun chooseAgain()
        fun open(hit: Hit)
    }

    /** Shows [state]; called on every change, so parts that didn't change must stay as they are. */
    fun render(state: MainState)
}
