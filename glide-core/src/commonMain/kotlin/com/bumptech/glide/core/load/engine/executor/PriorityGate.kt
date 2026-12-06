package com.bumptech.glide.core.load.engine.executor

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Priority-ordered suspending concurrency gate that limits active work to [maxConcurrency]
 * simultaneous permits and dispatches queued waiters strictly by [CorePriority] (`IMMEDIATE >
 * HIGH > NORMAL > LOW`) with deterministic FIFO `creationOrder` tie-breaking.
 *
 * This mirrors Glide's `DecodeJob.compareTo` ordering without relying on JVM `ThreadPoolExecutor`
 * or `PriorityBlockingQueue`, and is cancellation-safe across all Kotlin Multiplatform targets.
 *
 * @param maxConcurrency Maximum number of concurrent permits; must be `> 0`.
 */
@Suppress("TooManyFunctions")
public class PriorityGate(public val maxConcurrency: Int) {
    init {
        require(maxConcurrency > 0) { "maxConcurrency must be > 0, was $maxConcurrency" }
    }

    private val lock = ReentrantLock()
    private val heap = ArrayList<Waiter>()
    private var available: Int = maxConcurrency
    private var nextCreationOrder: Long = 0L

    /** Returns the number of currently available permits. */
    public val availablePermits: Int
        get() = lock.withLock { available }

    /** Returns the number of currently active (acquired) permits. */
    public val activeCount: Int
        get() = lock.withLock { maxConcurrency - available }

    /** Returns the number of waiters currently queued waiting for a permit. */
    public val queuedCount: Int
        get() = lock.withLock { heap.size }

    /**
     * Suspends until a permit is available, queuing at [priority] (and FIFO order within the same
     * priority) if all [maxConcurrency] permits are currently held.
     */
    public suspend fun acquire(priority: CorePriority = CorePriority.NORMAL) {
        val fastPathAcquired =
            lock.withLock {
                if (available > 0 && heap.isEmpty()) {
                    available--
                    true
                } else {
                    false
                }
            }
        if (fastPathAcquired) {
            return
        }

        suspendCancellableCoroutine { continuation ->
            var acquiredOnEnqueue = false
            var queuedWaiter: Waiter? = null
            lock.withLock {
                if (available > 0 && heap.isEmpty()) {
                    available--
                    acquiredOnEnqueue = true
                } else {
                    val waiter = Waiter(priority.ordinal, nextCreationOrder++, continuation)
                    pushLocked(waiter)
                    queuedWaiter = waiter
                }
            }

            if (acquiredOnEnqueue) {
                continuation.resume(Unit) { _, _, _ -> release() }
                return@suspendCancellableCoroutine
            }

            val waiter = checkNotNull(queuedWaiter)
            continuation.invokeOnCancellation {
                lock.withLock {
                    if (!waiter.resumed && waiter.heapIndex >= 0) {
                        removeAtLocked(waiter.heapIndex)
                    }
                }
            }
        }
    }

    /**
     * Releases a permit previously obtained via [acquire], handing it to the highest-priority
     * active waiter (or returning it to [availablePermits] if no active waiters remain).
     */
    public fun release() {
        while (true) {
            val nextWaiter =
                lock.withLock {
                    val popped = popLocked()
                    if (popped != null) {
                        popped.resumed = true
                        popped
                    } else {
                        check(available < maxConcurrency) {
                            "PriorityGate.release() called more times than acquire()"
                        }
                        available++
                        null
                    }
                } ?: return

            if (nextWaiter.continuation.isActive) {
                nextWaiter.continuation.resume(Unit) { _, _, _ -> release() }
                return
            }
        }
    }

    /**
     * Acquires a permit at [priority], executes [block], and guarantees [release] is called in a
     * `finally` block.
     */
    public suspend inline fun <T> withPermit(
        priority: CorePriority = CorePriority.NORMAL,
        block: () -> T,
    ): T {
        acquire(priority)
        try {
            return block()
        } finally {
            release()
        }
    }

    private fun pushLocked(waiter: Waiter) {
        val index = heap.size
        heap.add(waiter)
        waiter.heapIndex = index
        siftUpLocked(index)
    }

    private fun popLocked(): Waiter? {
        if (heap.isEmpty()) {
            return null
        }
        val min = heap[0]
        min.heapIndex = -1
        val last = heap.removeAt(heap.lastIndex)
        if (heap.isNotEmpty()) {
            heap[0] = last
            last.heapIndex = 0
            siftDownLocked(0)
        }
        return min
    }

    private fun removeAtLocked(index: Int) {
        val lastIndex = heap.lastIndex
        if (index < 0 || index > lastIndex) {
            return
        }
        val removed = heap[index]
        removed.heapIndex = -1
        if (index == lastIndex) {
            heap.removeAt(lastIndex)
            return
        }
        val replacement = heap.removeAt(lastIndex)
        heap[index] = replacement
        replacement.heapIndex = index
        val newIndex = siftUpLocked(index)
        if (newIndex == index) {
            siftDownLocked(index)
        }
    }

    private fun siftUpLocked(startIndex: Int): Int {
        var idx = startIndex
        while (idx > 0) {
            val parent = (idx - 1) ushr 1
            if (!isHigherPriority(heap[idx], heap[parent])) {
                break
            }
            swapLocked(idx, parent)
            idx = parent
        }
        return idx
    }

    private fun siftDownLocked(startIndex: Int) {
        var idx = startIndex
        val size = heap.size
        var left = (idx shl 1) + 1
        while (left < size) {
            val right = left + 1
            val smallest =
                if (right < size && isHigherPriority(heap[right], heap[left])) {
                    right
                } else {
                    left
                }
            if (!isHigherPriority(heap[smallest], heap[idx])) {
                break
            }
            swapLocked(idx, smallest)
            idx = smallest
            left = (idx shl 1) + 1
        }
    }

    private fun swapLocked(i: Int, j: Int) {
        val a = heap[i]
        val b = heap[j]
        heap[i] = b
        heap[j] = a
        b.heapIndex = i
        a.heapIndex = j
    }

    private fun isHigherPriority(a: Waiter, b: Waiter): Boolean =
        a.priorityOrdinal < b.priorityOrdinal ||
            (a.priorityOrdinal == b.priorityOrdinal && a.creationOrder < b.creationOrder)

    private class Waiter(
        val priorityOrdinal: Int,
        val creationOrder: Long,
        val continuation: CancellableContinuation<Unit>,
    ) {
        var heapIndex: Int = -1
        var resumed: Boolean = false
    }
}
