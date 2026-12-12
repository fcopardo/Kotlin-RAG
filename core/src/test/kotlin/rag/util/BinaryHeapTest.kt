package rag.util

import org.junit.jupiter.api.Timeout
import java.util.PriorityQueue
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** [BinaryHeap] (Phase 15 part 4b-heap): exactly `java.util.PriorityQueue`, backing order included. */
@Timeout(10)
class BinaryHeapTest {

    @Test
    fun `empty heap`() {
        val heap = BinaryHeap<Int>(naturalOrder())
        assertEquals(0, heap.size)
        assertNull(heap.peek())
        assertNull(heap.poll())
        assertEquals(emptyList(), heap.toList())
    }

    @Test
    fun `least first, by the comparator`() {
        val heap = BinaryHeap<Int>(compareByDescending { it })
        listOf(3, 9, 1, 7, 5).forEach { heap += it }
        assertEquals(9, heap.peek())
        assertEquals(listOf(9, 7, 5, 3, 1), generateSequence { heap.poll() }.toList())
        assertEquals(0, heap.size)
    }

    @Test
    fun `the same backing order as PriorityQueue after every add and poll, with ties`() {
        // Pairs compared by the first value only, so ties keep the order the heap's moves give them.
        val comparator = compareByDescending<Pair<Int, Int>> { it.first }
        repeat(50) { seed ->
            val random = Random(seed)
            val heap = BinaryHeap(comparator)
            val queue = PriorityQueue(comparator)
            repeat(400) { step ->
                if (random.nextInt(3) < 2 || queue.isEmpty()) {
                    val e = random.nextInt(20) to step
                    heap += e
                    queue += e
                } else {
                    assertEquals(queue.poll(), heap.poll(), "poll, seed $seed step $step")
                }
                assertEquals(queue.toList(), heap.toList(), "backing order, seed $seed step $step")
                assertEquals(queue.size, heap.size)
                assertEquals(queue.peek(), heap.peek())
            }
        }
    }

    @Test
    fun `a bounded pool as vector search keeps one`() {
        // Keep the 5 smallest distances: a max-heap by distance, polling the largest when over 5.
        val heap = BinaryHeap<Double>(compareByDescending { it })
        val queue = PriorityQueue<Double>(compareByDescending { it })
        val random = Random(7)
        repeat(10_000) {
            val d = random.nextInt(1000) / 1000.0
            if (heap.size < 5 || d < heap.peek()!!) { heap += d; if (heap.size > 5) heap.poll() }
            if (queue.size < 5 || d < queue.peek()) { queue += d; if (queue.size > 5) queue.poll() }
        }
        assertEquals(queue.toList(), heap.toList())
    }
}
