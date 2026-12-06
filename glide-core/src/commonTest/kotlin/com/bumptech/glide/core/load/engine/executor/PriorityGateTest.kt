package com.bumptech.glide.core.load.engine.executor

import com.bumptech.glide.core.CorePriority
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield

class PriorityGateTest {
    @Test
    fun dispatchesStrictlyByPriorityAndFifoOrder() = runTest {
        val gate = PriorityGate(maxConcurrency = 1)
        val executionOrder = mutableListOf<String>()
        val holderEntered = CompletableDeferred<Unit>()
        val releaseHolder = CompletableDeferred<Unit>()

        val holder = launch {
            gate.withPermit(CorePriority.NORMAL) {
                holderEntered.complete(Unit)
                releaseHolder.await()
            }
        }
        holderEntered.await()

        val submissions =
            listOf(
                "low-1" to CorePriority.LOW,
                "normal-1" to CorePriority.NORMAL,
                "high-1" to CorePriority.HIGH,
                "immediate-1" to CorePriority.IMMEDIATE,
                "normal-2" to CorePriority.NORMAL,
                "high-2" to CorePriority.HIGH,
                "low-2" to CorePriority.LOW,
                "immediate-2" to CorePriority.IMMEDIATE,
            )

        val jobs =
            submissions.map { (label, priority) ->
                launch(start = CoroutineStart.UNDISPATCHED) {
                    gate.withPermit(priority) { executionOrder.add(label) }
                }
            }

        assertEquals(submissions.size, gate.queuedCount)
        assertEquals(0, gate.availablePermits)
        assertEquals(1, gate.activeCount)

        releaseHolder.complete(Unit)
        holder.join()
        jobs.forEach { it.join() }

        assertEquals(
            listOf(
                "immediate-1",
                "immediate-2",
                "high-1",
                "high-2",
                "normal-1",
                "normal-2",
                "low-1",
                "low-2",
            ),
            executionOrder,
        )
        assertEquals(1, gate.availablePermits)
        assertEquals(0, gate.activeCount)
        assertEquals(0, gate.queuedCount)
    }

    @Test
    fun cancelledQueuedWaiterDoesNotLeakPermit() = runTest {
        val gate = PriorityGate(maxConcurrency = 1)
        val executed = mutableListOf<String>()

        gate.acquire(CorePriority.NORMAL)

        val highToCancel =
            launch(start = CoroutineStart.UNDISPATCHED) {
                gate.withPermit(CorePriority.HIGH) { executed.add("high-cancelled") }
            }
        val normalWaiter =
            launch(start = CoroutineStart.UNDISPATCHED) {
                gate.withPermit(CorePriority.NORMAL) { executed.add("normal-runs") }
            }
        assertEquals(2, gate.queuedCount)

        // Cancel the highest-priority waiter before releasing the permit.
        highToCancel.cancel()
        assertEquals(1, gate.queuedCount)

        gate.release()
        highToCancel.join()
        normalWaiter.join()

        assertEquals(listOf("normal-runs"), executed)
        assertEquals(1, gate.availablePermits)
        assertEquals(0, gate.queuedCount)
    }

    @Test
    fun cancelledWaiterDuringResumeDoesNotLeakPermit() = runTest {
        val gate = PriorityGate(maxConcurrency = 1)
        val executed = mutableListOf<String>()

        gate.acquire(CorePriority.NORMAL)

        val waiterToCancelAfterResume =
            launch(start = CoroutineStart.UNDISPATCHED) {
                gate.withPermit(CorePriority.IMMEDIATE) { executed.add("should-not-run") }
            }
        val nextWaiter =
            launch(start = CoroutineStart.UNDISPATCHED) {
                gate.withPermit(CorePriority.LOW) { executed.add("low-runs") }
            }

        // Release schedules waiterToCancelAfterResume, then we cancel it before it executes.
        gate.release()
        waiterToCancelAfterResume.cancel()

        waiterToCancelAfterResume.join()
        nextWaiter.join()

        assertEquals(listOf("low-runs"), executed)
        assertEquals(1, gate.availablePermits)
        assertEquals(0, gate.activeCount)
    }

    @Test
    fun maxConcurrencyGreaterThanOneEnforcesExactBound() = runTest {
        val gate = PriorityGate(maxConcurrency = 3)
        var currentActive = 0
        var maxObservedActive = 0

        val jobs =
            (0 until 12).map { index ->
                launch {
                    gate.withPermit(CorePriority.entries[index % CorePriority.entries.size]) {
                        currentActive++
                        if (currentActive > maxObservedActive) {
                            maxObservedActive = currentActive
                        }
                        yield()
                        currentActive--
                    }
                }
            }

        jobs.forEach { it.join() }

        assertEquals(3, maxObservedActive)
        assertEquals(3, gate.availablePermits)
        assertEquals(0, gate.activeCount)
    }

    @Test
    fun validationAndExtraReleaseThrow() {
        assertFailsWith<IllegalArgumentException> { PriorityGate(0) }
        assertFailsWith<IllegalArgumentException> { PriorityGate(-2) }

        val gate = PriorityGate(1)
        assertFailsWith<IllegalStateException> { gate.release() }
    }

    @Test
    fun glideDispatchersWiresPoolsAndGates() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers =
            GlideDispatchers(
                diskDispatcher = testDispatcher,
                sourceDispatcher = testDispatcher,
                sourceUnlimitedDispatcher = testDispatcher,
                animationDispatcher = testDispatcher,
                diskConcurrency = 1,
                sourceConcurrency = 2,
                animationConcurrency = 1,
            )

        assertEquals(1, dispatchers.diskGate.maxConcurrency)
        assertEquals(2, dispatchers.sourceGate.maxConcurrency)
        assertEquals(1, dispatchers.animationGate.maxConcurrency)

        assertEquals("disk", dispatchers.withDisk(CorePriority.HIGH) { "disk" })
        assertEquals("source", dispatchers.withSource(CorePriority.IMMEDIATE) { "source" })
        assertEquals("unlimited", dispatchers.withUnlimitedSource { "unlimited" })
        assertEquals("anim", dispatchers.withAnimation(CorePriority.LOW) { "anim" })

        val defaults = GlideDispatchers.default()
        assertEquals(GlideDispatchers.DEFAULT_DISK_CONCURRENCY, defaults.diskGate.maxConcurrency)
        assertEquals(
            GlideDispatchers.DEFAULT_SOURCE_CONCURRENCY,
            defaults.sourceGate.maxConcurrency,
        )
        assertEquals(
            GlideDispatchers.DEFAULT_ANIMATION_CONCURRENCY,
            defaults.animationGate.maxConcurrency,
        )
        assertTrue(defaults.diskGate.availablePermits == defaults.diskGate.maxConcurrency)
    }
}
