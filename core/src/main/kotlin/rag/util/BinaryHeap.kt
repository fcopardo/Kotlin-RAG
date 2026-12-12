package rag.util

/**
 * A priority queue in plain Kotlin (Phase 15 step 4, replacing `java.util.PriorityQueue` in `core`): the least element
 * by [comparator] is at the head. It behaves exactly like `java.util.PriorityQueue` built with the same comparator,
 * including the order of its backing array, which is the order [iterator] gives; callers that iterate it (vector search
 * does, before a stable sort) get the same results as before.
 *
 * Storage: an `ArrayList<T>` `items`, a binary heap where the children of index `k` are `2k + 1` and `2k + 2`.
 *
 * Rules:
 * 1. [add]: append `e` at index `size`, then sift up from there: while `k > 0`, with `parent = (k - 1) / 2`, stop when
 *    `comparator.compare(e, items[parent]) >= 0`; otherwise move `items[parent]` to `k` and continue at `parent`.
 *    Put `e` at the final `k`.
 * 2. [poll]: null when empty. Otherwise take `items[0]` as the result; remove the last element `x`; if anything is left,
 *    sift `x` down from index 0: while `k < size / 2`, let `child = 2k + 1`, and use `child + 1` instead when it exists
 *    (`child + 1 < size`) and `comparator.compare(items[child], items[child + 1]) > 0`; stop when
 *    `comparator.compare(x, items[child]) <= 0`; otherwise move `items[child]` to `k` and continue at `child`. Put `x`
 *    at the final `k`.
 * 3. [peek]: `items[0]`, or null when empty. [size]: the number of elements. [iterator]: the backing array in index order.
 */
class BinaryHeap<T>(private val comparator: Comparator<in T>) : Iterable<T> {

    private val items = ArrayList<T>()

    val size: Int get() = items.size

    fun add(e: T): Unit {
        items.add(e)
        siftUp(items.size - 1, e)
    }

    operator fun plusAssign(e: T) = add(e)

    fun peek(): T? = items.firstOrNull()

    fun poll(): T? {
        if (items.isEmpty()) return null
        val result = items[0]
        val x = items.removeAt(items.size - 1)
        if (items.isNotEmpty()) siftDown(0, x)
        return result
    }

    override fun iterator(): Iterator<T> = items.iterator()

    /** Rule 1: `e` is already appended at [start]; move it up until it is not less than its parent. */
    private fun siftUp(start: Int, e: T) {
        var k = start
        while (k > 0) {
            val parent = (k - 1) / 2
            if (comparator.compare(e, items[parent]) >= 0) break
            items[k] = items[parent]
            k = parent
        }
        items[k] = e
    }

    /** Rule 2: move `x` down from [start], always taking the smaller child, until it fits. */
    private fun siftDown(start: Int, x: T) {
        var k = start
        val size = items.size
        while (k < size / 2) {
            var child = 2 * k + 1
            if (child + 1 < size && comparator.compare(items[child], items[child + 1]) > 0) child++
            if (comparator.compare(x, items[child]) <= 0) break
            items[k] = items[child]
            k = child
        }
        items[k] = x
    }
}
