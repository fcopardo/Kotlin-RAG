package rag.download

import rag.catalog.FilesSource
import rag.catalog.ModelFile
import java.io.File

/**
 * Takes a build's files from a folder the user chose (a [rag.catalog.Delivery.USER_SUPPLIED] build such as
 * embeddinggemma) and puts them where the provider looks, after checking them against the catalog (SPEC §20.1).
 * Folders are absolute paths. A platform whose picker gives no path (Android's) copies the files [plan] names into the
 * build's folder, then calls [check] on it.
 *
 * @param sha256 hashes a file given its path; [sha256Of] by default.
 */
class ModelImport(private val sha256: (String) -> String = ::sha256Of) {
    /**
     * Which of the [available] files (paths relative to the chosen folder, `/`-separated) is each file of [build], in
     * [build].files order; a file with no match is left out. For each `f`:
     * 1. `f.path` itself, when available (the repository's layout).
     * 2. Otherwise, when no other file of [build] has the same last path segment, a file of that name at the top of the
     *    folder (files saved flat from a browser).
     */
    fun plan(build: FilesSource, available: Set<String>): Map<ModelFile, String> = build.files.mapNotNull { f ->
        val name = f.path.substringAfterLast('/')
        val shared = build.files.count { it.path.substringAfterLast('/') == name } > 1
        when {
            f.path in available -> f to f.path
            !shared && name in available -> f to name
            else -> null
        }
    }.toMap()

    /** Where [source] holds file [f] of [build] ([plan] over what is on disk), or null. */
    fun locate(build: FilesSource, source: String, f: ModelFile): String? {
        val candidates = setOf(f.path, f.path.substringAfterLast('/')).filter { File(source, it).isFile }.toSet()
        return plan(build, candidates)[f]?.let { File(source, it).path }
    }

    /**
     * What is wrong with [source] for [build], one line per file in [build].files order; empty when every file is
     * right. Per file `f`, with `found = locate(build, source, f)`, the first that applies:
     * 1. `found` is null: `missing <f.path>`
     * 2. its length != `f.bytes`: `<f.path>: <length> bytes, expected <f.bytes>`
     * 3. `sha256(found) != f.sha256`: `<f.path>: SHA-256 does not match the catalog's`
     * Files are hashed only when their size is right.
     */
    fun check(build: FilesSource, source: String): List<String> = build.files.mapNotNull { f ->
        val found = locate(build, source, f)
        val length = found?.let { File(it).length() }
        when {
            found == null -> "missing ${f.path}"
            length != f.bytes -> "${f.path}: $length bytes, expected ${f.bytes}"
            sha256(found) != f.sha256 -> "${f.path}: SHA-256 does not match the catalog's"
            else -> null
        }
    }

    /**
     * Copies [build]'s files from [source] into [dir] when [check] finds nothing wrong, and returns [check]'s problems
     * (empty on success, in which case every file is at `<dir>/<f.path>`). With problems nothing is copied.
     * Each file is copied to `<dir>/<f.path>.part` (parent folders created) and then renamed to `<dir>/<f.path>`,
     * replacing an existing file. When the located file IS `<dir>/<f.path>` (same canonical path, e.g. importing from
     * [dir] itself) it is left as is. Files are not hashed again after copying.
     */
    fun import(build: FilesSource, source: String, dir: String): List<String> {
        val problems = check(build, source)
        if (problems.isNotEmpty()) return problems
        for (f in build.files) {
            val found = File(locate(build, source, f)!!)
            val target = File(dir, f.path)
            if (found.canonicalPath == target.canonicalPath) continue
            val part = File(dir, f.path + ".part")
            part.parentFile.mkdirs()
            found.copyTo(part, overwrite = true)
            if (target.exists()) target.delete()
            check(part.renameTo(target)) { "could not rename ${part.path}" }
        }
        return emptyList()
    }
}
