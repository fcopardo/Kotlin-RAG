package rag.android

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import rag.embed.OnnxModels
import rag.sentencepiece.SentencePiece
import java.io.File

/**
 * Phase 12 step 7: switching the search model on a phone (SPEC §20.10). A library embedded with [OLD] is re-embedded
 * with [NEW] by [RagEngine.embedLibrary] while searches run: they keep [OLD]'s vectors until every book has [NEW]'s,
 * then use [NEW], never going back; and a search waits at most about one chunk of embedding ([RagEngine.EMBED_CHUNK]).
 * `-e ragModelsDir <dir> -e ragBooks <file,file>`.
 */
@RunWith(AndroidJUnit4::class)
class ModelSwitchDeviceTest {
    @Test
    fun searchesKeepTheOldModelUntilTheLibraryHasTheNew(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val root = args.getString("ragModelsDir"); val books = args.getString("ragBooks")?.split(',')?.map(::File)
        assumeTrue("ragModelsDir and ragBooks not set", root != null && books != null)
        SentencePiece.install()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val old = OnnxModels.ALL.single { it.storedName == OLD }
        val new = OnnxModels.ALL.single { it.storedName == NEW }
        val db = File(context.cacheDir, "switch-${System.nanoTime()}.db")
        try {
            RagEngine(context, db, ChosenModelPolicy(old), RagModels.provider(context, File(root!!))).use { engine ->
                books!!.forEach { engine.index(it) }
                assertEquals(OLD, engine.searchModelFor())
            }
            RagEngine(context, db, ChosenModelPolicy(new), RagModels.provider(context, File(root))).use { engine ->
                assertEquals("before re-embedding, searches use the vectors the library has", OLD, engine.searchModelFor())
                assertTrue(engine.search(QUERY).isNotEmpty()) // loads the old model before timing

                val chunkMs = ArrayList<Long>()
                var lastMark = SystemClock.elapsedRealtime()
                val t0 = lastMark
                val job = async(Dispatchers.Default) {
                    engine.embedLibrary { p ->
                        val now = SystemClock.elapsedRealtime()
                        if (p.done > 0) chunkMs += now - lastMark
                        lastMark = now
                        Log.i(TAG, "book ${p.bookIndex} of ${p.bookCount}: ${p.done} / ${p.total} at %.1f s".format((now - t0) / 1000.0))
                    }
                }
                val seen = ArrayList<String?>()
                val waits = ArrayList<Long>()
                while (!job.isCompleted) {
                    val t = SystemClock.elapsedRealtime()
                    val hits = engine.search(QUERY)
                    waits += SystemClock.elapsedRealtime() - t
                    val model = engine.searchModelFor()
                    if (model == OLD) assertTrue("a search during the switch found nothing", hits.isNotEmpty())
                    seen += model
                    delay(200)
                }
                val result = job.await()
                assertEquals(emptyMap<Long, String>(), result.failed)
                assertEquals(books!!.size, result.embedded.size)
                assertEquals("after re-embedding, searches use the new model", NEW, engine.searchModelFor())
                assertTrue(engine.search(QUERY).isNotEmpty())

                val firstNew = seen.indexOf(NEW).let { if (it < 0) seen.size else it }
                assertTrue("searches went back to the old model: $seen", seen.drop(firstNew).all { it == NEW })
                assertTrue("searches used something else: $seen", seen.take(firstNew).all { it == OLD })
                val maxChunk = chunkMs.maxOrNull() ?: 0
                val maxWait = waits.maxOrNull() ?: 0
                Log.i(
                    TAG,
                    "switch $OLD -> $NEW: ${books.size} books in %.1f s, ${chunkMs.size} chunks (longest $maxChunk ms); ${waits.size} searches during it, ${firstNew} with the old model, longest wait $maxWait ms, median ${waits.sorted().getOrNull(waits.size / 2)} ms"
                        .format((lastMark - t0) / 1000.0),
                )
                assertTrue("a search waited $maxWait ms; the longest chunk took $maxChunk ms", maxWait <= maxChunk + 3_000)
            }
        } finally {
            db.delete()
        }
    }

    private companion object {
        const val TAG = "RagModelSwitch"
        const val OLD = "snowflake-arctic-embed2@onnx-int8"
        const val NEW = "embeddinggemma"
        const val QUERY = "termination of the agreement"
    }
}
