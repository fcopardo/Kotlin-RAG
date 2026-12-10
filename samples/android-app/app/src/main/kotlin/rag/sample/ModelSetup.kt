package rag.sample

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rag.android.ModelChoice
import rag.android.PickedFolder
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
        RagLibrary.withEngine(context) { it.books() }.map { it.language }.filter { it != "zxx" && it != "und" }.toSet()
            .ifEmpty { setOf(Locale.getDefault().language) }

    fun online(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    /** The catalog builds whose files are in the models folder. */
    fun installed(context: Context): Set<String> =
        catalog.builds().filter { ModelDirs.present(RagLibrary.modelsRoot(context).path, it) }.map { it.storedName }.toSet()

    suspend fun offer(context: Context): FirstRunOffer {
        val memory = RagModels.memory(context)
        val languages = languages(context)
        val rec = Recommender(catalog).recommend(memory.totalBytes, memory.lowRam, languages)
        return FirstRun.offer(rec, catalog, installed(context), online(context), ModelCatalog.needsMultilingual(languages))
    }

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
    suspend fun importTree(context: Context, build: FilesSource, tree: Uri): List<String> =
        finish(context, build, PickedFolder(context.contentResolver, tree).import(build, ModelDirs.dirOf(RagLibrary.modelsRoot(context).path, build)))

    /** The same from a folder on the device ([source]; scripts push files there with adb). */
    suspend fun importDir(context: Context, build: FilesSource, source: File): List<String> = withContext(Dispatchers.IO) {
        finish(context, build, ModelImport().import(build, source.path, ModelDirs.dirOf(RagLibrary.modelsRoot(context).path, build)))
    }

    private fun finish(context: Context, build: FilesSource, problems: List<String>): List<String> {
        if (problems.isEmpty()) use(context, build.storedName)
        return problems
    }
}
