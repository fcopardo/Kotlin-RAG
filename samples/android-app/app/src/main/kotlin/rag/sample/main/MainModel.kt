package rag.sample.main

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import rag.RagException
import rag.catalog.DefaultCatalog
import rag.catalog.FilesSource
import rag.catalog.ModelOption
import rag.search.Hit
import kotlin.time.TimeSource

/**
 * The main screen's logic (Phase 15 step 2): events in, [state] out. Plain Kotlin; everything Android-bound goes
 * through [ports]. Coroutines run in [scope] (the activity's lifecycle scope in the app, a test scope in tests).
 */
class MainModel(private val ports: MainPorts, private val scope: CoroutineScope) {

    private val _state = MutableStateFlow(MainState())

    /** Counts requests to show the model section; see [showModelSection]. Main thread only, like every event. */
    private var modelRequests = 0
    val state: StateFlow<MainState> = _state.asStateFlow()

    /** Shows the setup and the model section, and follows the job queue. Call once. */
    fun start() {
        scope.launch { ports.jobs.collect(::onJobs) }
        _state.update { it.copy(status = ports.describeSetup()) }
        showModelSection()
    }

    // --- form events ---

    fun queryChanged(text: String) = _state.update { it.copy(form = it.form.copy(query = text)) }
    fun subjectChanged(text: String) = _state.update { it.copy(form = it.form.copy(subject = text)) }
    fun kindChanged(index: Int) = _state.update { it.copy(form = it.form.copy(kindIndex = index)) }
    fun languageChanged(index: Int) = _state.update { it.copy(form = it.form.copy(languageIndex = index)) }

    /** Fills the form (scripts): the filters change only when given (null leaves them). */
    fun fillForm(query: String, subject: String, kindIndex: Int?, languageIndex: Int?) = _state.update {
        it.copy(form = it.form.copy(
            query = query, subject = subject,
            kindIndex = kindIndex ?: it.form.kindIndex, languageIndex = languageIndex ?: it.form.languageIndex,
        ))
    }

    // --- the model section (SPEC §20.1) ---

    /**
     * Before any choice, the first-run offer (the recommended option first, each with its size, languages and license);
     * afterwards a way to choose again.
     */
    private fun showModelSection() {
        // A newer request wins: an offer still being prepared for an older one is logged but not shown.
        val request = ++modelRequests
        _state.update { it.copy(models = ModelSection.Empty, status = ports.describeSetup()) }
        if (ports.hasChosenModel()) {
            _state.update { it.copy(models = ModelSection.ChooseAgain) }
            return
        }
        scope.launch {
            val offer = try {
                ports.offer()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A newer request (a choice, which reopens the library) can close what the offer was reading; that
                // request shows its own section, so this one is dropped. Any other failure is a real one.
                if (request != modelRequests) return@launch else throw e
            }
            ports.log("Model offer: recommended ${key(offer.recommended)}; then ${offer.others.joinToString { key(it) }}")
            val entries = (listOf(offer.recommended) + offer.others).mapIndexed { i, option ->
                val build = when (option) { is ModelOption.Download -> option.build; is ModelOption.Import -> option.build; else -> null }
                OfferEntry(
                    label = (if (i == 0) "Recommended: " else "") + label(option),
                    note = build?.let { (if (option is ModelOption.Import) "Get its files from ${it.pageUrl}, then pick their folder. " else "") + license(it) },
                    option = option,
                )
            }
            if (request == modelRequests) _state.update { it.copy(models = ModelSection.Offer(entries)) }
        }
    }

    fun chooseAgain() {
        ports.forgetChoice()
        showModelSection()
    }

    fun choose(option: ModelOption) {
        when (option) {
            is ModelOption.Download -> {
                ports.download(option.build.storedName)
                _state.update { it.copy(status = "Downloading ${option.build.storedName}…") }
            }
            is ModelOption.Import -> ports.startImport(option.build)
            // Searches keep the old model's vectors until the library has the new one's (ModelSwitch).
            is ModelOption.UseInstalled -> { ports.use(option.build.storedName); showModelSection() }
            ModelOption.KeywordsOnly -> { ports.keywordsOnly(); showModelSection() }
        }
    }

    /** An import of [build]'s files ended: [problems] is empty when it was imported and chosen. */
    fun importFinished(build: FilesSource, problems: List<String>) {
        if (problems.isEmpty()) ports.embedLibrary()
        if (problems.isEmpty()) ports.log("Imported ${build.storedName}; it is the search model now")
        else ports.log("Import of ${build.storedName} failed: ${problems.joinToString("; ")}")
        showModelSection()
        // After refreshing the section (which shows the setup), so a failure's message stays visible.
        if (problems.isNotEmpty()) _state.update { it.copy(status = "Those files don't match ${build.storedName}: ${problems.joinToString("; ")}") }
    }

    /**
     * Scripts drive the choice with `--es model …`: `offer` (log it), `download:<stored name>`, `use:<stored name>`,
     * `import:<stored name>:<folder on the device>`, `keywords`, `reset` (no choice), `drop` (free old vectors).
     */
    fun scriptModel(command: String) {
        val parts = command.split(':', limit = 3)
        val build = parts.getOrNull(1)?.let { DefaultCatalog.CATALOG.build(it) }
        when (parts[0]) {
            "reset" -> chooseAgain()
            "keywords" -> choose(ModelOption.KeywordsOnly)
            "download" -> build?.let { choose(ModelOption.Download(it)) }
            "use" -> build?.let { choose(ModelOption.UseInstalled(it)) }
            "import" -> if (build != null) scope.launch { importFinished(build, ports.importDir(build, parts[2])) }
            "offer" -> showModelSection()
            // Frees the old model's vectors once a switch is over (RagEngine.droppableModels).
            "drop" -> scope.launch {
                val (names, books) = ports.dropOldModels()
                ports.log("Dropped ${names.ifEmpty { listOf("nothing") }.joinToString()} ($books book vector sets)")
            }
        }
    }

    // --- the library ---

    fun addFile() = ports.pickFile()

    /** Indexes every book, document and source file in the books folder. */
    fun indexFolder() {
        scope.launch {
            if (!ports.hasFilesToIndex()) _state.update { it.copy(status = "No book, document or source file in ${ports.booksDir()}") }
            else ports.indexBooks()
        }
    }

    /** A picked file was copied into the books folder as [fileName], or wasn't a book, document or source file (null). */
    fun fileImported(displayName: String, fileName: String?) {
        if (fileName == null) {
            _state.update { it.copy(status = "$displayName isn't a book, a document or a source file.") }
            return
        }
        ports.log("indexing $fileName")
        ports.indexBooks()
    }

    /** Shows the job queue: what runs now, and how the last job ended. */
    private fun onJobs(jobs: JobsStatus) {
        val line = when {
            jobs.running != null -> {
                val label = jobs.running.label ?: "Starting…"
                if (jobs.running.total > 0) "$label: ${jobs.running.done * 100 / jobs.running.total}%" else label
            }
            jobs.ended != null -> (if (jobs.ended.failed) "Failed: " else "") + jobs.ended.result
            else -> ""
        }
        if (jobs.running == null && jobs.ended?.succeeded == true) showModelSection()
        _state.update { it.copy(status = ports.describeSetup() + if (line.isEmpty()) "" else "\n" + line) }
    }

    // --- search ---

    /**
     * Searches, then lists the hits. With a kind selected, its best 5. With All, the best 3 of each kind in its own
     * section ("Books", "Code"…), in a fixed order, so a book's passages don't crowd out the code; one kind found shows
     * as a plain list. [openResult] opens hit N of the list as shown, counting across sections (scripting).
     */
    fun search(openResult: Int? = null) {
        val form = _state.value.form
        val q = form.query.trim().takeIf { it.isNotEmpty() } ?: return
        val s = form.subject.trim().takeIf { it.isNotEmpty() }
        val kind = KINDS[form.kindIndex].second
        val languages = LANGUAGES[form.languageIndex].second?.let { listOf(it) }
        scope.launch {
            _state.update { it.copy(results = emptyList()) }
            try {
                val started = TimeSource.Monotonic.markNow()
                val sections: Map<String, List<Hit>> = ports.search(q, s, kind, languages)
                val ms = started.elapsedNow().inWholeMilliseconds
                val hits = sections.values.flatten()
                val headed = kind == null && sections.size > 1
                val summary = if (hits.isEmpty()) "No results ($ms ms)." else "${hits.size} results in $ms ms. Tap one to open it."
                val log = StringBuilder("query '$q' subject '$s' kind '$kind' languages $languages: $summary")
                val shown = sections.map { (k, kindHits) ->
                    if (headed) log.append("\n== ").append(kindLabel(k))
                    kindHits.forEach { hit -> log.append("\n").append(citation(hit)).append(" [").append(hit.matchType).append(", ").append(hit.language).append("]") }
                    ResultSection(if (headed) kindLabel(k) else null, kindHits.map { ResultItem(resultText(it), it) })
                }
                _state.update { it.copy(summary = summary, results = shown) }
                ports.log(log.toString())
                openResult?.let { n -> hits.getOrNull(n)?.let { open(it) } }
            } catch (e: RagException) {
                _state.update { it.copy(summary = "Search failed: ${e.message}") }
            }
        }
    }

    /** Opens [hit] in its book, or in its section's stored text. */
    fun open(hit: Hit) {
        scope.launch { ports.open(hit, citation(hit)) }
    }

    companion object {
        /** The kind filter's entries: label, and the kind passed to search (null = everything, the default). */
        val KINDS = listOf("All" to null, "Books" to "book", "Papers" to "paper", "Contracts" to "contract", "Code" to "code")

        /** The language filter's entries: label, and the language passed to search (null = every language). Code always matches. */
        val LANGUAGES = listOf("Any language" to null, "English" to "en", "Spanish" to "es")

        /** "Books", "Papers"… as in the kind filter; an unknown kind as it is. */
        fun kindLabel(kind: String) = KINDS.firstOrNull { it.second == kind }?.first ?: kind

        /** "Title › Chapter, p. 12" (or pp. 12–13; a source file's path as it is: a passage never spans two files). */
        fun citation(hit: Hit): String {
            val pages = if (hit.pageKind == "file") hit.paragraph.pageStartLabel else hit.paragraph.pageStartLabel.let { start ->
                if (start == hit.paragraph.pageEndLabel) "p. $start" else "pp. $start–${hit.paragraph.pageEndLabel}"
            }
            return "${hit.bookTitle} › ${hit.chapter.title}, $pages"
        }

        fun resultText(hit: Hit) = "${citation(hit)} [${hit.matchType}, ${hit.language}]\n${(hit.summary ?: hit.paragraph.text).take(300)}"

        private val catalog get() = DefaultCatalog.CATALOG

        fun label(option: ModelOption): String = when (option) {
            is ModelOption.Download -> "Download ${about(option.build)}, ${mb(option.build)} MB"
            is ModelOption.Import -> "Use ${about(option.build)}: you download it"
            is ModelOption.UseInstalled -> "Use ${about(option.build)}, already on this phone"
            ModelOption.KeywordsOnly -> "Keyword search only, no model"
        }

        /** One line for the log and scripts: `download snowflake-arctic-embed2@onnx-int8` and so on. */
        fun key(option: ModelOption): String = when (option) {
            is ModelOption.Download -> "download ${option.build.storedName}"
            is ModelOption.Import -> "import ${option.build.storedName}"
            is ModelOption.UseInstalled -> "use ${option.build.storedName}"
            ModelOption.KeywordsOnly -> "keywords"
        }

        /** The license line under an option: its name and terms. */
        fun license(build: FilesSource): String = catalog.modelOf(build).license.let { "${it.id} license: ${it.termsUrl}" }

        private fun about(build: FilesSource): String {
            val m = catalog.modelOf(build)
            return "${m.name} (${if (m.multilingual) "Spanish, English and more" else "English"})"
        }

        private fun mb(build: FilesSource) = (build.bytes + 500_000) / 1_000_000
    }
}
