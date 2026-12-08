package rag.android

import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import rag.embed.OnnxModels
import rag.sentencepiece.SentencePiece
import java.io.File

/**
 * Phase 12 step 6 diagnosis: indexing one book through [RagEngine.index] directly, in the foreground, no WorkManager
 * (`-e ragModel <stored name> -e ragModelsDir <dir> -e ragBook <file>`). Logs the time of every embedding batch, so a
 * slow app run can be told apart from a slow engine. `-e ragStopAfter <paragraphs>` stops once that many are embedded,
 * to compare with the same paragraphs of a run through the app's job runner.
 */
@RunWith(AndroidJUnit4::class)
class EngineIndexSpeedDeviceTest {
    @Test
    fun indexOneBook(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val name = args.getString("ragModel"); val root = args.getString("ragModelsDir"); val book = args.getString("ragBook")
        assumeTrue("ragModel, ragModelsDir and ragBook not set", name != null && root != null && book != null)
        SentencePiece.install()
        val build = OnnxModels.ALL.single { it.storedName == name }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = File(context.cacheDir, "speed-${System.nanoTime()}.db")
        val engine = RagEngine(context, db, ChosenModelPolicy(build), RagModels.provider(context, File(root!!)))
        val stopAfter = args.getString("ragStopAfter")?.toInt() ?: Int.MAX_VALUE
        val marks = ArrayList<Pair<Long, Int>>()
        val t0 = SystemClock.elapsedRealtime()
        val result = try {
            engine.index(File(book!!)) { done, total ->
                val t = SystemClock.elapsedRealtime() - t0
                marks += t to done
                Log.i(TAG, "batch: $done / $total at ${t / 1000.0} s")
                if (done >= stopAfter) throw Enough()
            }.embedded
        } catch (e: Enough) {
            "stopped after $stopAfter"
        }
        val total = SystemClock.elapsedRealtime() - t0
        val pss = Debug.getPss() / 1024
        val peak = File("/proc/self/status").readLines().first { it.startsWith("VmHWM:") }.filter(Char::isDigit).toLong() / 1024
        engine.close()
        db.delete()
        val (firstT, firstDone) = marks.first()
        val (lastT, lastDone) = marks.last()
        val perParagraph = if (lastDone > firstDone) (lastT - firstT).toDouble() / (lastDone - firstDone) else Double.NaN
        val slowest = marks.zipWithNext { a, b -> (b.first - a.first).toDouble() / (b.second - a.second) }.maxOrNull() ?: Double.NaN
        Log.i(
            TAG,
            ("$name: ${File(book).name}, ${lastDone} paragraphs in %.1f s; first batch after %.1f s (reading and loading); " +
                "then %.0f ms per paragraph (slowest batch %.0f ms); PSS $pss MB, peak RSS $peak MB; thread priority ${Process.getThreadPriority(Process.myTid())}; embedded $result")
                .format(total / 1000.0, firstT / 1000.0, perParagraph, slowest),
        )
    }

    private class Enough : kotlinx.coroutines.CancellationException("enough paragraphs")

    private companion object {
        const val TAG = "RagIndexSpeed"
    }
}
