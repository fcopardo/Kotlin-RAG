package rag.sample

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rag.BookFormat
import rag.android.ModelChoice
import rag.catalog.FilesSource
import rag.catalog.ModelOption
import rag.sample.main.JobsStatus
import rag.sample.main.MainModel
import rag.sample.main.MainPorts
import rag.sample.ui.MainCompose
import rag.sample.ui.MainUi
import rag.sample.ui.MainViews
import rag.sample.ui.UiChoice
import rag.search.Hit
import java.io.File

/**
 * A deliberately plain screen: index books, documents and source files, then search them, optionally by
 * subject and kind. The screen's logic is [MainModel]; its views are [MainViews]; this activity connects them to
 * Android (pickers, intents, other screens, the job queue) as the model's [MainPorts].
 *
 * Scriptable for testing (adb shell am start -n rag.sample/.MainActivity --ez indexFolder true
 * --es query "..." --es subject "..." --es kind code --es language es): results are also logged with the tag RagSample.
 */
class MainActivity : ComponentActivity() {

    private lateinit var model: MainModel

    private val pickBook = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(::importAndIndex) }

    /** The build being imported while the folder picker is open. */
    private var importing: FilesSource? = null
    private val pickModelFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val build = importing ?: return@registerForActivityResult
        if (uri != null) lifecycleScope.launch { model.importFinished(build, ModelSetup.importTree(this@MainActivity, build, uri)) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        model = MainModel(ports, lifecycleScope)
        UiChoice.take(this, intent)
        val events = object : MainUi.Events {
            override fun queryChanged(text: String) = model.queryChanged(text)
            override fun subjectChanged(text: String) = model.subjectChanged(text)
            override fun kindChanged(index: Int) = model.kindChanged(index)
            override fun languageChanged(index: Int) = model.languageChanged(index)
            override fun addFile() = model.addFile()
            override fun indexFolder() = model.indexFolder()
            override fun search() = model.search()
            override fun choose(option: ModelOption) = model.choose(option)
            override fun chooseAgain() = model.chooseAgain()
            override fun open(hit: Hit) = model.open(hit)
        }
        val kinds = MainModel.KINDS.map { it.first }
        val languages = MainModel.LANGUAGES.map { it.first }
        val ui: MainUi = if (UiChoice.compose(this)) MainCompose(this, kinds, languages, events) else MainViews(this, kinds, languages, events)
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { model.state.collect(ui::render) } }
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        model.start()

        handleExtras(intent)
        addOnNewIntentListener(::handleExtras)
    }

    private fun handleExtras(i: Intent) {
        i.getStringExtra("model")?.let(model::scriptModel)
        if (i.getBooleanExtra("indexFolder", false)) model.indexFolder()
        i.getStringExtra("query")?.let { q ->
            model.fillForm(
                q, i.getStringExtra("subject").orEmpty(),
                MainModel.KINDS.indexOfFirst { it.second == i.getStringExtra("kind") }.takeIf { it > 0 },
                MainModel.LANGUAGES.indexOfFirst { it.second == i.getStringExtra("language") }.takeIf { it > 0 },
            )
            model.search(openResult = i.getIntExtra("openResult", -1).takeIf { it >= 0 })
        }
    }

    /** The model's way to Android and the app. */
    private val ports = object : MainPorts {
        override fun describeSetup(): String {
            val tier = RagLibrary.tier(this@MainActivity)
            val m = RagLibrary.model(this@MainActivity)
            val model = when {
                m == null -> "keyword search only"
                RagLibrary.hasModel(this@MainActivity) -> "${m.storedName} ready"
                else -> "${m.storedName} not on this phone: keyword search only"
            }
            return "Tier ${tier.name.lowercase()}, $model"
        }

        override fun hasChosenModel() = ModelChoice.get(this@MainActivity) != null
        override suspend fun offer() = ModelSetup.offer(this@MainActivity)
        override fun forgetChoice() { ModelChoice.clear(this@MainActivity); RagLibrary.reset() }
        override fun download(storedName: String) = Jobs.download(this@MainActivity, storedName)

        override fun startImport(build: FilesSource) {
            importing = build
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(build.pageUrl)))
            pickModelFolder.launch(null)
        }

        override fun use(storedName: String) { ModelSetup.use(this@MainActivity, storedName); Jobs.embedLibrary(this@MainActivity) }
        override fun keywordsOnly() = ModelSetup.keywordsOnly(this@MainActivity)
        override fun embedLibrary() = Jobs.embedLibrary(this@MainActivity)
        override suspend fun importDir(build: FilesSource, path: String) = ModelSetup.importDir(this@MainActivity, build, File(path))

        override suspend fun dropOldModels(): Pair<List<String>, Int> {
            val engine = RagLibrary.engine(this@MainActivity)
            val names = engine.droppableModels()
            return names to names.sumOf { engine.dropModel(it) }
        }

        override fun booksDir() = RagLibrary.booksDir(this@MainActivity).toString()
        override suspend fun hasFilesToIndex() =
            withContext(Dispatchers.IO) { BookFiles.inFolder(RagLibrary.booksDir(this@MainActivity)) }.isNotEmpty()
        override fun indexBooks() = Jobs.indexBooks(this@MainActivity)
        override fun pickFile() = pickBook.launch(BOOK_TYPES)

        override suspend fun search(query: String, subject: String?, kind: String?, languages: List<String>?): Map<String, List<Hit>> {
            val engine = RagLibrary.engine(this@MainActivity)
            return if (kind != null) mapOf(kind to engine.search(query, k = 5, subject = subject, kind = kind, languages = languages))
            else engine.searchByKind(query, kPerKind = 3, subject = subject, languages = languages)
        }

        override suspend fun open(hit: Hit, citation: String) = openHit(hit, citation)

        // A getter: the activity has no context while its fields are created.
        override val jobs get() = WorkManager.getInstance(this@MainActivity).getWorkInfosForUniqueWorkFlow(JobWorker.WORK).map { works ->
            val running = works.firstOrNull { it.state == WorkInfo.State.RUNNING }
            val ended = works.lastOrNull { it.state.isFinished }
            JobsStatus(
                running?.let {
                    JobsStatus.Running(it.progress.getString(JobWorker.KEY_LABEL), it.progress.getLong(JobWorker.KEY_DONE, 0), it.progress.getLong(JobWorker.KEY_TOTAL, 0))
                },
                ended?.let {
                    JobsStatus.Ended(it.state == WorkInfo.State.FAILED, it.state == WorkInfo.State.SUCCEEDED, it.outputData.getString(JobWorker.KEY_RESULT).orEmpty())
                },
            )
        }

        override fun log(message: String) { Log.i(TAG, message) }
    }

    /**
     * Copies a picked document into the books folder (the library reads files), then indexes it.
     * A content provider's URI doesn't carry the file name (e.g. `.../document/msf:42`), so the name
     * comes from the provider's display name, and the extension from the content itself.
     */
    private fun importAndIndex(uri: Uri) {
        lifecycleScope.launch {
            val name = displayName(uri)
            val imported = withContext(Dispatchers.IO) {
                val books = RagLibrary.booksDir(this@MainActivity)
                val temp = File.createTempFile("import", null, cacheDir)
                try {
                    contentResolver.openInputStream(uri)?.use { input -> temp.outputStream().use { input.copyTo(it) } }
                    // A source file keeps its name: its extension says the language (the content can't).
                    val format = (if (BookFiles.isSourceFile(name)) BookFormat.CODE else BookFiles.formatOf(temp)) ?: return@withContext null
                    val target = uniqueFile(books, withExtension(name, format))
                    temp.copyTo(target)
                    target
                } finally {
                    temp.delete()
                }
            }
            model.fileImported(name, imported?.name)
        }
    }

    /** The document's name as the provider shows it ("Compose internals.pdf"), or a fallback. */
    private fun displayName(uri: Uri): String =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }?.replace(Regex("[/\\\\:*?\"<>|]"), "_")?.takeIf { it.isNotBlank() } ?: "book"

    /**
     * [name] ending in an extension of its format: "Compose internals" → "Compose internals.pdf",
     * "notes" (text) → "notes.txt". A name that already has one keeps it ("notes.md", "page.htm", "Main.kt").
     */
    private fun withExtension(name: String, format: BookFormat): String {
        val extensions = EXTENSIONS.getValue(format)
        if (format == BookFormat.CODE || extensions.any { name.endsWith(".$it", ignoreCase = true) }) return name
        return "$name.${extensions.first()}"
    }

    /** [name] in [dir], or "name (2).pdf", "name (3).pdf"… if another book already has it. */
    private fun uniqueFile(dir: File, name: String): File {
        val base = name.substringBeforeLast('.')
        val extension = name.substringAfterLast('.')
        return generateSequence(1) { it + 1 }
            .map { n -> File(dir, if (n == 1) name else "$base ($n).$extension") }
            .first { !it.exists() }
    }

    /**
     * Opens [hit]: a PDF or EPUB on this device in the book viewer, at its page; anything else (documents,
     * source files, a book whose file isn't here) in its section's stored text.
     */
    private suspend fun openHit(hit: Hit, citation: String) {
        val file = RagLibrary.fileFor(this, hit.bookId)
        val format = file?.let { withContext(Dispatchers.IO) { BookFiles.formatOf(it) } }
        if (file != null && (format == BookFormat.PDF || format == BookFormat.EPUB)) {
            Log.i(TAG, "opening ${file.name}, ${file.path}, ${file.extension} at $citation")
            BookViewerActivity.open(this, file, hit, citation)
        } else {
            Log.i(TAG, "opening the stored text at $citation")
            TextViewerActivity.open(this, hit, citation)
        }
    }

    private companion object {
        const val TAG = "RagSample"

        /**
         * What the system file picker may offer: books, documents (Markdown, text, HTML, Word) and source
         * files (any text type; JavaScript has its own). A file without an extension, and many source files,
         * are typed application/octet-stream, so it's allowed too; [BookFiles.formatOf] then checks the file.
         */
        val BOOK_TYPES = arrayOf(
            "application/pdf", "application/epub+zip", "text/*", "application/javascript",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/octet-stream",
        )

        /** Extensions an imported file may end in, per format; the first is added when it has none. */
        val EXTENSIONS = mapOf(
            BookFormat.PDF to listOf("pdf"), BookFormat.EPUB to listOf("epub"), BookFormat.DOCX to listOf("docx"),
            BookFormat.HTML to listOf("html", "htm", "xhtml"), BookFormat.TEXT to listOf("txt", "md", "markdown"),
            BookFormat.CODE to emptyList(),
        )
    }
}
