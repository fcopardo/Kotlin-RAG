package rag.android

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rag.catalog.FilesSource
import rag.download.ModelImport
import java.io.File
import java.io.IOException

/**
 * The bridge from a folder the user picked with the system's picker (a `content://` tree from `OpenDocumentTree`) to
 * the library, which works with absolute paths only (SPEC §20.1). It lists and copies; deciding which file is which
 * and checking them is [ModelImport]'s, which runs anywhere.
 */
class PickedFolder(private val resolver: ContentResolver, private val tree: Uri) {
    /**
     * Every file under the folder, by its path relative to it (`onnx/model.onnx`), down to [maxDepth] folders deep.
     * Throws [IOException] when the folder can't be read (permission gone, provider error).
     */
    fun files(maxDepth: Int = 3): Map<String, Uri> {
        val out = LinkedHashMap<String, Uri>()
        fun walk(documentId: String, prefix: String, depth: Int) {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, documentId)
            val columns = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            )
            val cursor = try {
                resolver.query(children, columns, null, null, null)
            } catch (e: RuntimeException) {
                throw IOException("can't read the picked folder: ${e.message}", e)
            } ?: throw IOException("can't read the picked folder")
            cursor.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0); val name = c.getString(1); val mime = c.getString(2)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (depth < maxDepth) walk(id, "$prefix$name/", depth + 1)
                    } else {
                        out["$prefix$name"] = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                    }
                }
            }
        }
        walk(DocumentsContract.getTreeDocumentId(tree), "", 0)
        return out
    }

    /** Copies the document [from] to the absolute path [to] (folders created), through `<to>.part` then a rename. */
    fun copy(from: Uri, to: String) {
        val target = File(to)
        val part = File("$to.part")
        target.parentFile?.mkdirs()
        val input = resolver.openInputStream(from) ?: throw IOException("can't open $from")
        input.use { i -> part.outputStream().use { o -> i.copyTo(o, 1 shl 20) } }
        target.delete()
        if (!part.renameTo(target)) throw IOException("could not rename $part")
    }

    /**
     * Imports [build] from this folder into [dir] (an absolute path, e.g. `ModelDirs.dirOf(modelsRoot, build)`): the
     * files [ModelImport.plan] matches are copied to `<dir>/<file path>`, then [ModelImport.check] runs on [dir].
     * Returns its problems: empty when every file is in place and matches the catalog. Runs on [Dispatchers.IO].
     */
    suspend fun import(build: FilesSource, dir: String, import: ModelImport = ModelImport()): List<String> = withContext(Dispatchers.IO) {
        val files = try { files() } catch (e: IOException) { return@withContext listOf(e.message ?: "can't read the picked folder") }
        for ((f, relative) in import.plan(build, files.keys)) copy(files.getValue(relative), File(dir, f.path).path)
        import.check(build, dir)
    }
}
