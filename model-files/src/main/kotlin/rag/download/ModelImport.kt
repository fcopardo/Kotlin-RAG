package rag.download

import rag.catalog.FilesSource
import java.io.File

/**
 * Takes a build's files from a folder the user chose (a [rag.catalog.Delivery.USER_SUPPLIED] build such as
 * embeddinggemma) and puts them where the provider looks, after checking them against the catalog (SPEC §20.1).
 *
 * @param sha256 hashes a file; [sha256Of] by default.
 */
class ModelImport(private val sha256: (File) -> String = ::sha256Of) {
    /**
     * Where [source] holds file `f` of [build], or null:
     * 1. `File(source, f.path)` when it is a file.
     * 2. Otherwise, when no other file of [build] has the same last path segment (`f.path.substringAfterLast('/')`),
     *    `File(source, <that last segment>)` when it is a file (files saved flat from a browser).
     * 3. Otherwise null.
     */
    fun locate(build: FilesSource, source: File, f: rag.catalog.ModelFile): File? {
        File(source, f.path).takeIf { it.isFile }?.let { return it }
        val name = f.path.substringAfterLast('/')
        val shared = build.files.count { it.path.substringAfterLast('/') == name } > 1
        return if (shared) null else File(source, name).takeIf { it.isFile }
    }

    /**
     * What is wrong with [source] for [build], one line per file in [build].files order; empty when every file is
     * right. Per file `f`, with `found = locate(build, source, f)`, the first that applies:
     * 1. `found` is null: `missing <f.path>`
     * 2. `found.length() != f.bytes`: `<f.path>: <found.length()> bytes, expected <f.bytes>`
     * 3. `sha256(found) != f.sha256`: `<f.path>: SHA-256 does not match the catalog's`
     * Files are hashed only when their size is right.
     */
    fun check(build: FilesSource, source: File): List<String> = build.files.mapNotNull { f ->
        val found = locate(build, source, f)
        when {
            found == null -> "missing ${f.path}"
            found.length() != f.bytes -> "${f.path}: ${found.length()} bytes, expected ${f.bytes}"
            sha256(found) != f.sha256 -> "${f.path}: SHA-256 does not match the catalog's"
            else -> null
        }
    }

    /**
     * Copies [build]'s files from [source] into [dir] when [check] finds nothing wrong, and returns [check]'s problems
     * (empty on success, in which case every file is at `File(dir, f.path)`). With problems nothing is copied.
     * Each file is copied to `File(dir, f.path + ".part")` (parent folders created) and then renamed to
     * `File(dir, f.path)`, replacing an existing file. When the located file IS `File(dir, f.path)` (same
     * `canonicalPath`, e.g. importing from [dir] itself) it is left as is. Files are not hashed again after copying.
     */
    fun import(build: FilesSource, source: File, dir: File): List<String> {
        val problems = check(build, source)
        if (problems.isNotEmpty()) return problems
        for (f in build.files) {
            val found = locate(build, source, f)!!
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
