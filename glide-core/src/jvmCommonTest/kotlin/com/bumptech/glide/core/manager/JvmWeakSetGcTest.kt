package com.bumptech.glide.core.manager

import com.bumptech.glide.core.request.CoreRequest
import com.bumptech.glide.core.util.WeakSet
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

public class JvmWeakSetGcTest {
    private class GcProbeRequest(private val resumedCounter: AtomicInteger) : CoreRequest {
        private var running = false
        private var cleared = false

        override fun begin() {
            running = true
            cleared = false
            resumedCounter.incrementAndGet()
        }

        override fun clear() {
            running = false
            cleared = true
        }

        override fun pause() {
            running = false
        }

        override val isRunning: Boolean
            get() = running

        override val isComplete: Boolean
            get() = false

        override val isCleared: Boolean
            get() = cleared

        override val isAnyResourceSet: Boolean
            get() = false

        override fun isEquivalentTo(other: CoreRequest?): Boolean = this === other
    }

    @Test
    @Suppress("ExplicitGarbageCollectionCall")
    public fun weakSetReclaimsUnreferencedEntriesAfterGc() {
        val weakSet = WeakSet<Any>()
        val retained = Any()
        weakSet.add(retained)

        fun addTransient() {
            val transient = Any()
            weakSet.add(transient)
        }
        addTransient()

        var reclaimed = false
        for (attempt in 0 until GC_MAX_ATTEMPTS) {
            System.gc()
            if (weakSet.size == 1 && weakSet.contains(retained)) {
                reclaimed = true
                break
            }
            Thread.sleep(GC_SLEEP_MILLIS)
        }

        assertTrue(reclaimed, "Expected unreferenced entry in WeakSet to be reclaimed by GC")
        assertEquals(listOf(retained), weakSet.snapshot())
    }

    @Test
    @Suppress("ExplicitGarbageCollectionCall")
    public fun requestTrackerStronglyRetainsPausedPendingRequestsAcrossGcIssue346() {
        val tracker = CoreRequestTracker()
        val resumedCounter = AtomicInteger(0)

        tracker.pauseRequests()

        fun enqueueTransientWhilePaused() {
            val transientRequest = GcProbeRequest(resumedCounter)
            tracker.runRequest(transientRequest)
        }
        enqueueTransientWhilePaused()

        // Force GC cycles while paused: pendingRequests MUST keep the request alive (#346).
        for (attempt in 0 until GC_PAUSE_CYCLES) {
            System.gc()
            Thread.sleep(GC_SLEEP_MILLIS)
        }

        assertEquals(1, tracker.pendingRequestCount)
        tracker.resumeRequests()
        assertEquals(1, resumedCounter.get(), "Paused request must survive GC and begin on resume")
        assertEquals(0, tracker.pendingRequestCount)
    }

    private companion object {
        private const val GC_MAX_ATTEMPTS = 50
        private const val GC_PAUSE_CYCLES = 5
        private const val GC_SLEEP_MILLIS = 20L
    }
}
