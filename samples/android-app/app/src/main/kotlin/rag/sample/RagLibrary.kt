package rag.sample

import android.content.Context
import rag.android.ChosenModelPolicy
import rag.android.DeviceTier
import rag.android.FixedModelProvider
import rag.android.ModelChoice
import rag.android.ModelPolicies
import rag.android.RagEngine
import rag.android.RagModels
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rag.embed.OnnxModel
import rag.index.Indexer
import rag.platform.jvm.sha256
import rag.sentencepiece.SentencePiece
import java.io.File

/**
 * One [RagEngine] per process, shared by the UI and the indexing worker: the engine runs one call
 * at a time over a single SQLite connection.
 *
 * Files live in the app's external files dir so they can be pushed with adb while developing:
 * - `models/<repository name>/` holds the models, downloaded or imported at first run (SPEC §20.1);
 * - `books/` holds books to index.
 * The database is private, in `filesDir`.
 */
object RagLibrary {
    /** The engine, leased: a reset retires it, and it closes when its last search or job is done (Phase 15). */
    private val engines = Retiring<RagEngine>()

    /** This phone's tier: the large model with about 6 GB of RAM or more, the small one below. */
    fun tier(context: Context): DeviceTier = RagModels.tier(RagModels.memory(context))

    /** Where models live: `models/<repository name>/` in the app's external files (downloads, imports, adb pushes). */
    fun modelsRoot(context: Context): File = File(context.getExternalFilesDir(null), "models")

    /**
     * The model the engine uses (SPEC §20.1): the one chosen at first run; none for keyword search only; before any
     * choice, the tier's default as before.
     */
    fun model(context: Context): OnnxModel? = when (val c = ModelChoice.get(context)) {
        is ModelChoice.Choice.Model -> c.build
        ModelChoice.Choice.KeywordsOnly -> null
        null -> RagModels.model(tier(context))
    }

    fun modelDir(context: Context): File? = model(context)?.let { File(modelsRoot(context), it.directoryName) }

    fun hasModel(context: Context): Boolean = model(context)?.let { RagModels.hasFiles(modelsRoot(context), it) } ?: false

    /**
     * After the model choice changed: the next use gets an engine with the new choice, while searches and jobs already
     * running finish on the old one, which closes when they are done.
     */
    fun reset() = engines.retire()

    fun booksDir(context: Context): File = File(context.getExternalFilesDir(null), "books").apply { mkdirs() }

    /** Book file by content hash: the database knows each book's SHA-256, not where the file is. */
    private val filesByHash = HashMap<String, File>()

    /** The file of book [bookId] in the books folder, or null if it isn't on this device. */
    suspend fun fileFor(context: Context, bookId: Long): File? {
        val sha = withEngine(context) { it.books() }.firstOrNull { it.id == bookId }?.fileSha256 ?: return null
        filesByHash[sha]?.takeIf { it.isFile }?.let { return it }
        return withContext(Dispatchers.IO) {
            booksDir(context).listFiles().orEmpty().filter { it.isFile && it !in filesByHash.values }.forEach { f ->
                filesByHash[Indexer.sha256(f)] = f
            }
            filesByHash[sha]
        }
    }

    /** Runs [block] with the engine; it stays open until [block] returns, even if the model choice changes meanwhile. */
    suspend fun <R> withEngine(context: Context, block: suspend (RagEngine) -> R): R =
        engines.use({ create(context.applicationContext) }, block)

    private fun create(context: Context): RagEngine {
        // SentencePiece builds (snowflake-arctic-embed2, embeddinggemma) need the tokenizer plugin (SPEC §20.1).
        SentencePiece.install()
        // The policy uses the model chosen at first run; the provider opens it from models/<name>/ when its files are
        // there, on first use (so indexing reads each book before the model takes memory). Without the files, or
        // with keyword search chosen, the app still works by keywords.
        val choice = ModelChoice.get(context)
        val provider = if (choice == ModelChoice.Choice.KeywordsOnly) FixedModelProvider(null) else RagModels.provider(context, modelsRoot(context))
        val policy = ChosenModelPolicy((choice as? ModelChoice.Choice.Model)?.build, ModelPolicies.current)
        // Queries are taken to be in the phone's language unless the search says otherwise (SPEC §19.4).
        return RagEngine(context, File(context.filesDir, "library.db"), policy, provider, defaultLanguage = java.util.Locale.getDefault().language.takeIf { it.length in 2..3 })
    }
}
