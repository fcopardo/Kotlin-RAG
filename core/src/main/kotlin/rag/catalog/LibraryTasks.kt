package rag.catalog

import rag.store.BookRow
import kotlin.coroutines.cancellation.CancellationException

/** Where [LibraryTasks.embedAll] stands: book [bookIndex] of [bookCount] (1-based), and texts [done] of [total] in it. */
data class LibraryProgress(val bookIndex: Int, val bookCount: Int, val bookId: Long, val done: Int, val total: Int)

/** What [LibraryTasks.embedAll] did, by book id: embedded, already up to date, or failed with its message. */
data class LibraryEmbedResult(val embedded: List<Long>, val upToDate: List<Long>, val failed: Map<Long, String>)

/**
 * Library-wide tasks as plain suspend functions (SPEC §20.1, Phase 12 step 7): they run in any coroutine, a test, or a
 * worker that only looks at the result. They know no storage, model or platform: the caller passes the steps.
 */
object LibraryTasks {
    /**
     * Embeds every book that [needs] it, one at a time. Rules:
     * 1. Books in ascending id order. A book for which [needs] is false goes to `upToDate`.
     * 2. The others, numbered 1..n in that order (n = how many need it): before each, report
     *    `LibraryProgress(i, n, id, 0, 0)`; then call `embed(id) { done, total -> progress(LibraryProgress(i, n, id, done, total)) }`.
     * 3. When `embed` returns, the book goes to `embedded`. When it throws a [CancellationException], rethrow it
     *    (nothing else runs). Any other exception: `failed[id] = message ?: <the exception's simple class name>`, and go on
     *    with the next book.
     * 4. Return the three, each in ascending id order ([LibraryEmbedResult.failed] a map in that order).
     */
    suspend fun embedAll(
        books: List<BookRow>,
        needs: (BookRow) -> Boolean,
        embed: suspend (bookId: Long, onBatch: (done: Int, total: Int) -> Unit) -> Unit,
        progress: (LibraryProgress) -> Unit = {},
    ): LibraryEmbedResult {
        val sorted = books.sortedBy { it.id }
        val (todo, upToDate) = sorted.partition { needs(it) }
        val embedded = ArrayList<Long>()
        val failed = LinkedHashMap<Long, String>()
        todo.forEachIndexed { i, book ->
            val n = i + 1
            progress(LibraryProgress(n, todo.size, book.id, 0, 0))
            try {
                embed(book.id) { done, total -> progress(LibraryProgress(n, todo.size, book.id, done, total)) }
                embedded += book.id
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed[book.id] = e.message ?: e::class.simpleName.orEmpty()
            }
        }
        return LibraryEmbedResult(embedded, upToDate.map { it.id }, failed)
    }
}
