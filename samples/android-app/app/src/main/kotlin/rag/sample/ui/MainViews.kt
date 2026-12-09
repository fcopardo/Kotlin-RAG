package rag.sample.ui

import android.util.TypedValue
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.ComponentActivity

/**
 * [MainUi] with Android views, built in code (no layouts), exactly as `MainActivity` built them before Phase 15.
 *
 * Construction (in `init`, rules 1–4):
 * 1. Views: `status` (TextView); `modelBox` (vertical LinearLayout); `results` (TextView); `resultList` (vertical
 *    LinearLayout); `query` (EditText, hint "Ask something about your books"); `subject` (EditText, hint "Subject filter
 *    (optional), e.g. android"); `kindFilter` and `languageFilter` (Spinner, each with
 *    `ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, labels)` over [kindLabels] and
 *    [languageLabels]).
 * 2. Buttons: "Add a book, document or source file" → `actions.addFile()`; "Index the books folder" →
 *    `actions.indexFolder()`; "Search" → `actions.search()`.
 * 3. A vertical LinearLayout with padding (48, 24, 48, 48) holds, in this order, each with
 *    `LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)`: status, modelBox, the add button, the index button, query,
 *    subject, kindFilter, languageFilter, the search button, results, resultList.
 * 4. `activity.setContentView(ScrollView(activity).apply { addView(column) }.also(::padForSystemBars))`.
 *
 * Methods:
 * - [showStatus]: `status.text = text`. [showResultSummary]: `results.text = text`.
 * - [clearModelSection]: `modelBox.removeAllViews()`. [clearResults]: `resultList.removeAllViews()`.
 * - [showChooseAgain]: adds to modelBox a Button "Choose another search model" whose click runs `onClick`.
 * - [showModelOffer]: adds to modelBox a TextView "Choose a search model (you can change it later)"; then per entry a
 *   Button (text = `label`, click runs `onClick`) and, when `note` is not null, a TextView with `text = note`,
 *   `autoLinkMask = android.text.util.Linkify.WEB_URLS`, `textSize = 12f`.
 * - [searchForm]: `SearchForm(query.text.toString(), subject.text.toString(), kindFilter.selectedItemPosition,
 *   languageFilter.selectedItemPosition)` (texts as typed, not trimmed).
 * - [setSearchForm]: `query.setText(query)`, `subject.setText(subject)`, and `setSelection(index)` on each filter whose
 *   index is not null.
 * - [addSectionHeader]: adds to resultList a TextView with `text = label`,
 *   `setTypeface(typeface, android.graphics.Typeface.BOLD)`, `textSize = 18f`, `setPadding(0, 32, 0, 8)`.
 * - [addResult]: adds to resultList a TextView with `text = text`, `setPadding(0, 24, 0, 24)`, `isClickable = true`, the
 *   theme's `android.R.attr.selectableItemBackground` as its background (resolve it with `TypedValue` and
 *   `context.theme.resolveAttribute(..., true)`, then `setBackgroundResource(value.resourceId)`), and a click listener
 *   that runs `onClick`.
 */
class MainViews(
    private val activity: ComponentActivity,
    private val kindLabels: List<String>,
    private val languageLabels: List<String>,
    private val actions: MainUi.Actions,
) : MainUi {

    private lateinit var status: TextView
    private lateinit var modelBox: LinearLayout
    private lateinit var results: TextView
    private lateinit var resultList: LinearLayout
    private lateinit var query: EditText
    private lateinit var subject: EditText
    private lateinit var kindFilter: Spinner
    private lateinit var languageFilter: Spinner

    init {
        status = TextView(activity)
        modelBox = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        results = TextView(activity)
        resultList = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        query = EditText(activity).apply { hint = "Ask something about your books" }
        subject = EditText(activity).apply { hint = "Subject filter (optional), e.g. android" }
        kindFilter = Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, kindLabels)
        }
        languageFilter = Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, languageLabels)
        }
        val pick = Button(activity).apply { text = "Add a book, document or source file"; setOnClickListener { actions.addFile() } }
        val folder = Button(activity).apply { text = "Index the books folder"; setOnClickListener { actions.indexFolder() } }
        val go = Button(activity).apply { text = "Search"; setOnClickListener { actions.search() } }
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 48)
            listOf(status, modelBox, pick, folder, query, subject, kindFilter, languageFilter, go, results, resultList).forEach { addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        }
        activity.setContentView(ScrollView(activity).apply { addView(column) }.also(::padForSystemBars))
    }

    override fun showStatus(text: String) {
        status.text = text
    }

    override fun clearModelSection() {
        modelBox.removeAllViews()
    }

    override fun showChooseAgain(onClick: () -> Unit) {
        modelBox.addView(Button(activity).apply {
            text = "Choose another search model"
            setOnClickListener { onClick() }
        })
    }

    override fun showModelOffer(entries: List<MainUi.OfferEntry>) {
        modelBox.addView(TextView(activity).apply { text = "Choose a search model (you can change it later)" })
        entries.forEach { entry ->
            modelBox.addView(Button(activity).apply {
                text = entry.label
                setOnClickListener { entry.onClick() }
            })
            entry.note?.let { note ->
                modelBox.addView(TextView(activity).apply {
                    text = note
                    autoLinkMask = android.text.util.Linkify.WEB_URLS
                    textSize = 12f
                })
            }
        }
    }

    override fun searchForm(): MainUi.SearchForm = MainUi.SearchForm(
        query.text.toString(),
        subject.text.toString(),
        kindFilter.selectedItemPosition,
        languageFilter.selectedItemPosition,
    )

    override fun setSearchForm(query: String, subject: String, kindIndex: Int?, languageIndex: Int?) {
        this.query.setText(query)
        this.subject.setText(subject)
        kindIndex?.let { kindFilter.setSelection(it) }
        languageIndex?.let { languageFilter.setSelection(it) }
    }

    override fun clearResults() {
        resultList.removeAllViews()
    }

    override fun showResultSummary(text: String) {
        results.text = text
    }

    override fun addSectionHeader(label: String) {
        resultList.addView(TextView(activity).apply {
            text = label
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            textSize = 18f
            setPadding(0, 32, 0, 8)
        })
    }

    override fun addResult(text: String, onClick: () -> Unit) {
        // The text is set outside `apply`: the parameter would be shadowed by TextView's own `text`.
        val item = TextView(activity)
        item.text = text
        resultList.addView(item.apply {
            setPadding(0, 24, 0, 24)
            isClickable = true
            // The system's ripple, so a tap shows.
            val ripple = TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
            setBackgroundResource(ripple.resourceId)
            setOnClickListener { onClick() }
        })
    }
}
