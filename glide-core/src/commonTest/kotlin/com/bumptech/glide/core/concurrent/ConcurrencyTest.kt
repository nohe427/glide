package com.bumptech.glide.core.concurrent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

public class ConcurrencyTest {
    @Test
    public fun reentrantLockAllowsNestedWithLock() {
        val lock = ReentrantLock()
        val result = lock.withLock { lock.withLock { lock.withLock { NESTED_RESULT } } }
        assertEquals(NESTED_RESULT, result)
    }

    @Test
    public fun reentrantLockReleasesOnException() {
        val lock = ReentrantLock()
        assertFailsWith<IllegalStateException> {
            lock.withLock { throw IllegalStateException("boom") }
        }
        val afterException = lock.withLock { NESTED_RESULT }
        assertEquals(NESTED_RESULT, afterException)
    }

    @Test
    public fun atomicIntOperations() {
        val atomic = AtomicInt(INITIAL_INT)
        assertEquals(INITIAL_INT, atomic.value)

        atomic.value = UPDATED_INT
        assertEquals(UPDATED_INT, atomic.value)
        assertEquals(UPDATED_INT, atomic.getAndSet(INITIAL_INT))
        assertEquals(INITIAL_INT, atomic.value)

        assertFalse(atomic.compareAndSet(UPDATED_INT, FINAL_INT))
        assertTrue(atomic.compareAndSet(INITIAL_INT, FINAL_INT))
        assertEquals(FINAL_INT, atomic.value)

        assertEquals(FINAL_INT + 1, atomic.incrementAndGet())
        assertEquals(FINAL_INT + 1, atomic.getAndIncrement())
        assertEquals(FINAL_INT + 2, atomic.value)

        assertEquals(FINAL_INT + 1, atomic.decrementAndGet())
        assertEquals(FINAL_INT + 1, atomic.getAndDecrement())
        assertEquals(FINAL_INT, atomic.value)

        assertEquals(FINAL_INT + DELTA_INT, atomic.addAndGet(DELTA_INT))
        assertEquals(FINAL_INT + DELTA_INT, atomic.getAndAdd(-DELTA_INT))
        assertEquals(FINAL_INT, atomic.value)
    }

    @Test
    public fun atomicLongOperations() {
        val atomic = AtomicLong(INITIAL_LONG)
        assertEquals(INITIAL_LONG, atomic.value)

        atomic.value = UPDATED_LONG
        assertEquals(UPDATED_LONG, atomic.getAndSet(INITIAL_LONG))
        assertFalse(atomic.compareAndSet(UPDATED_LONG, FINAL_LONG))
        assertTrue(atomic.compareAndSet(INITIAL_LONG, FINAL_LONG))

        assertEquals(FINAL_LONG + 1L, atomic.incrementAndGet())
        assertEquals(FINAL_LONG + 1L, atomic.getAndIncrement())
        assertEquals(FINAL_LONG + 1L, atomic.decrementAndGet())
        assertEquals(FINAL_LONG + 1L, atomic.getAndDecrement())
        assertEquals(FINAL_LONG + DELTA_LONG, atomic.addAndGet(DELTA_LONG))
        assertEquals(FINAL_LONG + DELTA_LONG, atomic.getAndAdd(-DELTA_LONG))
        assertEquals(FINAL_LONG, atomic.value)
    }

    @Test
    public fun atomicBooleanOperations() {
        val atomic = AtomicBoolean(false)
        assertFalse(atomic.value)

        assertFalse(atomic.getAndSet(true))
        assertTrue(atomic.value)

        assertFalse(atomic.compareAndSet(false, true))
        assertTrue(atomic.compareAndSet(true, false))
        assertFalse(atomic.value)

        atomic.value = true
        assertTrue(atomic.value)
    }

    @Test
    public fun atomicRefOperations() {
        val first = "first"
        val second = "second"
        val atomic = AtomicRef<String?>(null)
        assertNull(atomic.value)

        assertTrue(atomic.compareAndSet(null, first))
        assertEquals(first, atomic.value)
        assertFalse(atomic.compareAndSet(null, second))
        assertEquals(first, atomic.getAndSet(second))
        assertEquals(second, atomic.value)

        atomic.value = null
        assertNull(atomic.value)
    }

    private companion object {
        private const val NESTED_RESULT = 42
        private const val INITIAL_INT = 10
        private const val UPDATED_INT = 20
        private const val FINAL_INT = 30
        private const val DELTA_INT = 5
        private const val INITIAL_LONG = 100L
        private const val UPDATED_LONG = 200L
        private const val FINAL_LONG = 300L
        private const val DELTA_LONG = 25L
    }
}
