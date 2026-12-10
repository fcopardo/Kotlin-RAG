package rag.sample.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import rag.sample.main.MainState
import rag.sample.main.ModelSection
import rag.sample.main.ResultSection
import rag.search.Hit

/**
 * [MainUi] with Compose (Phase 15 step 3): the same screen as [MainViews], element for element, in the same order and
 * with the same texts. Sizes given in px below are converted with the screen's density (`with(LocalDensity.current)
 * { 48.toDp() }`), so both implementations measure the same.
 *
 * Construction: a private `current = mutableStateOf(MainState())`; in `init`,
 * `activity.setContent { MaterialTheme { MainScreen(current.value, kindLabels, languageLabels, events) } }`.
 * [render]: `current.value = state` (Compose redraws only what changed).
 *
 * [MainScreen] (rules 1–9), one `Column` with `Modifier.fillMaxSize()
 * .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.ime)).verticalScroll(rememberScrollState())
 * .padding(start = 48px, top = 24px, end = 48px, bottom = 48px)` holding, in order:
 * 1. `Text(state.status)`.
 * 2. The model section: `ModelSection.Empty` shows nothing; `ModelSection.ChooseAgain` a full-width `Button` with
 *    `Text("Choose another search model")` → `events.chooseAgain()`; `ModelSection.Offer` a
 *    `Text("Choose a search model (you can change it later)")`, then per entry a full-width `Button` with
 *    `Text(entry.label)` → `events.choose(entry.option)` and, when `entry.note` is not null, `Text(linked(note),
 *    fontSize = 12.sp)`, where `linked` makes every `https?://\S+` in the note a link
 *    (`buildAnnotatedString` with `withLink(LinkAnnotation.Url(url)) { append(url) }`).
 * 3. Full-width `Button`s "Add a book, document or source file" → `events.addFile()` and "Index the books folder" →
 *    `events.indexFolder()`.
 * 4. The query and subject fields: full-width `TextField`s with `placeholder = { Text("Ask something about your
 *    books") }` and `{ Text("Subject filter (optional), e.g. android") }`. Each keeps its own
 *    `var field by remember { mutableStateOf(TextFieldValue(state.form.query)) }` (so typing never waits for the
 *    model), sends `events.queryChanged(it.text)` (`subjectChanged`) on every change, and follows the state with
 *    `LaunchedEffect(state.form.query) { if (field.text != state.form.query) field = TextFieldValue(state.form.query,
 *    TextRange(state.form.query.length)) }`.
 * 5. The kind and language filters, each a `Filter(labels, selected, onSelect)`: a `Box` holding a full-width
 *    `TextButton(onClick = { expanded = true })` with `Text(labels[selected], Modifier.weight(1f))` and `Text("▾")`,
 *    and a `DropdownMenu(expanded, onDismissRequest = { expanded = false })` with a `DropdownMenuItem(text = { Text(label)
 *    }, onClick = { expanded = false; onSelect(i) })` per label. Kind: `kindLabels`, `state.form.kindIndex`,
 *    `events::kindChanged`; language: `languageLabels`, `state.form.languageIndex`, `events::languageChanged`.
 * 6. A full-width `Button` "Search" → `events.search()`.
 * 7. `Text(state.summary)` when it isn't empty.
 * 8. Per result section, in order: when `section.header` is not null, `Text(header, fontWeight = FontWeight.Bold,
 *    fontSize = 18.sp, modifier = Modifier.padding(top = 32px, bottom = 8px))`; then per item
 *    `Text(item.text, Modifier.fillMaxWidth().clickable { events.open(item.hit) }.padding(vertical = 24px))`.
 * 9. Nothing else: no app bar, no theme colours beyond `MaterialTheme`'s defaults.
 */
class MainCompose(
    private val activity: ComponentActivity,
    private val kindLabels: List<String>,
    private val languageLabels: List<String>,
    private val events: MainUi.Events,
) : MainUi {

    private val current = mutableStateOf(MainState())

    init {
        activity.setContent { MaterialTheme { MainScreen(current.value, kindLabels, languageLabels, events) } }
    }

    override fun render(state: MainState) {
        current.value = state
    }
}

/** The main screen's content, a section per composable: see [MainCompose]. */
@Composable
internal fun MainScreen(state: MainState, kindLabels: List<String>, languageLabels: List<String>, events: MainUi.Events) {
    Column(
        Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.ime))
            .verticalScroll(rememberScrollState())
            .padding(start = px(48), top = px(24), end = px(48), bottom = px(48)),
    ) {
        Text(state.status)
        Models(state.models, events)
        LibraryButtons(events)
        SearchField(state.form.query, "Ask something about your books", events::queryChanged)
        SearchField(state.form.subject, "Subject filter (optional), e.g. android", events::subjectChanged)
        Filter(kindLabels, state.form.kindIndex, events::kindChanged)
        Filter(languageLabels, state.form.languageIndex, events::languageChanged)
        WideButton("Search", events::search)
        Results(state.summary, state.results, events::open)
    }
}

/** The model section (rule 2): nothing, a way to choose again, or the first-run offer with its notes. */
@Composable
private fun Models(models: ModelSection, events: MainUi.Events) {
    when (models) {
        ModelSection.Empty -> Unit
        ModelSection.ChooseAgain -> WideButton("Choose another search model", events::chooseAgain)
        is ModelSection.Offer -> {
            Text("Choose a search model (you can change it later)")
            models.entries.forEach { entry ->
                WideButton(entry.label) { events.choose(entry.option) }
                entry.note?.let { note -> Text(linked(note), fontSize = 12.sp) }
            }
        }
    }
}

/** Adding a file and indexing the books folder (rule 3). */
@Composable
private fun LibraryButtons(events: MainUi.Events) {
    WideButton("Add a book, document or source file", events::addFile)
    WideButton("Index the books folder", events::indexFolder)
}

/**
 * A search form field (rule 4): it keeps its own text, so typing never waits for the model, reports every change, and
 * follows [value] when the state changes it (a script fills the form).
 */
@Composable
private fun SearchField(value: String, placeholder: String, onChange: (String) -> Unit) {
    var field by remember { mutableStateOf(TextFieldValue(value)) }
    LaunchedEffect(value) {
        if (field.text != value) field = TextFieldValue(value, TextRange(value.length))
    }
    TextField(
        value = field,
        onValueChange = { field = it; onChange(it.text) },
        modifier = Modifier.fillMaxWidth(),
        placeholder = { Text(placeholder) },
    )
}

/** The summary, then each section's header and results; a tap opens the hit (rules 7 and 8). */
@Composable
private fun Results(summary: String, results: List<ResultSection>, onOpen: (Hit) -> Unit) {
    if (summary.isNotEmpty()) Text(summary)
    results.forEach { section ->
        section.header?.let { header ->
            Text(header, fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.padding(top = px(32), bottom = px(8)))
        }
        section.items.forEach { item ->
            Text(item.text, Modifier.fillMaxWidth().clickable { onOpen(item.hit) }.padding(vertical = px(24)))
        }
    }
}

/** A full-width button with [text]. */
@Composable
private fun WideButton(text: String, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = Modifier.fillMaxWidth()) { Text(text) }
}

/** One of the two filters: a button showing the selected label, and the menu of all labels. */
@Composable
private fun Filter(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            Text(labels[selected], Modifier.weight(1f))
            Text("▾")
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            labels.forEachIndexed { index, label ->
                DropdownMenuItem(text = { Text(label) }, onClick = { expanded = false; onSelect(index) })
            }
        }
    }
}

/** The screen's sizes are given in px (as the views use them); [value] px become [value] px on this screen. */
@Composable
private fun px(value: Int): Dp = with(LocalDensity.current) { value.toDp() }

/** [note] with every web URL a link. */
private fun linked(note: String): AnnotatedString = buildAnnotatedString {
    var rest = note
    while (true) {
        val url = URL.find(rest) ?: break
        append(rest.substring(0, url.range.first))
        withLink(LinkAnnotation.Url(url.value)) { append(url.value) }
        rest = rest.substring(url.range.last + 1)
    }
    append(rest)
}

private val URL = Regex("https?://\\S+")