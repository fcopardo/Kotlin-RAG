package rag.sample

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rag.android.ModelChoice
import rag.android.RagModels
import rag.catalog.DefaultCatalog
import rag.catalog.FilesSource
import rag.catalog.FirstRun
import rag.catalog.FirstRunOffer
import rag.catalog.ModelCatalog
import rag.catalog.ModelOption
import rag.catalog.Recommender
import rag.download.ModelDirs
import rag.download.ModelImport
import rag.embed.OnnxModels
import java.io.File
import java.util.Locale

/** The first-run model choice in the sample (SPEC §20.1): the offer, importing, and labels. */
object ModelSetup {
    private val catalog get() = DefaultCatalog.CATALOG

    /** The documents' languages (ISO 639, code and undetermined left out), or the phone's language without books. */
    suspend fun languages(context: Context): Set<String> =
        RagLibrary.engine(context).books().map { it.language }.filter { it != "zxx" && it != "und" }.toSet()
            .ifEmpty { setOf(Locale.getDefault().language) }

    fun online(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    /** The catalog builds whose files are in the models folder. */
    fun installed(context: Context): Set<String> =
        catalog.builds().filter { ModelDirs.present(RagLibrary.modelsRoot(context), it) }.map { it.storedName }.toSet()

    suspend fun offer(context: Context): FirstRunOffer {
        val memory = RagModels.memory(context)
        val languages = languages(context)
        val rec = Recommender(catalog).recommend(memory.totalBytes, memory.lowRam, languages)
        return FirstRun.offer(rec, catalog, installed(context), online(context), ModelCatalog.needsMultilingual(languages))
    }

    fun label(option: ModelOption): String = when (option) {
        is ModelOption.Download -> "Download ${about(option.build)}, ${mb(option.build)} MB"
        is ModelOption.Import -> "Use ${about(option.build)}: you download it"
        is ModelOption.UseInstalled -> "Use ${about(option.build)}, already on this phone"
        ModelOption.KeywordsOnly -> "Keyword search only, no model"
    }

    /** One line for the log and scripts: `download snowflake-arctic-embed2@onnx-int8` and so on. */
    fun key(option: ModelOption): String = when (option) {
        is ModelOption.Download -> "download ${option.build.storedName}"
        is ModelOption.Import -> "import ${option.build.storedName}"
        is ModelOption.UseInstalled -> "use ${option.build.storedName}"
        ModelOption.KeywordsOnly -> "keywords"
    }

    /** The license line under an option: its name and terms. */
    fun license(build: FilesSource): String = catalog.modelOf(build).license.let { "${it.id} license: ${it.termsUrl}" }

    private fun about(build: FilesSource): String {
        val m = catalog.modelOf(build)
        return "${m.name} (${if (m.multilingual) "Spanish, English and more" else "English"})"
    }

    private fun mb(build: FilesSource) = (build.bytes + 500_000) / 1_000_000

    /** Makes [storedName]'s build the search model. */
    fun use(context: Context, storedName: String) {
        ModelChoice.choose(context, OnnxModels.ALL.first { it.storedName == storedName })
        RagLibrary.reset()
    }

    fun keywordsOnly(context: Context) {
        ModelChoice.chooseKeywordsOnly(context)
        RagLibrary.reset()
    }

    /**
     * Copies [build]'s files from the folder the user picked ([tree], the system's folder picker) into the model's
     * folder, found in the repository's layout or saved flat, then checks them against the catalog. Empty: imported
     * and chosen. Otherwise what is missing or wrong (nothing is chosen).
     */
    suspend fun importTree(context: Context, build: FilesSource, tree: Uri): List<String> = withContext(Dispatchers.IO) {
        val root = DocumentFile.fromTreeUri(context, tree) ?: return@withContext listOf("can't read that folder")
        val dir = ModelDirs.dirOf(RagLibrary.modelsRoot(context), build)
        for (f in build.files) {
            val name = f.path.substringAfterLast('/')
            val unique = build.files.count { it.path.substringAfterLast('/') == name } == 1
            val doc = find(root, f.path) ?: if (unique) root.findFile(name) else null
            if (doc == null || !doc.isFile) continue
            val target = File(dir, f.path).apply { parentFile!!.mkdirs() }
            val part = File(target.path + ".part")
            context.contentResolver.openInputStream(doc.uri)!!.use { input -> part.outputStream().use { input.copyTo(it, 1 shl 20) } }
            target.delete()
            part.renameTo(target)
        }
        finish(context, build, ModelImport().check(build, dir))
    }

    /** The same from a folder on the device ([source]; scripts push files there with adb). */
    suspend fun importDir(context: Context, build: FilesSource, source: File): List<String> = withContext(Dispatchers.IO) {
        finish(context, build, ModelImport().import(build, source, ModelDirs.dirOf(RagLibrary.modelsRoot(context), build)))
    }

    private fun finish(context: Context, build: FilesSource, problems: List<String>): List<String> {
        if (problems.isEmpty()) use(context, build.storedName)
        return problems
    }

    private fun find(root: DocumentFile, path: String): DocumentFile? =
        path.split('/').fold(root as DocumentFile?) { d, segment -> d?.findFile(segment) }
}
