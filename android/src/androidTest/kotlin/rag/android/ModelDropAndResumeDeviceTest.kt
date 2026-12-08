package rag.android

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import rag.embed.OnnxModels
import rag.sentencepiece.SentencePiece
import java.io.File
import org.junit.Assert.fail

/**
 * Phase 12 step 7 (the plan's restart test and 7d): a re-embed with a new model is cut after its first chunk and the
 * engine closed; a new engine on the same database resumes it (only the missing paragraphs), and the old model's
 * vectors can be dropped only once every book has the new ones. `-e ragModelsDir <dir> -e ragBooks <file,file>`.
 */
@RunWith(AndroidJUnit4::class)
class ModelDropAndResumeDeviceTest {
    @Test
    fun cutResumeThenDrop(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val root = args.getString("ragModelsDir"); val books = args.getString("ragBooks")?.split(',')?.map(::File)
        assumeTrue("ragModelsDir and ragBooks not set", root != null && books != null)
        SentencePiece.install()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val old = OnnxModels.ALL.single { it.storedName == OLD }
        val new = OnnxModels.ALL.single { it.storedName == NEW }
        val db = File(context.cacheDir, "resume-${System.nanoTime()}.db")
        fun engine(model: rag.embed.OnnxModel) = RagEngine(context, db, ChosenModelPolicy(model), RagModels.provider(context, File(root!!)))
        try {
            engine(old).use { e -> books!!.forEach { e.index(it) } }

            // First run: cut after the first chunk of the first book.
            var firstTotal = -1
            engine(new).use { e ->
                val cut = CompletableDeferred<Unit>()
                val job = launch(Dispatchers.Default) {
                    e.embedLibrary { p ->
                        if (firstTotal < 0 && p.total > 0) firstTotal = p.total
                        if (p.done > 0) cut.complete(Unit)
                    }
                }
                cut.await(); job.cancel(); job.join()
                assertTrue("the run was cut, not finished", job.isCancelled)
            }

            // A new engine on the same database: the switch isn't over, so nothing can be dropped yet.
            engine(new).use { e ->
                val status = e.books().map { it.model(NEW)?.status }
                assertTrue("the first book is partial: $status", status.first() == "partial")
                assertEquals(OLD, e.searchModelFor())
                assertEquals(emptyList<String>(), e.droppableModels())
                assertRefused { e.dropModel(OLD) }

                var resumedTotal = -1
                val result = e.embedLibrary { p -> if (resumedTotal < 0 && p.total > 0) resumedTotal = p.total }
                Log.i(TAG, "first book: $firstTotal paragraphs to embed at first, $resumedTotal after the cut; ${result.embedded.size} books embedded")
                assertTrue("resumed from the cut ($resumedTotal of $firstTotal)", resumedTotal in 1 until firstTotal)
                assertEquals(emptyMap<Long, String>(), result.failed)
                assertTrue(e.books().all { it.model(NEW)?.status == "complete" })
                assertEquals(NEW, e.searchModelFor())

                // The switch is over: the old vectors can go, and searches keep working.
                assertEquals(listOf(OLD), e.droppableModels())
                assertEquals(books!!.size, e.dropModel(OLD))
                assertTrue(e.books().none { it.model(OLD) != null })
                assertEquals(emptyList<String>(), e.droppableModels())
                assertTrue(e.search("termination of the agreement").isNotEmpty())
                assertRefused { e.dropModel(NEW) }
            }
        } finally {
            db.delete()
        }
    }

    private suspend fun assertRefused(block: suspend () -> Unit) {
        try {
            block()
            fail("dropModel should have refused")
        } catch (e: IllegalArgumentException) {
            Log.i(TAG, "refused: ${e.message}")
        }
    }

    private companion object {
        const val TAG = "RagModelDrop"
        const val OLD = "snowflake-arctic-embed2@onnx-int8"
        const val NEW = "embeddinggemma"
    }
}
