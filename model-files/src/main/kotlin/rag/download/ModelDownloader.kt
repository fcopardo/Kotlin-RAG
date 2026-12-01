package rag.download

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

/** How a download ended when it didn't fail. */
enum class DownloadResult { DONE, CANCELLED }

/** A download that failed; what is on disk is described by [ModelDownloader.download]'s rules. */
class DownloadException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Downloads a catalog build's files from their pinned URLs ([FilesSource.url]) into a folder, resuming where an earlier
 * attempt stopped and checking each file's size and SHA-256 against the catalog (SPEC §20.1). Knows no model by name.
 *
 * @param http fetches URLs; [JdkHttpSource] in the app.
 * @param sha256 hashes a file; [sha256Of] by default (tests count calls).
 */
class ModelDownloader(
    private val http: HttpSource,
    private val sha256: (File) -> String = ::sha256Of,
) {
    /**
     * Rules, for each file `f` of [build].files in order, with `target = File(dir, f.path)` and
     * `part = File(dir, f.path + ".part")` (parent folders are created first):
     * 1. If `target` is a file of exactly `f.bytes` bytes whose `sha256(target)` equals `f.sha256`, it is already
     *    downloaded: report progress once (`fileBytes = f.bytes`) and go on to the next file. If `target` exists
     *    otherwise, delete it.
     * 2. `from` is `part.length()` when `part` exists and is shorter than `f.bytes`; otherwise delete `part` if it
     *    exists, and `from` is 0.
     * 3. `http.get(build.url(f), from)`, closed when done with (`use`). Status 206: append to `part`. Status 200: the
     *    server sent the whole file, so write `part` from the start (`from` becomes 0). Any other status: throw
     *    `DownloadException("HTTP <status> for <f.path>")`, keeping `part`. An [IOException] from `http.get` or while
     *    reading the body is rethrown as `DownloadException("<f.path>: <its message>", it)`, keeping `part`.
     * 4. Copy the body to `part` in chunks of up to [CHUNK] bytes. Before reading each chunk, if [cancelled] returns
     *    true, stop and return [DownloadResult.CANCELLED], keeping `part`. After writing each chunk, report progress.
     * 5. If `part` would grow beyond `f.bytes`, delete it and throw `DownloadException("<f.path>: more than <f.bytes> bytes")`.
     * 6. At the end of the body, if `part.length() != f.bytes`, throw
     *    `DownloadException("<f.path>: <part.length()> of <f.bytes> bytes")`, keeping `part` (a later call resumes it).
     * 7. If `sha256(part)` differs from `f.sha256`, delete `part` and throw `DownloadException("<f.path>: SHA-256 does not match the catalog's")`.
     * 8. Rename `part` to `target` (replacing nothing: rule 1 removed any old `target`); if the rename fails, throw
     *    `DownloadException("<f.path>: could not rename the download")`.
     *
     * Returns [DownloadResult.DONE] when every file is in place. Progress `doneBytes` = the sizes of the files before
     * this one + this file's `fileBytes`.
     */
    fun download(
        build: FilesSource,
        dir: File,
        progress: (DownloadProgress) -> Unit = {},
        cancelled: () -> Boolean = { false },
    ): DownloadResult {
        var before = 0L
        for (f in build.files) {
            val target = File(dir, f.path)
            val part = File(dir, f.path + ".part")
            target.parentFile.mkdirs()

            // Rule 1: If target is complete and valid, skip it
            if (target.isFile && target.length() == f.bytes && sha256(target) == f.sha256) {
                progress(DownloadProgress(f.path, f.bytes, f.bytes, before + f.bytes, build.bytes))
                before += f.bytes
                continue
            }
            if (target.exists()) target.delete()

            // Rule 2: Determine resume offset from .part file
            var from = if (part.isFile && part.length() < f.bytes) part.length()
            else { if (part.exists()) part.delete(); 0L }

            // Rule 3: Fetch from HTTP
            val response = try { http.get(build.url(f), from) } catch (e: IOException) {
                throw DownloadException("${f.path}: ${e.message}", e)
            }
            response.use { r ->
                when (r.status) {
                    206 -> {}
                    200 -> from = 0L
                    else -> throw DownloadException("HTTP ${r.status} for ${f.path}")
                }

                // Rule 4-5: Copy body to part, check cancellation and size
                FileOutputStream(part, from > 0).use { out ->
                    var written = from
                    val buffer = ByteArray(CHUNK)
                    while (true) {
                        if (cancelled()) return DownloadResult.CANCELLED
                        val n = try { r.body.read(buffer) } catch (e: IOException) {
                            throw DownloadException("${f.path}: ${e.message}", e)
                        }
                        if (n < 0) break
                        if (written + n > f.bytes) {
                            out.close()
                            part.delete()
                            throw DownloadException("${f.path}: more than ${f.bytes} bytes")
                        }
                        out.write(buffer, 0, n)
                        written += n
                        progress(DownloadProgress(f.path, written, f.bytes, before + written, build.bytes))
                    }
                }
            }

            // Rule 6: Check final size
            if (part.length() != f.bytes) {
                throw DownloadException("${f.path}: ${part.length()} of ${f.bytes} bytes")
            }
            // Rule 7: Check SHA-256
            if (sha256(part) != f.sha256) {
                part.delete()
                throw DownloadException("${f.path}: SHA-256 does not match the catalog's")
            }
            // Rule 8: Rename part to target
            if (!part.renameTo(target)) {
                throw DownloadException("${f.path}: could not rename the download")
            }
            before += f.bytes
        }
        return DownloadResult.DONE
    }

    companion object {
        /** Bytes per read and write: 64 KiB. */
        const val CHUNK = 64 * 1024
    }
}
