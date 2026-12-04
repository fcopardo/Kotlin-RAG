package rag.sample

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException

/**
 * Runs one named job of [Jobs] in the foreground, so it survives the app going to the background and has no 10-minute
 * limit (indexing one book with embeddinggemma takes 13 minutes on a Pixel 8a). It knows nothing about the job beyond
 * its result and its progress (SPEC §20.1). Jobs run one after another in the unique work [WORK].
 *
 * Android 12+ refuses a foreground service to an app in the background, which is where WorkManager may start or
 * restart a job. Then the job runs as ordinary work: if the system stops it (after 10 minutes), WorkManager runs it
 * again later, and the job goes on where it stopped (every [LibraryJobs] function is resumable).
 */
class JobWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val name = inputData.getString(KEY_JOB) ?: return Result.failure()
        val job = Jobs.named(name) ?: return Result.failure(workDataOf(KEY_RESULT to "unknown job $name"))
        val foreground = try {
            setForeground(foregroundInfo(name, null))
            true
        } catch (e: IllegalStateException) { // ForegroundServiceStartNotAllowedException
            Log.i(TAG, "$name runs as ordinary work (the app is in the background): ${e.message}")
            false
        }
        val t0 = SystemClock.elapsedRealtime()
        var last = ""  // label and whole percent last shown: one update per label change or percent
        return try {
            val summary = job(applicationContext, inputData, { isStopped }) { step ->
                val shown = step.label + "|" + (if (step.total > 0) step.done * 100 / step.total else step.done)
                if (shown != last) {
                    last = shown
                    setProgressAsync(workDataOf(KEY_LABEL to step.label, KEY_DONE to step.done, KEY_TOTAL to step.total))
                    if (foreground) setForegroundAsync(foregroundInfo(name, step))
                    Log.i(TAG, "$name: ${step.label} ${step.done} / ${step.total} at %.1f s".format((SystemClock.elapsedRealtime() - t0) / 1000.0))
                }
            }
            Log.i(TAG, "$name done in %.1f s: $summary".format((SystemClock.elapsedRealtime() - t0) / 1000.0))
            Result.success(workDataOf(KEY_RESULT to summary))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "$name failed: ${e.message}")
            Result.failure(workDataOf(KEY_RESULT to (e.message ?: e.javaClass.simpleName)))
        }
    }

    private fun foregroundInfo(name: String, step: JobStep?): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Library work", NotificationManager.IMPORTANCE_LOW))
        }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(step?.label ?: name)
            .setOngoing(true)
            .apply { if (step != null && step.total > 0) setProgress(1000, (step.done * 1000 / step.total).toInt(), false) }
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTIFICATION, notification)
    }

    companion object {
        const val TAG = "RagJob"
        const val WORK = "library"
        const val KEY_JOB = "job"
        const val KEY_LABEL = "label"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_RESULT = "result"
        private const val CHANNEL = "library"
        private const val NOTIFICATION = 1

        /** Queues [job] after the jobs already queued (index, then embed, then the next download...). */
        fun enqueue(context: Context, job: String, args: Data = Data.EMPTY) {
            val request = OneTimeWorkRequestBuilder<JobWorker>()
                .setInputData(Data.Builder().putAll(args).putString(KEY_JOB, job).build())
                .addTag(WORK)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}
