package rag.sample

import android.content.Context
import androidx.work.Data
import androidx.work.workDataOf
import rag.catalog.DefaultCatalog

/** A job: context, input, progress; returns a one-line summary. Stopping it is cancelling its coroutine. */
typealias LibraryJob = suspend (Context, Data, (JobStep) -> Unit) -> String

/**
 * The jobs [JobWorker] can run, by name: each turns the worker's input into a call of a plain [LibraryJobs] function.
 * The worker knows nothing more than the name and the result.
 */
object Jobs {
    const val INDEX_BOOKS = "index-books"
    const val EMBED_LIBRARY = "embed-library"
    const val DOWNLOAD_MODEL = "download-model"
    const val KEY_MODEL = "model"

    fun named(name: String): LibraryJob? = when (name) {
        INDEX_BOOKS -> { context, _, step ->
            RagLibrary.withEngine(context) { LibraryJobs.indexFiles(it, BookFiles.inFolder(RagLibrary.booksDir(context)), step) }
        }
        EMBED_LIBRARY -> { context, _, step -> RagLibrary.withEngine(context) { LibraryJobs.embedLibrary(it, step) } }
        DOWNLOAD_MODEL -> { context, data, step ->
            val name = requireNotNull(data.getString(KEY_MODEL)) { "no model to download" }
            val build = requireNotNull(DefaultCatalog.CATALOG.build(name)) { "unknown model $name" }
            LibraryJobs.download(build, RagLibrary.modelsRoot(context).path, step)
            // The new model searches once the library has its vectors: embed it next, in the same queue.
            ModelSetup.use(context, name)
            JobWorker.enqueue(context, EMBED_LIBRARY)
            "downloaded $name (${build.bytes} bytes); it is the search model now"
        }
        else -> null
    }

    fun indexBooks(context: Context) = JobWorker.enqueue(context, INDEX_BOOKS)
    fun embedLibrary(context: Context) = JobWorker.enqueue(context, EMBED_LIBRARY)
    fun download(context: Context, storedName: String) = JobWorker.enqueue(context, DOWNLOAD_MODEL, workDataOf(KEY_MODEL to storedName))
}
