package com.bumptech.glide.core.manager

import com.bumptech.glide.core.request.CoreRequest
import com.bumptech.glide.core.request.target.CoreSizeReadyCallback
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.request.transition.CoreTransition
import com.bumptech.glide.core.util.WeakSet
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

public class WeakSetAndTrackersTest {
    private class TrackableRequest(val name: String) : CoreRequest {
        var runningState: Boolean = false
        var completeState: Boolean = false
        var clearedState: Boolean = false
        var beginCalls: Int = 0
        var clearCalls: Int = 0
        var pauseCalls: Int = 0

        override fun begin() {
            beginCalls++
            runningState = true
            clearedState = false
        }

        override fun clear() {
            clearCalls++
            runningState = false
            completeState = false
            clearedState = true
        }

        override fun pause() {
            pauseCalls++
            runningState = false
        }

        override val isRunning: Boolean
            get() = runningState

        override val isComplete: Boolean
            get() = completeState

        override val isCleared: Boolean
            get() = clearedState

        override val isAnyResourceSet: Boolean
            get() = completeState

        override fun isEquivalentTo(other: CoreRequest?): Boolean =
            other is TrackableRequest && name == other.name
    }

    private class LifecycleRecordingTarget(
        val id: String,
        private val onStartAction: () -> Unit = {},
    ) : CoreTarget<String, Any?> {
        override var request: CoreRequest? = null
        var starts: Int = 0
        var stops: Int = 0
        var destroys: Int = 0

        override fun onStart() {
            starts++
            onStartAction()
        }

        override fun onStop() {
            stops++
        }

        override fun onDestroy() {
            destroys++
        }

        override fun onLoadStarted(placeholder: Any?) {
            // No-op in lifecycle tracker test.
        }

        override fun onLoadFailed(errorPlaceholder: Any?) {
            // No-op in lifecycle tracker test.
        }

        override fun onResourceReady(resource: String, transition: CoreTransition<in String, *>?) {
            // No-op in lifecycle tracker test.
        }

        override fun onLoadCleared(placeholder: Any?) {
            // No-op in lifecycle tracker test.
        }

        override fun getSize(cb: CoreSizeReadyCallback) {
            // No-op in lifecycle tracker test.
        }

        override fun removeCallback(cb: CoreSizeReadyCallback) {
            // No-op in lifecycle tracker test.
        }
    }

    @Test
    public fun weakSetSupportsAddRemoveContainsClearAndSafeSnapshots() {
        val set = WeakSet<String>()
        assertTrue(set.isEmpty())
        assertEquals(0, set.size)

        val a = "alpha"
        val b = "beta"
        assertTrue(set.add(a))
        assertFalse(set.add(a))
        assertTrue(set.add(b))
        assertEquals(2, set.size)
        assertTrue(set.contains(a))
        assertTrue(set.contains(b))

        // Mutating while iterating over snapshot() must be safe.
        val visited = mutableListOf<String>()
        for (item in set.snapshot()) {
            visited.add(item)
            set.remove(item)
        }
        assertEquals(setOf(a, b), visited.toSet())
        assertTrue(set.isEmpty())
        assertFalse(set.remove(a))

        set.add(a)
        set.clear()
        assertTrue(set.isEmpty())
    }

    @Test
    public fun requestTrackerRetainsPendingRequestsWhilePausedAndResumesThem() {
        val tracker = CoreRequestTracker()
        val runningReq = TrackableRequest("running")
        val completedReq = TrackableRequest("completed")

        tracker.runRequest(runningReq)
        assertEquals(1, runningReq.beginCalls)
        assertTrue(runningReq.isRunning)

        tracker.runRequest(completedReq)
        completedReq.runningState = false
        completedReq.completeState = true

        // pauseRequests pauses running requests without clearing completed ones, keeping #346
        // pending ref.
        tracker.pauseRequests()
        assertTrue(tracker.isPaused)
        assertEquals(1, runningReq.pauseCalls)
        assertEquals(0, completedReq.clearCalls)
        assertEquals(1, tracker.pendingRequestCount)

        // Running a new request while paused delays and clears it, adding to pendingRequests.
        val delayedReq = TrackableRequest("delayed")
        tracker.runRequest(delayedReq)
        assertEquals(0, delayedReq.beginCalls)
        assertEquals(1, delayedReq.clearCalls)
        assertEquals(2, tracker.pendingRequestCount)

        // resumeRequests restarts non-complete non-running requests and empties pendingRequests.
        tracker.resumeRequests()
        assertFalse(tracker.isPaused)
        assertEquals(2, runningReq.beginCalls)
        assertEquals(1, delayedReq.beginCalls)
        assertEquals(1, completedReq.beginCalls)
        assertEquals(0, tracker.pendingRequestCount)

        // pauseAllRequests clears both running and completed requests.
        tracker.pauseAllRequests()
        assertTrue(tracker.isPaused)
        assertEquals(1, completedReq.clearCalls)
        assertEquals(3, tracker.pendingRequestCount)

        // clearAndRemove(null) returns true; removing tracked request clears and drops from
        // pending.
        assertTrue(tracker.clearAndRemove(null))
        assertTrue(tracker.clearAndRemove(delayedReq))
        assertFalse(tracker.clearAndRemove(delayedReq))
        assertEquals(2, tracker.pendingRequestCount)

        tracker.clearRequests()
        assertEquals(0, tracker.pendingRequestCount)
    }

    @Test
    public fun requestTrackerRestartRequestsHandlesRunningAndPausedStates() {
        val tracker = CoreRequestTracker()
        val failed = TrackableRequest("failed")
        val cleared = TrackableRequest("cleared").apply { clearedState = true }
        val completed = TrackableRequest("completed").apply { completeState = true }

        tracker.addRequest(failed)
        tracker.addRequest(cleared)
        tracker.addRequest(completed)

        tracker.restartRequests()
        assertEquals(1, failed.clearCalls)
        assertEquals(1, failed.beginCalls)
        assertEquals(0, cleared.beginCalls)
        assertEquals(0, completed.clearCalls)

        // When paused, restartRequests clears and queues in pendingRequests rather than beginning.
        tracker.pauseRequests()
        failed.runningState = false
        failed.clearedState = false
        tracker.restartRequests()
        assertEquals(1, failed.beginCalls)
        assertTrue(tracker.pendingRequestCount >= 1)
    }

    @Test
    public fun targetTrackerForwardsLifecycleAndAllowsMutationDuringCallbacks() {
        val tracker = CoreTargetTracker()
        var selfRemoving: LifecycleRecordingTarget? = null
        val targetA = LifecycleRecordingTarget("a") { selfRemoving?.let(tracker::untrack) }
        selfRemoving = targetA
        val targetB = LifecycleRecordingTarget("b")

        tracker.track(targetA)
        tracker.track(targetB)
        assertEquals(2, tracker.all.size)

        // Safe to untrack during onStart() because CoreTargetTracker iterates a snapshot.
        tracker.onStart()
        assertEquals(1, targetA.starts)
        assertEquals(1, targetB.starts)
        assertEquals(listOf(targetB), tracker.all)

        tracker.onStop()
        tracker.onDestroy()
        assertEquals(0, targetA.stops)
        assertEquals(1, targetB.stops)
        assertEquals(1, targetB.destroys)

        tracker.clear()
        assertTrue(tracker.all.isEmpty())
    }
}
