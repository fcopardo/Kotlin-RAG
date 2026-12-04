package rag.catalog

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.startCoroutine
import org.junit.jupiter.api.Timeout
import rag.store.BookModel
import rag.store.BookRow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** [LibraryTasks.embedAll] (Phase 12 step 7b), with fake steps: no store, no model. */
@Timeout(10)
class LibraryTasksTest {
    private fun book(id: Long, done: Boolean) =
        BookRow(id, "sha$id", "Book $id", "toc", null, null, null, "none", "2026-12-04", models = if (done) listOf(BookModel("new", 512, "complete")) else emptyList())

    /** Runs [block] to its end here: the fakes never suspend, so no coroutine library is needed. */
    private fun <T> runSuspend(block: suspend () -> T): T {
        var result: Result<T>? = null
        block.startCoroutine(Continuation(EmptyCoroutineContext) { result = it })
        return result!!.getOrThrow()
    }

    private val books = listOf(book(5, false), book(2, true), book(9, false), book(3, false))
    private val needs = { b: BookRow -> b.model("new") == null }

    @Test
    fun `each book that needs it, in id order, with progress`(): Unit = runSuspend {
        val calls = mutableListOf<Long>()
        val events = mutableListOf<LibraryProgress>()
        val result = LibraryTasks.embedAll(books, needs, { id, onBatch -> calls += id; onBatch(1, 2); onBatch(2, 2) }, events::add)
        assertEquals(listOf(3L, 5L, 9L), calls)
        assertEquals(LibraryEmbedResult(listOf(3L, 5L, 9L), listOf(2L), emptyMap()), result)
        assertEquals(
            listOf(
                LibraryProgress(1, 3, 3, 0, 0), LibraryProgress(1, 3, 3, 1, 2), LibraryProgress(1, 3, 3, 2, 2),
                LibraryProgress(2, 3, 5, 0, 0), LibraryProgress(2, 3, 5, 1, 2), LibraryProgress(2, 3, 5, 2, 2),
                LibraryProgress(3, 3, 9, 0, 0), LibraryProgress(3, 3, 9, 1, 2), LibraryProgress(3, 3, 9, 2, 2),
            ),
            events,
        )
    }

    @Test
    fun `a failure stays with its book`(): Unit = runSuspend {
        val result = LibraryTasks.embedAll(books, needs, { id, _ ->
            when (id) {
                3L -> throw IllegalStateException("no model files")
                9L -> throw RuntimeException()
            }
        })
        assertEquals(listOf(5L), result.embedded)
        assertEquals(mapOf(3L to "no model files", 9L to "RuntimeException"), result.failed)
        assertEquals(listOf(3L, 9L), result.failed.keys.toList())
    }

    @Test
    fun `cancelling stops everything`(): Unit = runSuspend {
        val calls = mutableListOf<Long>()
        assertFailsWith<CancellationException> {
            LibraryTasks.embedAll(books, needs, { id, _ -> calls += id; if (id == 5L) throw CancellationException("stop") })
        }
        assertEquals(listOf(3L, 5L), calls)
    }

    @Test
    fun `nothing to do`(): Unit = runSuspend {
        assertEquals(LibraryEmbedResult(emptyList(), listOf(2L), emptyMap()), LibraryTasks.embedAll(listOf(book(2, true)), needs, { _, _ -> error("not called") }))
        assertEquals(LibraryEmbedResult(emptyList(), emptyList(), emptyMap()), LibraryTasks.embedAll(emptyList(), needs, { _, _ -> error("not called") }))
    }
}
