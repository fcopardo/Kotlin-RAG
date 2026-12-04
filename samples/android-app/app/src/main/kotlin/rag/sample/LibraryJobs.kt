package rag.sample

import rag.RagException
import rag.android.RagEngine
import rag.catalog.FilesSource
import rag.download.DownloadResult
import rag.download.JdkHttpSource
import rag.download.ModelDirs
import rag.download.ModelDownloader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Where a job stands, for a progress bar or a log line. */
data class JobStep(val label: String, val done: Long, val total: Long)

/**
 * The sample's long tasks as plain suspend functions (SPEC §20.1): they run in any coroutine, in a test, or in
 * [JobWorker], which only launches them and looks at the result. No Android API here: the engine and files are passed in.
 * Each is resumable: run it again after a stop and it goes on where it was.
 */
object LibraryJobs {
    /** Indexes [files] one at a time (books already indexed are finished, not redone). A one-line summary. */
    suspend fun indexFiles(engine: RagEngine, files: List<File>, step: (JobStep) -> Unit): String {
        var indexed = 0
        var already = 0
        val failed = ArrayList<String>()
        files.forEachIndexed { i, file ->
            val label = "Indexing ${i + 1} of ${files.size}: ${file.name}"
            step(JobStep(label, 0, 0))
            try {
                val result = engine.index(file) { done, total -> step(JobStep(label, done.toLong(), total.toLong())) }
                if (result.skipped) {
                    already++
                    if (engine.books().first { it.id == result.bookId }.embedStatus != "complete") {
                        engine.embed(result.bookId) { done, total -> step(JobStep(label, done.toLong(), total.toLong())) }
                    }
                } else {
                    indexed++
                }
            } catch (e: RagException) {
                failed += "${file.name}: ${e.message}"
            } catch (e: IllegalArgumentException) {
                failed += "${file.name}: ${e.message}"
            }
        }
        return "$indexed indexed, $already already indexed, ${failed.size} failed" + failed.joinToString("") { "; $it" }
    }

    /** Embeds the whole library with the chosen model ([RagEngine.embedLibrary]). A one-line summary. */
    suspend fun embedLibrary(engine: RagEngine, step: (JobStep) -> Unit): String {
        val result = engine.embedLibrary { p ->
            step(JobStep("Embedding book ${p.bookIndex} of ${p.bookCount} with the new model", p.done.toLong(), p.total.toLong()))
        }
        return "${result.embedded.size} embedded, ${result.upToDate.size} up to date, ${result.failed.size} failed" +
            result.failed.entries.joinToString("") { (id, why) -> "; book $id: $why" }
    }

    /** Downloads [build] into its folder under [modelsRoot], checked against the catalog. True when complete. */
    suspend fun download(build: FilesSource, modelsRoot: File, isStopped: () -> Boolean, step: (JobStep) -> Unit): Boolean {
        val label = "Downloading ${build.storedName}"
        val result = withContext(Dispatchers.IO) {
            ModelDownloader(JdkHttpSource()).download(
                build, ModelDirs.dirOf(modelsRoot, build),
                progress = { p -> step(JobStep(label, p.doneBytes, p.totalBytes)) },
                cancelled = isStopped,
            )
        }
        return result == DownloadResult.DONE
    }
}
