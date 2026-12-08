package rag.download

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import rag.catalog.FilesSource
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Where a download stands, reported after every chunk written and once per file found already complete.
 *
 * @param path the file being written ([rag.catalog.ModelFile.path]).
 * @param fileBytes bytes of that file on disk so far (the `.part`, or the whole file when skipped).
 * @param fileTotal that file's size in the catalog.
 * @param doneBytes bytes on disk so far across all of the build's files, counting completed ones in full.
 * @param totalBytes [FilesSource.bytes].
 */
data class DownloadProgress(val path: String, val fileBytes: Long, val fileTotal: Long, val doneBytes: Long, val totalBytes: Long)

/** A download that failed; what is on disk is described by [ModelDownloader.download]'s rules. */
class DownloadException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Downloads a catalog build's files from their pinned URLs ([FilesSource.url]) into a folder, resuming where an earlier
 * attempt stopped and checking each file's size and SHA-256 against the catalog (SPEC §20.1). Knows no model by name,
 * and no platform: folders are absolute paths, progress is a [Flow], stopping is cancelling its collector.
 *
 * @param http fetches URLs; [HttpSources.default] in the app.
 * @param sha256 hashes a file given its path; [sha256Of] by default (tests count calls).
 */
class ModelDownloader(
    private val http: HttpSource = HttpSources.default(),
    private val sha256: (String) -> String = ::sha256Of,
) {
    /**
     * The download of [build] into the folder [dir] (an absolute path), as a cold flow: nothing happens until it is
     * collected, it emits [DownloadProgress] as it goes and completes when every file is in place. Collecting it
     * again after a failure or a cancellation resumes the download. No buffering between the download and its collector
     * (no `flowOn`, no `buffer`): each emit waits for the collector, so a collector that stops after N progress events
     * leaves exactly the bytes of those N events on disk. Blocking file work (hashing, opening, writing, renaming) runs
     * inside `withContext(Dispatchers.IO)`; `emit` is called outside it, as flows require.
     *
     * Rules, for each file `f` of [build].files in order, with `target = File(dir, f.path)` and
     * `part = File(dir, f.path + ".part")` (parent folders are created first):
     * 1. If `target` is a file of exactly `f.bytes` bytes whose `sha256(target.path)` equals `f.sha256`, it is already
     *    downloaded: emit progress once (`fileBytes = f.bytes`) and go on to the next file. If `target` exists
     *    otherwise, delete it.
     * 2. `from` is `part.length()` when `part` exists and is shorter than `f.bytes`; otherwise delete `part` if it
     *    exists, and `from` is 0.
     * 3. `http.get(build.url(f), from) { response -> ... }`. Status 206: append to `part`. Status 200: the server sent
     *    the whole file, so write `part` from the start. Any other status: throw
     *    `DownloadException("HTTP <status> for <f.path>")`, keeping `part`. An [IOException] from `http.get` or from
     *    `response.read` (not a [DownloadException]) is rethrown as `DownloadException("<f.path>: <its message>", it)`,
     *    keeping `part`.
     * 4. Copy the body to `part` with `response.read` into a buffer of [CHUNK] bytes, writing each read in full. After
     *    writing each read, emit progress. Cancellation stops the download at its next read or emit; `part` keeps what
     *    was written (the stream is closed, nothing is deleted).
     * 5. If `part` would grow beyond `f.bytes`, delete it and throw `DownloadException("<f.path>: more than <f.bytes> bytes")`.
     * 6. At the end of the body, if `part.length() != f.bytes`, throw
     *    `DownloadException("<f.path>: <part.length()> of <f.bytes> bytes")`, keeping `part` (a later call resumes it).
     * 7. If `sha256(part.path)` differs from `f.sha256`, delete `part` and throw
     *    `DownloadException("<f.path>: SHA-256 does not match the catalog's")`.
     * 8. Rename `part` to `target` (replacing nothing: rule 1 removed any old `target`); if the rename fails, throw
     *    `DownloadException("<f.path>: could not rename the download")`.
     *
     * Progress: `fileBytes` = bytes of `f` on disk (`part`'s length after the write, or `f.bytes` when skipped),
     * `doneBytes` = the sizes of the files before this one + `fileBytes`, `totalBytes` = [FilesSource.bytes].
     */
    fun download(build: FilesSource, dir: String): Flow<DownloadProgress> = flow {
        val total = build.bytes
        var done = 0L
        for (f in build.files) {
            val target = File(dir, f.path)
            val part = File(dir, f.path + ".part")
            val inPlace = withContext(Dispatchers.IO) {
                part.parentFile?.mkdirs()
                target.isFile && target.length() == f.bytes && sha256(target.path) == f.sha256
            }
            if (inPlace) {
                emit(DownloadProgress(f.path, f.bytes, f.bytes, done + f.bytes, total))
                done += f.bytes
                continue
            }
            val from = withContext(Dispatchers.IO) {
                if (target.exists()) target.delete()
                if (part.isFile && part.length() < f.bytes) part.length() else { part.delete(); 0L }
            }
            var bytes = from
            var overrun = false
            try {
                http.get(build.url(f), from) { response ->
                    val append = when (response.status) {
                        200 -> { bytes = 0; false } // the server sent the whole file: write part from the start
                        206 -> true
                        else -> throw DownloadException("HTTP ${response.status} for ${f.path}")
                    }
                    withContext(Dispatchers.IO) { FileOutputStream(part, append) }.use { out ->
                        val buffer = ByteArray(CHUNK)
                        while (true) {
                            val n = response.read(buffer)
                            if (n < 0) break
                            if (bytes + n > f.bytes) { overrun = true; break }
                            bytes += n
                            withContext(Dispatchers.IO) { out.write(buffer, 0, n) }
                            emit(DownloadProgress(f.path, bytes, f.bytes, done + bytes, total))
                        }
                    }
                }
            } catch (e: DownloadException) {
                throw e
            } catch (e: IOException) {
                throw DownloadException("${f.path}: ${e.message}", e)
            }
            if (overrun) {
                withContext(Dispatchers.IO) { part.delete() }
                throw DownloadException("${f.path}: more than ${f.bytes} bytes")
            }
            val length = withContext(Dispatchers.IO) { part.length() }
            if (length != f.bytes) throw DownloadException("${f.path}: $length of ${f.bytes} bytes")
            val hashed = withContext(Dispatchers.IO) { sha256(part.path) }
            if (hashed != f.sha256) {
                withContext(Dispatchers.IO) { part.delete() }
                throw DownloadException("${f.path}: SHA-256 does not match the catalog's")
            }
            if (!withContext(Dispatchers.IO) { part.renameTo(target) }) throw DownloadException("${f.path}: could not rename the download")
            done += f.bytes
        }
    }

    companion object {
        /** Bytes per read: 64 KiB. */
        const val CHUNK = 64 * 1024
    }
}
