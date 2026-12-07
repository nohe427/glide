@file:OptIn(ExperimentalWasmJsInterop::class)
@file:Suppress("MagicNumber")

package com.bumptech.glide.core.manager

import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.awaitJsPromise
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.load.engine.CoreEngine
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.request.CoreErrorRequestCoordinator
import com.bumptech.glide.core.request.CoreRequest
import com.bumptech.glide.core.request.CoreSingleRequest
import com.bumptech.glide.core.request.CoreThumbnailRequestCoordinator
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.request.target.CoreSizeReadyCallback
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.request.transition.CoreTransition
import com.bumptech.glide.core.util.WeakSet
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.js.toJsReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest

private fun jsEnableAndRunGc(): Boolean =
    js(
        """(() => {
            if (typeof globalThis.gc === 'function') {
                globalThis.gc();
                return true;
            }
            if (typeof process !== 'undefined' && typeof process.getBuiltinModule === 'function') {
                const v8 = process.getBuiltinModule('node:v8');
                const vm = process.getBuiltinModule('node:vm');
                if (v8 && vm) {
                    v8.setFlagsFromString('--expose_gc');
                    const gcFn = vm.runInNewContext('gc');
                    if (typeof gcFn === 'function') {
                        globalThis.gc = gcFn;
                        gcFn();
                        return true;
                    }
                }
            }
            return false;
        })()"""
    )

private fun jsYieldMacrotask(): JsAny = js("new Promise((resolve) => setTimeout(resolve, 0))")

private fun jsStrictEquals(a: JsAny, b: JsAny): Boolean = js("a === b")

private fun jsAllocateGarbage(): Int =
    js(
        """(() => {
            let acc = 0;
            for (let i = 0; i < 40000; i++) {
                const obj = { i, arr: [i, i + 1] };
                acc = (acc + obj.arr[0]) | 0;
            }
            return acc;
        })()"""
    )

public class WasmWeakSetGcTest {
    private class LifecycleTarget(val id: Int) : CoreTarget<String, Any?> {
        override var request: CoreRequest? = null
        var starts: Int = 0
        var stops: Int = 0
        var destroys: Int = 0

        override fun onStart() {
            starts++
        }

        override fun onStop() {
            stops++
        }

        override fun onDestroy() {
            destroys++
        }

        override fun onLoadStarted(placeholder: Any?) {
            // No-op in WasmJs GC test.
        }

        override fun onLoadFailed(errorPlaceholder: Any?) {
            // No-op in WasmJs GC test.
        }

        override fun onResourceReady(resource: String, transition: CoreTransition<in String, *>?) {
            // No-op in WasmJs GC test.
        }

        override fun onLoadCleared(placeholder: Any?) {
            // No-op in WasmJs GC test.
        }

        override fun getSize(cb: CoreSizeReadyCallback) {
            cb.onSizeReady(100, 100)
        }

        override fun removeCallback(cb: CoreSizeReadyCallback) {
            // No-op in WasmJs GC test.
        }
    }

    private class CustomRequest(val id: Int) : CoreRequest {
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
            other is CustomRequest && other.id == id
    }

    private data class SampleValue(val id: Int)

    private val retained = ArrayList<Any>()

    private suspend fun forceMajorGc() {
        repeat(4) {
            jsAllocateGarbage()
            awaitJsPromise(jsYieldMacrotask())
            assertTrue(jsEnableAndRunGc(), "Expected Node v8 GC to be available")
            awaitJsPromise(jsYieldMacrotask())
        }
    }

    private fun createEngine(): CoreEngine =
        CoreEngine(
            memoryCache = LruCoreMemoryCache(1024L * 1024L),
            isActiveResourceRetentionAllowed = false,
        )

    private fun createSingleRequest(
        registry: CoreRegistry,
        engine: CoreEngine,
        scope: CoroutineScope,
    ): CoreSingleRequest<String, Any?> =
        CoreSingleRequest(
            registry = registry,
            engine = engine,
            model = null,
            transcodeClass = String::class,
            requestConfig = RequestConfig.DEFAULT,
            target = LifecycleTarget(0),
            scope = scope,
        )

    private fun createBoundErrorCoordinator(id: Int): CoreErrorRequestCoordinator {
        val lock = ReentrantLock()
        return CoreErrorRequestCoordinator(lock).apply {
            setRequests(CustomRequest(id * 10 + 1), CustomRequest(id * 10 + 2))
        }
    }

    private fun createBoundThumbnailCoordinator(id: Int): CoreThumbnailRequestCoordinator {
        val lock = ReentrantLock()
        return CoreThumbnailRequestCoordinator(lock).apply {
            setRequests(CustomRequest(id * 10 + 3), CustomRequest(id * 10 + 4))
        }
    }

    @Test
    public fun targetTrackerRetainsLiveTargetsAcrossGcAndReclaimsDroppedTargets() = runTest {
        val tracker = CoreTargetTracker()
        fun registerTargets() {
            val live = LifecycleTarget(1)
            retained.add(live)
            tracker.track(live)
            for (i in 0 until 20) {
                tracker.track(LifecycleTarget(100 + i))
            }
        }
        registerTargets()

        forceMajorGc()

        fun assertLiveTargetSurvivedAndForwardLifecycle() {
            assertEquals(1, tracker.all.size)
            tracker.onStart()
            tracker.onStop()
            tracker.onDestroy()
            val live = retained[0] as LifecycleTarget
            assertEquals(1, live.starts)
            assertEquals(1, live.stops)
            assertEquals(1, live.destroys)
            assertEquals(1, (tracker.all.single() as LifecycleTarget).id)
        }
        try {
            assertLiveTargetSurvivedAndForwardLifecycle()
        } finally {
            retained.clear()
        }

        forceMajorGc()
        assertTrue(tracker.all.isEmpty())
    }

    @Test
    public fun requestTrackerRetainsLiveCustomAndBuiltInRequestsAndReclaimsDroppedOnes() = runTest {
        val tracker = CoreRequestTracker()
        val registry = CoreRegistry()
        val engine = createEngine()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            fun registerRequests() {
                val liveCustom = CustomRequest(1)
                val liveSingle = createSingleRequest(registry, engine, scope)
                val liveErrorCoord = createBoundErrorCoordinator(1)
                val liveThumbCoord = createBoundThumbnailCoordinator(1)
                retained.add(liveCustom)
                retained.add(liveSingle)
                retained.add(liveErrorCoord)
                retained.add(liveThumbCoord)

                tracker.runRequest(liveCustom)
                tracker.addRequest(liveSingle)
                tracker.addRequest(liveErrorCoord)
                tracker.addRequest(liveThumbCoord)

                for (i in 0 until 10) {
                    tracker.runRequest(CustomRequest(200 + i))
                    tracker.addRequest(createSingleRequest(registry, engine, scope))
                    tracker.addRequest(createBoundErrorCoordinator(20 + i))
                    tracker.addRequest(createBoundThumbnailCoordinator(30 + i))
                }
            }
            registerRequests()

            forceMajorGc()

            fun assertLiveRequestsPaused() {
                tracker.pauseRequests()
                val liveCustom = retained[0] as CustomRequest
                assertEquals(1, liveCustom.pauseCalls)
                assertEquals("CoreRequestTracker{numRequests=4, isPaused=true}", tracker.toString())
            }
            assertLiveRequestsPaused()

            // Verify #346: a paused transient request is strongly retained across GC.
            val resumedIds = ArrayList<Int>()
            fun enqueueTransientWhilePaused() {
                val transient =
                    object : CoreRequest {
                        private var running = false
                        private var cleared = false

                        override fun begin() {
                            running = true
                            cleared = false
                            resumedIds.add(999)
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
                tracker.runRequest(transient)
            }
            enqueueTransientWhilePaused()

            forceMajorGc()

            fun assertResumedAndPendingCleared() {
                assertEquals(2, tracker.pendingRequestCount)
                tracker.resumeRequests()
                val liveCustom = retained[0] as CustomRequest
                assertEquals(2, liveCustom.beginCalls)
                assertEquals(listOf(999), resumedIds)
                assertEquals(0, tracker.pendingRequestCount)
            }
            assertResumedAndPendingCleared()

            // Drop all external strong references and verify non-pending requests are reclaimed.
            retained.clear()
            forceMajorGc()
            assertEquals("CoreRequestTracker{numRequests=0, isPaused=false}", tracker.toString())
        } finally {
            retained.clear()
            scope.cancel()
            engine.shutdown()
        }
    }

    @Test
    public fun weakSetRetainsLiveArbitraryElementsAndReclaimsUnreferencedOnes() = runTest {
        val set = WeakSet<Any>()
        fun populateSet() {
            val runtimeSuffix = listOf(77).first()
            val liveA: Any = Any()
            val liveB: Any = LifecycleTarget(2)
            val liveC: Any = "live-entry-$runtimeSuffix"
            val liveD: Any = SampleValue(5)
            val liveE: Any = 987654
            retained.add(liveA)
            retained.add(liveB)
            retained.add(liveC)
            retained.add(liveD)
            retained.add(liveE)

            assertTrue(jsStrictEquals(liveA.toJsReference(), liveA.toJsReference()))
            assertTrue(jsStrictEquals(liveB.toJsReference(), liveB.toJsReference()))

            assertTrue(set.add(liveA))
            assertTrue(set.add(liveB))
            assertTrue(set.add(liveC))
            assertTrue(set.add(liveD))
            assertTrue(set.add(liveE))
            assertFalse(set.add(liveA))

            for (i in 0 until 50) {
                set.add(Any())
                set.add(LifecycleTarget(300 + i))
                set.add("transient-entry-" + i)
                set.add(SampleValue(400 + i))
            }
        }
        populateSet()

        forceMajorGc()

        fun assertLiveEntriesAndRemoveOne() {
            assertEquals(5, set.size)
            for (item in retained) {
                assertTrue(set.contains(item))
            }
            assertEquals(retained.toSet(), set.snapshot().toSet())

            assertTrue(set.remove(retained[1]))
            assertFalse(set.contains(retained[1]))
            assertEquals(4, set.size)
        }
        try {
            assertLiveEntriesAndRemoveOne()
        } finally {
            retained.clear()
        }

        forceMajorGc()
        assertTrue(set.isEmpty(), "Expected WeakSet to be empty, but had: ${set.snapshot()}")
        assertEquals(0, set.size)
        assertTrue(set.snapshot().isEmpty())
    }

    @Test
    public fun weakSetSharesLiveElementsAcrossMultipleTrackersAndClearsCleanly() = runTest {
        val trackerA = CoreTargetTracker()
        val trackerB = CoreTargetTracker()
        val sharedSet = WeakSet<CoreTarget<*, *>>()
        fun registerSharedTargets() {
            val shared = LifecycleTarget(88)
            retained.add(shared)
            trackerA.track(shared)
            trackerB.track(shared)
            sharedSet.add(shared)
        }
        registerSharedTargets()

        forceMajorGc()

        fun assertTrackedAndRemoveFromFirstTracker() {
            val shared = retained[0] as LifecycleTarget
            assertEquals(listOf(shared), trackerA.all)
            assertEquals(listOf(shared), trackerB.all)
            assertEquals(listOf(shared), sharedSet.snapshot())

            trackerA.untrack(shared)
            assertTrue(trackerA.all.isEmpty())
            assertTrue(sharedSet.contains(shared))
        }
        try {
            assertTrackedAndRemoveFromFirstTracker()
            forceMajorGc()
            assertEquals(1, trackerB.all.size)
            assertEquals(1, sharedSet.size)
            sharedSet.clear()
            assertTrue(sharedSet.isEmpty())
        } finally {
            retained.clear()
        }

        forceMajorGc()
        assertTrue(trackerB.all.isEmpty())
    }
}
