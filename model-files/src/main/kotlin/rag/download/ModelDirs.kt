package rag.download

import rag.catalog.FilesSource
import java.io.File
import java.security.MessageDigest

/** SHA-256 of the bytes of the file at [path], as 64 lowercase hex characters; read in 1 MiB blocks. */
fun sha256Of(path: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    File(path).inputStream().use { input ->
        val buffer = ByteArray(1 shl 20)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/** Where builds live on a device: `<root>/<repository name>/<file path>`, the layout of docs/ANDROID.md §4. Paths are absolute. */
object ModelDirs {
    /** The folder of [build] under [root]: the repository's name, e.g. `<root>/nomic-embed-text-v1.5`. */
    fun dirOf(root: String, build: FilesSource): String = File(root, build.repository.substringAfter('/')).path

    /** Whether every file of [build] is in its folder with the catalog's size (no hashing: quick enough for a UI). */
    fun present(root: String, build: FilesSource): Boolean {
        val dir = dirOf(root, build)
        return build.files.all { File(dir, it.path).let { f -> f.isFile && f.length() == it.bytes } }
    }
}
