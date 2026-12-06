package com.bumptech.glide.core.load.engine.cache

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield

class CoreDiskCacheWriteLockerTest {
    @Test
    fun sameKeySerializesWithoutOverlap() = runTest {
        val locker = CoreDiskCacheWriteLocker()
        var inCriticalSection = false
        var overlapDetected = false
        val events = mutableListOf<String>()

        val firstEntered = CompletableDeferred<Unit>()
        val allowFirstExit = CompletableDeferred<Unit>()

        val first = launch {
            locker.withWriteLock("same-key") {
                if (inCriticalSection) overlapDetected = true
                inCriticalSection = true
                events.add("first-enter")
                firstEntered.complete(Unit)
                allowFirstExit.await()
                events.add("first-exit")
                inCriticalSection = false
            }
        }

        firstEntered.await()

        val second = launch {
            locker.withWriteLock("same-key") {
                if (inCriticalSection) overlapDetected = true
                inCriticalSection = true
                events.add("second-enter")
                events.add("second-exit")
                inCriticalSection = false
            }
        }

        yield()
        assertEquals(listOf("first-enter"), events)
        allowFirstExit.complete(Unit)

        first.join()
        second.join()

        assertEquals(false, overlapDetected)
        assertEquals(listOf("first-enter", "first-exit", "second-enter", "second-exit"), events)
        assertEquals(0, locker.activeLockCount)
        assertEquals(1, locker.pooledLockCount)
    }

    @Test
    fun distinctKeysProceedConcurrently() = runTest {
        val locker = CoreDiskCacheWriteLocker()
        val firstEntered = CompletableDeferred<Unit>()
        val secondEntered = CompletableDeferred<Unit>()

        val first = async {
            locker.withWriteLock("key-a") {
                firstEntered.complete(Unit)
                // Would deadlock if distinct keys serialized on a single lock.
                secondEntered.await()
                "A"
            }
        }
        val second = async {
            locker.withWriteLock("key-b") {
                secondEntered.complete(Unit)
                firstEntered.await()
                "B"
            }
        }

        assertEquals("A", first.await())
        assertEquals("B", second.await())
        assertEquals(0, locker.activeLockCount)
    }

    @Test
    fun lockPoolIsBoundedAtTenInstances() = runTest {
        val locker = CoreDiskCacheWriteLocker()
        val keyCount = 25
        val allAcquired = CompletableDeferred<Unit>()
        val releaseAll = CompletableDeferred<Unit>()
        var acquiredCount = 0

        val jobs =
            (0 until keyCount).map { index ->
                launch {
                    locker.withWriteLock("key-$index") {
                        acquiredCount++
                        if (acquiredCount == keyCount) {
                            allAcquired.complete(Unit)
                        }
                        releaseAll.await()
                    }
                }
            }

        allAcquired.await()
        assertEquals(keyCount, locker.activeLockCount)
        releaseAll.complete(Unit)
        jobs.forEach { it.join() }

        assertEquals(0, locker.activeLockCount)
        assertEquals(10, locker.pooledLockCount)
    }

    @Test
    fun exceptionInsideBlockReleasesLockForNextWaiter() = runTest {
        val locker = CoreDiskCacheWriteLocker()
        val firstEntered = CompletableDeferred<Unit>()
        val triggerFailure = CompletableDeferred<Unit>()

        val first = launch {
            assertFailsWith<IllegalArgumentException> {
                locker.withWriteLock("k") {
                    firstEntered.complete(Unit)
                    triggerFailure.await()
                    throw IllegalArgumentException("boom")
                }
            }
        }

        firstEntered.await()

        val secondRan = CompletableDeferred<Boolean>()
        val second = launch { locker.withWriteLock("k") { secondRan.complete(true) } }

        yield()
        triggerFailure.complete(Unit)
        first.join()
        second.join()

        assertTrue(secondRan.await())
        assertEquals(0, locker.activeLockCount)
    }

    @Test
    fun cancellingWaitingCoroutineDoesNotLeakRefCountOrDeadlock() = runTest {
        val locker = CoreDiskCacheWriteLocker()
        val holderEntered = CompletableDeferred<Unit>()
        val releaseHolder = CompletableDeferred<Unit>()

        val holder = launch {
            locker.withWriteLock("shared") {
                holderEntered.complete(Unit)
                releaseHolder.await()
            }
        }
        holderEntered.await()

        val cancelledWaiter = launch { locker.withWriteLock("shared") {} }
        yield()
        cancelledWaiter.cancel()
        cancelledWaiter.join()

        releaseHolder.complete(Unit)
        holder.join()

        // Active map must be completely empty after holder finishes.
        assertEquals(0, locker.activeLockCount)

        // Subsequent acquisition must succeed cleanly.
        var ran = false
        locker.withWriteLock("shared") { ran = true }
        assertTrue(ran)
        assertEquals(0, locker.activeLockCount)
    }

    @Test
    fun releaseUnheldKeyThrowsIllegalStateException() {
        val locker = CoreDiskCacheWriteLocker()
        assertFailsWith<IllegalStateException> { locker.release("missing") }
    }
}
