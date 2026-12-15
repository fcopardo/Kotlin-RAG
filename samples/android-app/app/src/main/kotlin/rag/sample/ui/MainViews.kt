package rag.sample.ui

import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.ComponentActivity
import rag.sample.main.MainState
import rag.sample.main.ModelSection
import rag.sample.main.ResultSection

/**
 * [MainUi] with Android views, built in code (no layouts): the same views, texts and sizes as before Phase 15, now
 * rendering a [MainState] and reporting events.
 *
 * Construction (in `init`, rules 1–5):
 * 1. Views: `status` (TextView); `modelBox` (vertical LinearLayout); `results` (TextView); `resultList` (vertical
 *    LinearLayout); `query` (EditText, hint "Ask something about your books"); `subject` (EditText, hint "Subject filter
 *    (optional), e.g. android"); `kindFilter` and `languageFilter` (Spinner, each with
 *    `ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, labels)` over [kindLabels] and
 *    [languageLabels]).
 * 2. Buttons: "Add a book, document or source file" → `events.addFile()`; "Index the books folder" →
 *    `events.indexFolder()`; "Search" → `events.search()`.
 * 3. Listeners: on `query` and `subject`, a `TextWatcher` whose `afterTextChanged(s)` calls `events.queryChanged(s.toString())`
 *    (`events.subjectChanged` for subject); on each spinner an `AdapterView.OnItemSelectedListener` whose
 *    `onItemSelected` calls `events.kindChanged(position)` (`events.languageChanged` for the language filter) and whose
 *    `onNothingSelected` does nothing.
 * 4. A vertical LinearLayout with padding (48, 24, 48, 48) holds, in this order, each with
 *    `LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)`: status, modelBox, the add button, the index button, query,
 *    subject, kindFilter, languageFilter, the search button, results, resultList.
 * 5. `activity.setContentView(ScrollView(activity).apply { addView(column) }.also(::padForSystemBars))`.
 *
 * [render] (rules 1–4). It is called on every change: only what differs from the views (or from the last rendered
 * state) is touched, so typing, the cursor and scrolling are not disturbed.
 * 1. `status.text = state.status` when `status.text.toString() != state.status`; the same for `results` and
 *    `state.summary`.
 * 2. When `state.models != lastModels` (a private field, initially null): `modelBox.removeAllViews()`, then
 *    - `ModelSection.Empty`: nothing;
 *    - `ModelSection.ChooseAgain`: a Button "Choose another search model" → `events.chooseAgain()`;
 *    - `ModelSection.Offer`: a TextView "Choose a search model (you can change it later)"; then per entry a Button
 *      (`text = entry.label`, click → `events.choose(entry.option)`) and, when `entry.note` is not null, a TextView with
 *      `text = note`, `autoLinkMask = android.text.util.Linkify.WEB_URLS`, `textSize = 12f`.
 *    Then `lastModels = state.models`.
 * 3. The form: `query.setText(state.form.query)` when `query.text.toString() != state.form.query` (the same for
 *    subject); `kindFilter.setSelection(state.form.kindIndex)` when `kindFilter.selectedItemPosition` differs (the same
 *    for the language filter and `languageIndex`).
 * 4. When `state.results != lastResults` (a private field, initially null): `resultList.removeAllViews()`, then per
 *    section, in order: when `section.header` is not null, a TextView with `text = header`,
 *    `setTypeface(typeface, android.graphics.Typeface.BOLD)`, `textSize = 18f`, `setPadding(0, 32, 0, 8)`; then per item
 *    a TextView with `text = item.text`, `setPadding(0, 24, 0, 24)`, `isClickable = true`, the theme's
 *    `android.R.attr.selectableItemBackground` as background (resolved with `TypedValue` and
 *    `context.theme.resolveAttribute(..., true)`, then `setBackgroundResource(value.resourceId)`), click →
 *    `events.open(item.hit)`. Then `lastResults = state.results`.
 */
class MainViews(
    private val activity: ComponentActivity,
    private val kindLabels: List<String>,
    private val languageLabels: List<String>,
    private val events: MainUi.Events,
) : MainUi {

    private lateinit var status: TextView
    private lateinit var modelBox: LinearLayout
    private lateinit var results: TextView
    private lateinit var resultList: LinearLayout
    private lateinit var query: EditText
    private lateinit var subject: EditText
    private lateinit var kindFilter: Spinner
    private lateinit var languageFilter: Spinner

    /** The last rendered model section and results: null until the first render, so both are built then. */
    private var lastModels: ModelSection? = null
    private var lastResults: List<ResultSection>? = null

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
        val pick = Button(activity).apply { text = "Add a book, document or source file"; setOnClickListener { events.addFile() } }
        val folder = Button(activity).apply { text = "Index the books folder"; setOnClickListener { events.indexFolder() } }
        val go = Button(activity).apply { text = "Search"; setOnClickListener { events.search() } }
        query.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { events.queryChanged(s.toString()) }
        })
        subject.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { events.subjectChanged(s.toString()) }
        })
        kindFilter.setOnItemSelectedListener(object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { events.kindChanged(position) }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        })
        languageFilter.setOnItemSelectedListener(object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { events.languageChanged(position) }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        })
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 48)
            listOf(status, modelBox, pick, folder, query, subject, kindFilter, languageFilter, go, results, resultList).forEach { addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        }
        activity.setContentView(ScrollView(activity).apply { addView(column) }.also(::padForSystemBars))
    }

    override fun render(state: MainState) {
        if (status.text.toString() != state.status) status.text = state.status
        if (results.text.toString() != state.summary) results.text = state.summary
        if (state.models != lastModels) {
            modelBox.removeAllViews()
            when (val models = state.models) {
                ModelSection.Empty -> {}
                ModelSection.ChooseAgain -> modelBox.addView(Button(activity).apply {
                    text = "Choose another search model"
                    setOnClickListener { events.chooseAgain() }
                })
                is ModelSection.Offer -> {
                    modelBox.addView(TextView(activity).apply { text = "Choose a search model (you can change it later)" })
                    models.entries.forEach { entry ->
                        modelBox.addView(Button(activity).apply {
                            text = entry.label
                            setOnClickListener { events.choose(entry.option) }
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
            }
            lastModels = state.models
        }
        if (query.text.toString() != state.form.query) query.setText(state.form.query)
        if (subject.text.toString() != state.form.subject) subject.setText(state.form.subject)
        if (kindFilter.selectedItemPosition != state.form.kindIndex) kindFilter.setSelection(state.form.kindIndex)
        if (languageFilter.selectedItemPosition != state.form.languageIndex) languageFilter.setSelection(state.form.languageIndex)
        if (state.results != lastResults) {
            resultList.removeAllViews()
            state.results.forEach { section ->
                section.header?.let { header ->
                    resultList.addView(TextView(activity).apply {
                        text = header
                        setTypeface(typeface, android.graphics.Typeface.BOLD)
                        textSize = 18f
                        setPadding(0, 32, 0, 8)
                    })
                }
                section.items.forEach { item ->
                    resultList.addView(TextView(activity).apply {
                        text = item.text
                        setPadding(0, 24, 0, 24)
                        isClickable = true
                        // The system's ripple, so a tap shows.
                        val ripple = TypedValue()
                        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
                        setBackgroundResource(ripple.resourceId)
                        setOnClickListener { events.open(item.hit) }
                    })
                }
            }
            lastResults = state.results
        }
    }
}
