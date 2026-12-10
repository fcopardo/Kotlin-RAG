package rag.sample

/**
 * One shared [T] at a time, made on first use and closed only when nobody uses it any more (Phase 15). [retire] stops
 * handing out the current one: later uses get a new one, and the retired one closes when its last user is done, so a
 * search or a job that started on it finishes on it. Plain Kotlin; safe from any thread.
 */
class Retiring<T : AutoCloseable> {

    private class Lease<T>(val value: T) {
        var users = 0
        var retired = false
    }

    private var current: Lease<T>? = null

    /** Runs [block] with the current [T], made with [create] if there is none; it stays open until [block] returns. */
    suspend fun <R> use(create: () -> T, block: suspend (T) -> R): R {
        val lease = synchronized(this) { (current ?: Lease(create()).also { current = it }).also { it.users++ } }
        try {
            return block(lease.value)
        } finally {
            val close = synchronized(this) { --lease.users == 0 && lease.retired }
            if (close) lease.value.close()
        }
    }

    /** Retires the current [T], if any: closed now when nobody uses it, else when its last user is done. */
    fun retire() {
        val idle = synchronized(this) {
            val lease = current ?: return
            current = null
            lease.retired = true
            lease.takeIf { it.users == 0 }
        }
        idle?.value?.close()
    }
}
