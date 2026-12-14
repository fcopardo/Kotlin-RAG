package rag.sample

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import rag.android.ChosenModelPolicy
import rag.android.FixedModelProvider
import rag.android.ModelPolicies
import rag.android.RagEngine
import java.io.File
import kotlin.test.assertEquals

/** [LibraryJobs.indexFiles] on a real engine with keyword search only, as `RagLibrary` builds it for that choice. */
@RunWith(AndroidJUnit4::class)
class LibraryJobsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.cacheDir, "library-jobs-test").apply { deleteRecursively(); mkdirs() }

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun keywordsOnlyIndexesOnceThenReportsAlreadyIndexed() = runBlocking {
        val book = File(dir, "notes.md").apply { writeText("# Notes\n\nStructured concurrency keeps coroutines in a scope.\n") }
        RagEngine(context, File(dir, "library.db"), ChosenModelPolicy(null, ModelPolicies.current), FixedModelProvider(null)).use { engine ->
            assertEquals("1 indexed, 0 already indexed, 0 failed", LibraryJobs.indexFiles(engine, listOf(book)) {})
            // Again: the book is there, stored without vectors, and there is no model to finish it with.
            assertEquals("0 indexed, 1 already indexed, 0 failed", LibraryJobs.indexFiles(engine, listOf(book)) {})
        }
    }
}
