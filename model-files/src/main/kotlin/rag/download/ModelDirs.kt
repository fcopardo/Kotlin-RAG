package rag.download

import rag.catalog.FilesSource
import java.io.File
import java.security.MessageDigest

/** SHA-256 of a file's bytes, as 64 lowercase hex characters; read in 1 MiB blocks. */
fun sha256Of(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(1 shl 20)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/** Where builds live on a device: `<root>/<repository name>/<file path>`, the layout of docs/ANDROID.md §4. */
object ModelDirs {
    /** The folder of [build] under [root]: the repository's name, e.g. `models/nomic-embed-text-v1.5`. */
    fun dirOf(root: File, build: FilesSource): File = File(root, build.repository.substringAfter('/'))

    /** Whether every file of [build] is in its folder with the catalog's size (no hashing: quick enough for a UI). */
    fun present(root: File, build: FilesSource): Boolean {
        val dir = dirOf(root, build)
        return build.files.all { File(dir, it.path).let { f -> f.isFile && f.length() == it.bytes } }
    }
}
