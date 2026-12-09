package rag.sample.main

import kotlinx.coroutines.flow.Flow
import rag.catalog.FilesSource
import rag.catalog.FirstRunOffer
import rag.search.Hit

/**
 * What [MainModel] needs from the app and the platform: the library, the model choice, the job queue, pickers and
 * other screens. The activity implements it with Android; tests use fakes.
 */
interface MainPorts {
    /** "Tier large, nomic-embed-text@onnx-int8 ready" and so on. */
    fun describeSetup(): String

    /** Whether a model (or keyword search only) has been chosen. */
    fun hasChosenModel(): Boolean

    /** The first-run offer for this phone and library. */
    suspend fun offer(): FirstRunOffer

    /** Forgets the choice, so the offer shows again. */
    fun forgetChoice()

    /** Queues the download of [storedName] (it becomes the search model when done). */
    fun download(storedName: String)

    /** Opens [build]'s page and the folder picker; the result comes back through [MainModel.importFinished]. */
    fun startImport(build: FilesSource)

    /** Makes an installed build the search model and queues embedding the library with it. */
    fun use(storedName: String)

    fun keywordsOnly()

    /** Queues embedding the library with the chosen model. */
    fun embedLibrary()

    /** Imports [build]'s files from a folder on the device; the problems found, empty when imported and chosen. */
    suspend fun importDir(build: FilesSource, path: String): List<String>

    /** Frees vectors of models no longer needed: their names and how many books' vectors went. */
    suspend fun dropOldModels(): Pair<List<String>, Int>

    /** The books folder's path, for messages. */
    fun booksDir(): String

    /** Whether the books folder holds anything to index. */
    suspend fun hasFilesToIndex(): Boolean

    /** Queues indexing the books folder. */
    fun indexBooks()

    /** Opens the system's document picker; the result comes back through [MainModel.fileImported]. */
    fun pickFile()

    /** Searches: one list for [kind], else the best per kind, by kind name. */
    suspend fun search(query: String, subject: String?, kind: String?, languages: List<String>?): Map<String, List<Hit>>

    /** Opens [hit] in the book or text viewer; [citation] is its title there. */
    suspend fun open(hit: Hit, citation: String)

    /** The job queue: what runs now and how the last job ended, as it changes. */
    val jobs: Flow<JobsStatus>

    /** A line in the app's log (scripts read it). */
    fun log(message: String)
}

/** The job queue as the screen shows it. */
data class JobsStatus(val running: Running?, val ended: Ended?) {
    /** The running job: its label ("Indexing 2 of 5: …"), with progress when its total is known. */
    data class Running(val label: String?, val done: Long, val total: Long)
    /** The last finished job: whether it failed, succeeded (else it was cancelled), and its one-line result. */
    data class Ended(val failed: Boolean, val succeeded: Boolean, val result: String)
}
