package rag.android

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import rag.catalog.DefaultCatalog
import rag.download.DownloadResult
import rag.download.JdkHttpSource
import rag.download.ModelDirs
import rag.download.ModelDownloader
import rag.embed.OnnxModels
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase 12 step 3: downloads nomic-embed-text (138 MB, Apache) from its pinned source onto the phone, cancelling once
 * and resuming, then opens it and embeds a query. Downloads, so it runs only with `-e ragDownload 1`.
 */
@RunWith(AndroidJUnit4::class)
class ModelDownloadDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun downloadResumeAndOpen() {
        assumeTrue("ragDownload not set", InstrumentationRegistry.getArguments().getString("ragDownload") == "1")
        val build = DefaultCatalog.NOMIC_EMBED_TEXT_INT8
        val root = File(context.cacheDir, "models-download-test").apply { deleteRecursively() }
        val downloader = ModelDownloader(JdkHttpSource())
        try {
            val t0 = SystemClock.elapsedRealtime()
            var last = 0L
            val first = downloader.download(build, ModelDirs.dirOf(root, build), progress = { last = it.doneBytes }, cancelled = { last >= 5_000_000 })
            assertEquals(DownloadResult.CANCELLED, first)
            val resumedFrom = last
            val second = downloader.download(build, ModelDirs.dirOf(root, build), progress = { last = it.doneBytes })
            val seconds = (SystemClock.elapsedRealtime() - t0) / 1000.0
            assertEquals(DownloadResult.DONE, second)
            assertEquals(build.bytes, last)
            assertTrue(ModelDirs.present(root, build))
            assertTrue(RagModels.hasFiles(root, OnnxModels.NOMIC_EMBED_TEXT_INT8))
            val embedder = OnnxModels.NOMIC_EMBED_TEXT_INT8.open(ModelDirs.dirOf(root, build))
            val v = embedder.embedQuery("where do roses grow")
            embedder.close()
            assertEquals(768, v.size)
            Log.i("RagDownload", "nomic ${build.bytes} bytes in %.1f s (cancelled at $resumedFrom, resumed)".format(seconds))
        } finally {
            root.deleteRecursively()
        }
    }
}
