package rag.sample

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rag.android.ModelChoice
import rag.catalog.DefaultCatalog
import rag.download.DownloadException
import rag.download.DownloadResult
import rag.download.JdkHttpSource
import rag.download.ModelDirs
import rag.download.ModelDownloader
import rag.embed.OnnxModels

/**
 * Downloads a catalog build the app may download (SPEC §20.1) into `models/<repository name>/`, resuming a broken
 * download and checking every file's SHA-256, then makes it the chosen model. Runs only on a network; retried
 * (resuming) when the connection drops.
 */
class ModelDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val name = inputData.getString(KEY_MODEL) ?: return@withContext Result.failure()
        val build = DefaultCatalog.CATALOG.build(name) ?: return@withContext Result.failure()
        val onnx = OnnxModels.ALL.first { it.storedName == name }
        var lastPercent = -1
        try {
            val result = ModelDownloader(JdkHttpSource()).download(
                build, ModelDirs.dirOf(RagLibrary.modelsRoot(applicationContext), build),
                progress = { p ->
                    val percent = (p.doneBytes * 100 / p.totalBytes).toInt()
                    if (percent != lastPercent) {
                        lastPercent = percent
                        setProgressAsync(workDataOf(KEY_DONE to p.doneBytes, KEY_TOTAL to p.totalBytes))
                        if (percent % 10 == 0) Log.i(TAG, "Downloading $name: $percent%")
                    }
                },
                cancelled = { isStopped },
            )
            if (result == DownloadResult.CANCELLED) return@withContext Result.retry()
            ModelChoice.choose(applicationContext, onnx)
            RagLibrary.reset()
            Log.i(TAG, "Downloaded $name (${build.bytes} bytes); it is the search model now")
            Result.success()
        } catch (e: DownloadException) {
            Log.i(TAG, "Download of $name failed: ${e.message}")
            if (runAttemptCount < 3) Result.retry() else Result.failure(workDataOf(KEY_ERROR to e.message))
        }
    }

    companion object {
        const val TAG = "RagSample"
        const val WORK = "model-download"
        const val KEY_MODEL = "model"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_ERROR = "error"

        fun enqueue(context: Context, storedName: String) {
            val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
                .setInputData(workDataOf(KEY_MODEL to storedName))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .addTag(WORK)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, request)
        }
    }
}
