package rag.sample

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [Retiring] (Phase 15): a retired engine closes only when its last user is done. */
@OptIn(ExperimentalCoroutinesApi::class)
class RetiringTest {
    private class Engine(val n: Int) : AutoCloseable {
        var closed = false
        override fun close() { check(!closed) { "closed twice" }; closed = true }
    }

    private val made = mutableListOf<Engine>()
    private val engines = Retiring<Engine>()
    private fun create() = Engine(made.size + 1).also { made += it }

    @Test
    fun `one engine is shared until retired, then a new one is made`() = runTest {
        assertEquals(1, engines.use(::create) { it.n })
        assertEquals(1, engines.use(::create) { it.n })
        engines.retire()
        assertTrue(made[0].closed, "idle: closed at once")
        assertEquals(2, engines.use(::create) { it.n })
        assertFalse(made[1].closed)
    }

    @Test
    fun `a retired engine in use closes when its last user is done`() = runTest(UnconfinedTestDispatcher()) {
        val searchGo = CompletableDeferred<Unit>()
        val jobGo = CompletableDeferred<Unit>()
        val search = async { engines.use(::create) { e -> searchGo.await(); check(!e.closed); e.n } }
        val job = async { engines.use(::create) { e -> jobGo.await(); check(!e.closed); e.n } }
        engines.retire()
        assertFalse(made[0].closed, "two users")
        assertEquals(2, engines.use(::create) { it.n }, "new uses get a new engine")
        searchGo.complete(Unit)
        assertEquals(1, search.await())
        assertFalse(made[0].closed, "the job still uses it")
        jobGo.complete(Unit)
        assertEquals(1, job.await())
        assertTrue(made[0].closed)
        assertFalse(made[1].closed)
    }

    @Test
    fun `a failing user still releases the engine, retiring twice or with nothing is harmless`() = runTest {
        engines.retire()
        assertFailsWith<IllegalStateException> { engines.use(::create) { error("boom") } }
        engines.retire()
        engines.retire()
        assertTrue(made.single().closed)
    }

    @Test
    fun `a failing create leaves nothing behind`() = runTest {
        assertFailsWith<IllegalStateException> { engines.use({ error("no database") }) { it.n } }
        assertEquals(1, engines.use(::create) { it.n })
    }
}
