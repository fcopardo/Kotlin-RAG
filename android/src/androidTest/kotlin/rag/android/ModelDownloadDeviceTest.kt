package rag.android

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import rag.catalog.DefaultCatalog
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
        val downloader = ModelDownloader()
        val dir = ModelDirs.dirOf(root.path, build)
        try {
            val t0 = SystemClock.elapsedRealtime()
            // Stop once 5 MB are in: the collector stops, the download stops with it and keeps the part.
            val resumedFrom = runBlocking { downloader.download(build, dir).takeWhile { it.doneBytes < 5_000_000 }.lastOrNull()?.doneBytes ?: 0 }
            val last = runBlocking { downloader.download(build, dir).last() }
            val seconds = (SystemClock.elapsedRealtime() - t0) / 1000.0
            assertEquals(build.bytes, last.doneBytes)
            assertTrue(ModelDirs.present(root.path, build))
            assertTrue(RagModels.hasFiles(root, OnnxModels.NOMIC_EMBED_TEXT_INT8))
            val embedder = OnnxModels.NOMIC_EMBED_TEXT_INT8.open(File(dir))
            val v = embedder.embedQuery("where do roses grow")
            embedder.close()
            assertEquals(768, v.size)
            Log.i("RagDownload", "nomic ${build.bytes} bytes in %.1f s (cancelled at $resumedFrom, resumed)".format(seconds))
        } finally {
            root.deleteRecursively()
        }
    }
}
