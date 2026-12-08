package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.signature.CoreEmptySignature
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

public class CoreEngineJobReleaseRaceTest {
    private class TrackedResource(private val value: String, override val size: Int = 384) :
        CoreResource<String> {
        var recycleCount: Int = 0
            private set

        override val resourceClass: KClass<String> = String::class

        override fun get(): String = value

        override fun recycle() {
            recycleCount++
        }
    }

    private class TestCallback(
        private val onReady: (CoreResource<*>, CoreDataSource) -> Unit = { _, _ -> },
        private val onFailed: (CoreGlideException) -> Unit = {},
    ) : CoreResourceCallback {
        override val lock: ReentrantLock = ReentrantLock()
        var readyCount: Int = 0
        var failCount: Int = 0
        var lastResource: CoreResource<*>? = null

        override fun onResourceReady(
            resource: CoreResource<*>,
            dataSource: CoreDataSource,
            isLoadedFromAlternateCacheKey: Boolean,
        ) {
            readyCount++
            lastResource = resource
            onReady(resource, dataSource)
        }

        override fun onLoadFailed(e: CoreGlideException) {
            failCount++
            onFailed(e)
        }
    }

    private fun testKey(name: String): CoreEngineKey =
        CoreEngineKey(
            model = name,
            signature = CoreEmptySignature,
            width = 12,
            height = 8,
            resourceClass = String::class,
            transcodeClass = String::class,
            transformations = emptyMap(),
            options = CoreOptions(),
        )

    private fun noOpJobListener(): CoreEngineJobListener =
        object : CoreEngineJobListener {
            override fun onEngineJobComplete(
                engineJob: CoreEngineJob<*>,
                key: CoreKey,
                resource: CoreEngineResource<*>?,
            ) {
                // No-op test listener.
            }

            override fun onEngineJobCancelled(engineJob: CoreEngineJob<*>, key: CoreKey) {
                // No-op test listener.
            }
        }

    @Test
    public fun singleCallbackDirectDropsJobHoldBeforeOnResourceReady() {
        val memoryCache = LruCoreMemoryCache(size = 10_000L)
        val engine = CoreEngine(memoryCache = memoryCache)
        try {
            val cacheableKey = testKey("single-cacheable")
            val cacheableRaw = TrackedResource("ok")
            var observedAcquired = -1
            val cacheableJob =
                CoreEngineJob<String>(
                    key = cacheableKey,
                    isCacheable = true,
                    onlyRetrieveFromCache = false,
                    engineJobListener = engine,
                    resourceListener = engine,
                )
            val cacheableCb =
                TestCallback(
                    onReady = { resource, _ ->
                        val engineRes = assertIs<CoreEngineResource<*>>(resource)
                        observedAcquired = engineRes.acquiredCount
                        // Releasing inside DIRECT callback (simulating resumed caller release())
                        // must synchronously drop count to 0 and move into memoryCache.
                        engine.release(engineRes)
                        assertEquals(384L, memoryCache.currentSize)
                        memoryCache.clearMemory()
                    }
                )
            cacheableJob.addCallback(cacheableCb, CoreCallbackExecutor.DIRECT)
            cacheableJob.onResourceReady(cacheableRaw, CoreDataSource.REMOTE, false)

            assertEquals(1, observedAcquired)
            assertEquals(0L, memoryCache.currentSize)
            assertNull(engine.activeResources.get(cacheableKey))

            // Non-cacheable resource must recycle immediately when single callback releases.
            val nonCacheableKey = testKey("single-non-cacheable")
            val nonCacheableRaw = TrackedResource("ephemeral")
            var nonCacheableObservedCount = -1
            val nonCacheableJob =
                CoreEngineJob<String>(
                    key = nonCacheableKey,
                    isCacheable = false,
                    onlyRetrieveFromCache = false,
                    engineJobListener = engine,
                    resourceListener = engine,
                )
            val nonCacheableCb =
                TestCallback(
                    onReady = { resource, _ ->
                        val engineRes = assertIs<CoreEngineResource<*>>(resource)
                        nonCacheableObservedCount = engineRes.acquiredCount
                        engine.release(engineRes)
                        assertEquals(1, nonCacheableRaw.recycleCount)
                    }
                )
            nonCacheableJob.addCallback(nonCacheableCb, CoreCallbackExecutor.DIRECT)
            nonCacheableJob.onResourceReady(nonCacheableRaw, CoreDataSource.REMOTE, false)

            assertEquals(1, nonCacheableObservedCount)
            assertEquals(1, nonCacheableRaw.recycleCount)
        } finally {
            engine.shutdown()
        }
    }

    @Test
    public fun multiCallbackMixedExecutorsRetainResourceUntilFinalPendingCallbackDelivers() {
        val memoryCache = LruCoreMemoryCache(size = 10_000L)
        val engine = CoreEngine(memoryCache = memoryCache)
        try {
            val key = testKey("multi-mixed")
            val raw = TrackedResource("shared")
            val queuedActions = ArrayDeque<() -> Unit>()
            val asyncExecutor = CoreCallbackExecutor { action -> queuedActions.addLast(action) }
            val job =
                CoreEngineJob<String>(
                    key = key,
                    isCacheable = false,
                    onlyRetrieveFromCache = false,
                    engineJobListener = engine,
                    resourceListener = engine,
                )

            var cb1ObservedCount = -1
            var cb2ObservedCount = -1
            val cb1 =
                TestCallback(
                    onReady = { resource, _ ->
                        val engineRes = assertIs<CoreEngineResource<*>>(resource)
                        cb1ObservedCount = engineRes.acquiredCount
                        // cb1 releasing early must NOT recycle while cb2 is still queued.
                        engine.release(engineRes)
                        assertEquals(0, raw.recycleCount)
                        assertEquals(1, engineRes.acquiredCount)
                    }
                )
            val cb2 =
                TestCallback(
                    onReady = { resource, _ ->
                        val engineRes = assertIs<CoreEngineResource<*>>(resource)
                        cb2ObservedCount = engineRes.acquiredCount
                        // Now cb2 holds the final ref -> release recycles immediately.
                        engine.release(engineRes)
                        assertEquals(1, raw.recycleCount)
                    }
                )

            job.addCallback(cb1, CoreCallbackExecutor.DIRECT)
            job.addCallback(cb2, asyncExecutor)
            job.onResourceReady(raw, CoreDataSource.REMOTE, false)

            assertEquals(2, cb1ObservedCount)
            assertEquals(1, cb1.readyCount)
            assertEquals(0, cb2.readyCount)
            assertEquals(0, raw.recycleCount)
            assertEquals(1, queuedActions.size)

            queuedActions.removeFirst().invoke()
            assertEquals(1, cb2ObservedCount)
            assertEquals(1, cb2.readyCount)
            assertEquals(1, raw.recycleCount)
        } finally {
            engine.shutdown()
        }
    }

    @Test
    public fun cancellingQueuedCallbackAfterDeliveryDropsPendingHoldSynchronously() {
        val memoryCache = LruCoreMemoryCache(size = 10_000L)
        val engine = CoreEngine(memoryCache = memoryCache)
        try {
            val key = testKey("cancel-after-snapshot")
            val raw = TrackedResource("shared-cancel")
            val queuedActions = ArrayDeque<() -> Unit>()
            val asyncExecutor = CoreCallbackExecutor { action -> queuedActions.addLast(action) }
            val job =
                CoreEngineJob<String>(
                    key = key,
                    isCacheable = true,
                    onlyRetrieveFromCache = false,
                    engineJobListener = engine,
                    resourceListener = engine,
                )

            lateinit var cb2Ref: CoreEngineResource<*>
            val cb1 = TestCallback()
            val cb2 =
                TestCallback(
                    onReady = { resource, _ -> cb2Ref = assertIs<CoreEngineResource<*>>(resource) }
                )

            job.addCallback(cb1, asyncExecutor)
            job.addCallback(cb2, CoreCallbackExecutor.DIRECT)
            job.onResourceReady(raw, CoreDataSource.REMOTE, false)

            // cb2 delivered, cb1 still queued. Release cb2's ref -> held alive only by cb1.
            assertEquals(1, cb2.readyCount)
            engine.release(cb2Ref)
            assertEquals(1, cb2Ref.acquiredCount)
            assertEquals(0L, memoryCache.currentSize)

            // Cancelling cb1 drops the final pending hold immediately, moving resource to cache.
            job.removeCallback(cb1)
            assertEquals(0, cb2Ref.acquiredCount)
            assertEquals(384L, memoryCache.currentSize)
            memoryCache.clearMemory()
            assertEquals(0L, memoryCache.currentSize)

            // Running stale queued cb1 dispatch later must be a safe no-op.
            assertEquals(1, queuedActions.size)
            queuedActions.removeFirst().invoke()
            assertEquals(0, cb1.readyCount)
            assertEquals(0L, memoryCache.currentSize)
        } finally {
            engine.shutdown()
        }
    }

    @Test
    public fun addCallbackDeferredWhileHasResourceRetainsHoldBeforeOnEngineJobComplete() {
        val memoryCache = LruCoreMemoryCache(size = 10_000L)
        val engine = CoreEngine(memoryCache = memoryCache)
        try {
            val key = testKey("late-add-callback")
            val raw = TrackedResource("late")
            val lateQueued = ArrayDeque<() -> Unit>()
            val lateExecutor = CoreCallbackExecutor { action -> lateQueued.addLast(action) }
            val cb1 = TestCallback()
            val lateCb = TestCallback()

            lateinit var jobRef: CoreEngineJob<String>
            var lateAction: (() -> Unit)? = null
            val interceptingListener =
                object : CoreEngineJobListener {
                    override fun onEngineJobComplete(
                        engineJob: CoreEngineJob<*>,
                        key: CoreKey,
                        resource: CoreEngineResource<*>?,
                    ) {
                        // Simulates CoreEngine.load() racing into CoreJobs just before
                        // onEngineJobComplete removes the job from CoreJobs.
                        lateAction = jobRef.addCallbackDeferred(lateCb, lateExecutor)
                        engine.onEngineJobComplete(engineJob, key, resource)
                    }

                    override fun onEngineJobCancelled(engineJob: CoreEngineJob<*>, key: CoreKey) {
                        engine.onEngineJobCancelled(engineJob, key)
                    }
                }

            jobRef =
                CoreEngineJob(
                    key = key,
                    isCacheable = true,
                    onlyRetrieveFromCache = false,
                    engineJobListener = interceptingListener,
                    resourceListener = engine,
                )
            jobRef.addCallback(cb1, CoreCallbackExecutor.DIRECT)
            jobRef.onResourceReady(raw, CoreDataSource.REMOTE, false)

            assertEquals(1, cb1.readyCount)
            val cb1Res = assertIs<CoreEngineResource<*>>(cb1.lastResource)
            // Even after cb1 releases, job stays unreleased while lateCb is pending.
            engine.release(cb1Res)
            assertEquals(1, cb1Res.acquiredCount)
            assertEquals(0L, memoryCache.currentSize)

            // Invoking deferred action delivers to lateCb and drops job hold before
            // onResourceReady.
            lateAction!!.invoke()
            assertEquals(1, lateQueued.size)
            lateQueued.removeFirst().invoke()
            assertEquals(1, lateCb.readyCount)
            assertEquals(1, cb1Res.acquiredCount)

            engine.release(assertIs<CoreEngineResource<*>>(lateCb.lastResource))
            assertEquals(0, cb1Res.acquiredCount)
            assertEquals(384L, memoryCache.currentSize)

            // Once released, late addCallbackDeferred throws IllegalStateException.
            assertFailsWith<IllegalStateException> {
                jobRef.addCallbackDeferred(TestCallback(), CoreCallbackExecutor.DIRECT)
            }
        } finally {
            engine.shutdown()
        }
    }

    @Test
    public fun executorThrowDuringDispatchCleansUpRemainingPendingHolds() {
        val memoryCache = LruCoreMemoryCache(size = 10_000L)
        val engine = CoreEngine(memoryCache = memoryCache)
        try {
            val raw = TrackedResource("exec-throw")
            val throwingExec = CoreCallbackExecutor { throw IllegalStateException("exec rejected") }
            val job =
                CoreEngineJob<String>(
                    key = testKey("exec-throw"),
                    isCacheable = false,
                    onlyRetrieveFromCache = false,
                    engineJobListener = noOpJobListener(),
                    resourceListener = engine,
                )
            val cb1 = TestCallback()
            val cb2 = TestCallback()
            job.addCallback(cb1, throwingExec)
            job.addCallback(cb2, CoreCallbackExecutor.DIRECT)

            assertFailsWith<IllegalStateException> {
                job.onResourceReady(raw, CoreDataSource.REMOTE, false)
            }
            assertEquals(0, cb1.readyCount)
            assertEquals(0, cb2.readyCount)
            assertEquals(1, raw.recycleCount)
            assertFailsWith<IllegalStateException> {
                job.addCallback(TestCallback(), CoreCallbackExecutor.DIRECT)
            }
        } finally {
            engine.shutdown()
        }
    }

    @Test
    public fun callbackExceptionAndDeferredExecutorFailureDoNotLeakPendingHolds() {
        val memoryCache = LruCoreMemoryCache(size = 10_000L)
        val engine = CoreEngine(memoryCache = memoryCache)
        try {
            val raw1 = TrackedResource("cb-throw")
            val job1 =
                CoreEngineJob<String>(
                    key = testKey("cb-throw"),
                    isCacheable = false,
                    onlyRetrieveFromCache = false,
                    engineJobListener = noOpJobListener(),
                    resourceListener = engine,
                )
            val throwingCb =
                TestCallback(
                    onReady = { resource, _ ->
                        engine.release(resource)
                        throw IllegalArgumentException("cb boom")
                    }
                )
            val unreachedCb = TestCallback()
            job1.addCallback(throwingCb, CoreCallbackExecutor.DIRECT)
            job1.addCallback(unreachedCb, CoreCallbackExecutor.DIRECT)

            assertFailsWith<CoreCallbackException> {
                job1.onResourceReady(raw1, CoreDataSource.REMOTE, false)
            }
            assertEquals(1, throwingCb.readyCount)
            assertEquals(0, unreachedCb.readyCount)
            assertEquals(1, raw1.recycleCount)
            assertFailsWith<IllegalStateException> {
                job1.addCallback(TestCallback(), CoreCallbackExecutor.DIRECT)
            }

            val raw2 = TrackedResource("deferred-exec-throw")
            val job2 =
                CoreEngineJob<String>(
                    key = testKey("deferred-exec-throw"),
                    isCacheable = false,
                    onlyRetrieveFromCache = false,
                    engineJobListener = noOpJobListener(),
                    resourceListener = engine,
                )
            val queued = ArrayDeque<() -> Unit>()
            val firstCb = TestCallback(onReady = { res, _ -> engine.release(res) })
            val throwingExec = CoreCallbackExecutor { throw IllegalStateException("exec rejected") }
            job2.addCallback(firstCb, CoreCallbackExecutor { queued.addLast(it) })
            job2.onResourceReady(raw2, CoreDataSource.REMOTE, false)

            val lateAction = job2.addCallbackDeferred(TestCallback(), throwingExec)
            queued.removeFirst().invoke()
            assertEquals(0, raw2.recycleCount)
            assertFailsWith<IllegalStateException> { lateAction?.invoke() }
            assertEquals(1, raw2.recycleCount)
        } finally {
            engine.shutdown()
        }
    }

    @Test
    public fun onLoadFailedSupportsCancellationAndExceptionCleanupAcrossCallbacks() {
        val job =
            CoreEngineJob<String>(
                key = CoreObjectKey("fail-multi"),
                isCacheable = true,
                onlyRetrieveFromCache = false,
                engineJobListener = noOpJobListener(),
                resourceListener = CoreEngineResource.ResourceListener { _, _ -> },
            )
        val queued = ArrayDeque<() -> Unit>()
        val cb1 = TestCallback()
        val cb2 = TestCallback()
        job.addCallback(cb1, CoreCallbackExecutor { queued.addLast(it) })
        job.addCallback(cb2, CoreCallbackExecutor.DIRECT)

        job.onLoadFailed(CoreGlideException("boom"))
        assertEquals(0, cb1.failCount)
        assertEquals(1, cb2.failCount)

        // Cancel cb1 before its queued delivery executes.
        job.removeCallback(cb1)
        queued.removeFirst().invoke()
        assertEquals(0, cb1.failCount)

        // Job is now released.
        assertFailsWith<IllegalStateException> {
            job.addCallback(TestCallback(), CoreCallbackExecutor.DIRECT)
        }

        // Executor throw during onLoadFailed transitions job to released cleanly.
        val job2 =
            CoreEngineJob<String>(
                key = CoreObjectKey("fail-exec-throw"),
                isCacheable = true,
                onlyRetrieveFromCache = false,
                engineJobListener = noOpJobListener(),
                resourceListener = CoreEngineResource.ResourceListener { _, _ -> },
            )
        val throwingExec = CoreCallbackExecutor { throw IllegalStateException("fail exec") }
        job2.addCallback(TestCallback(), throwingExec)
        job2.addCallback(TestCallback(), CoreCallbackExecutor.DIRECT)
        assertFailsWith<IllegalStateException> { job2.onLoadFailed(CoreGlideException("boom2")) }
        assertFailsWith<IllegalStateException> {
            job2.addCallback(TestCallback(), CoreCallbackExecutor.DIRECT)
        }

        // Cancel before onResourceReady recycles immediately.
        val cancelledJob =
            CoreEngineJob<String>(
                key = CoreObjectKey("cancelled-before-ready"),
                isCacheable = true,
                onlyRetrieveFromCache = false,
                engineJobListener = noOpJobListener(),
                resourceListener = CoreEngineResource.ResourceListener { _, _ -> },
            )
        val raw = TrackedResource("cancelled")
        val cancelledCb = TestCallback()
        cancelledJob.addCallback(cancelledCb, CoreCallbackExecutor.DIRECT)
        cancelledJob.cancel()
        assertFalse(cancelledJob.isCancelled.not())
        cancelledJob.onResourceReady(raw, CoreDataSource.REMOTE, false)
        assertEquals(0, cancelledCb.readyCount)
        assertEquals(1, raw.recycleCount)
        assertTrue(cancelledJob.isCancelled)
    }

    @Test
    @Suppress("LongMethod")
    public fun cancellingSoleCallbackBeforeOnEngineJobCompleteRetainsHoldForLateJoiner289() {
        val memoryCache = LruCoreMemoryCache(size = 10_000L)
        val engine = CoreEngine(memoryCache = memoryCache)
        try {
            // 1. Non-cacheable onResourceReady race: cb1 cancels during onEngineJobComplete while
            //    cb2 concurrently attaches via addCallbackDeferred (must NOT throw or recycle).
            val keyReady = testKey("race-289-ready")
            val rawReady = TrackedResource("alive-289")
            val cb1 = TestCallback()
            val cb2 = TestCallback()
            lateinit var jobReady: CoreEngineJob<String>
            var cancelToRelease: CoreEngineResource<*>? = null
            var lateDispatch: (() -> Unit)? = null

            val interceptingReadyListener =
                object : CoreEngineJobListener {
                    override fun onEngineJobComplete(
                        engineJob: CoreEngineJob<*>,
                        key: CoreKey,
                        resource: CoreEngineResource<*>?,
                    ) {
                        cancelToRelease = jobReady.removeCallbackDeferringResourceRelease(cb1)
                        lateDispatch =
                            jobReady.addCallbackDeferred(cb2, CoreCallbackExecutor.DIRECT)
                        engine.onEngineJobComplete(engineJob, key, resource)
                    }

                    override fun onEngineJobCancelled(engineJob: CoreEngineJob<*>, key: CoreKey) {
                        engine.onEngineJobCancelled(engineJob, key)
                    }
                }

            jobReady =
                CoreEngineJob(
                    key = keyReady,
                    isCacheable = false,
                    onlyRetrieveFromCache = false,
                    engineJobListener = interceptingReadyListener,
                    resourceListener = engine,
                )
            jobReady.addCallback(cb1, CoreCallbackExecutor.DIRECT)
            jobReady.onResourceReady(rawReady, CoreDataSource.REMOTE, false)

            assertNull(cancelToRelease, "+1 hold must prevent release on sole callback cancel")
            assertEquals(0, rawReady.recycleCount)
            assertEquals(0, cb1.readyCount)
            assertNotNull(lateDispatch).invoke()
            assertEquals(1, cb2.readyCount)
            assertEquals(0, rawReady.recycleCount)

            val delivered = assertIs<CoreEngineResource<*>>(cb2.lastResource)
            assertEquals(1, delivered.acquiredCount)
            engine.release(delivered)
            assertEquals(1, rawReady.recycleCount)

            // 2. Sole callback cancels during onEngineJobComplete with NO late joiner:
            //    resource is held until onEngineJobComplete finishes, then released cleanly.
            val keyLonelyCancel = testKey("race-289-lonely-cancel")
            val rawLonely = TrackedResource("lonely-289")
            val lonelyCb = TestCallback()
            lateinit var jobLonely: CoreEngineJob<String>
            var lonelyToRelease: CoreEngineResource<*>? = null
            var recycleDuringComplete = -1

            val interceptingLonelyListener =
                object : CoreEngineJobListener {
                    override fun onEngineJobComplete(
                        engineJob: CoreEngineJob<*>,
                        key: CoreKey,
                        resource: CoreEngineResource<*>?,
                    ) {
                        lonelyToRelease = jobLonely.removeCallbackDeferringResourceRelease(lonelyCb)
                        recycleDuringComplete = rawLonely.recycleCount
                        engine.onEngineJobComplete(engineJob, key, resource)
                    }

                    override fun onEngineJobCancelled(engineJob: CoreEngineJob<*>, key: CoreKey) {
                        engine.onEngineJobCancelled(engineJob, key)
                    }
                }

            jobLonely =
                CoreEngineJob(
                    key = keyLonelyCancel,
                    isCacheable = false,
                    onlyRetrieveFromCache = false,
                    engineJobListener = interceptingLonelyListener,
                    resourceListener = engine,
                )
            jobLonely.addCallback(lonelyCb, CoreCallbackExecutor.DIRECT)
            jobLonely.onResourceReady(rawLonely, CoreDataSource.REMOTE, false)

            assertNull(lonelyToRelease)
            assertEquals(0, recycleDuringComplete)
            assertEquals(0, lonelyCb.readyCount)
            assertEquals(1, rawLonely.recycleCount)
            assertFailsWith<IllegalStateException> {
                jobLonely.addCallbackDeferred(TestCallback(), CoreCallbackExecutor.DIRECT)
            }

            // 3. onLoadFailed race: cbFail1 cancels during onEngineJobComplete while cbFail2 joins.
            val keyFail = testKey("race-289-fail")
            val cbFail1 = TestCallback()
            val cbFail2 = TestCallback()
            lateinit var jobFail: CoreEngineJob<String>
            var failCancelToRelease: CoreEngineResource<*>? = null
            var lateFailDispatch: (() -> Unit)? = null

            val interceptingFailListener =
                object : CoreEngineJobListener {
                    override fun onEngineJobComplete(
                        engineJob: CoreEngineJob<*>,
                        key: CoreKey,
                        resource: CoreEngineResource<*>?,
                    ) {
                        failCancelToRelease =
                            jobFail.removeCallbackDeferringResourceRelease(cbFail1)
                        lateFailDispatch =
                            jobFail.addCallbackDeferred(cbFail2, CoreCallbackExecutor.DIRECT)
                        engine.onEngineJobComplete(engineJob, key, resource)
                    }

                    override fun onEngineJobCancelled(engineJob: CoreEngineJob<*>, key: CoreKey) {
                        engine.onEngineJobCancelled(engineJob, key)
                    }
                }

            jobFail =
                CoreEngineJob(
                    key = keyFail,
                    isCacheable = true,
                    onlyRetrieveFromCache = false,
                    engineJobListener = interceptingFailListener,
                    resourceListener = engine,
                )
            jobFail.addCallback(cbFail1, CoreCallbackExecutor.DIRECT)
            jobFail.onLoadFailed(CoreGlideException("boom-289"))

            assertNull(failCancelToRelease)
            assertEquals(0, cbFail1.failCount)
            assertNotNull(lateFailDispatch).invoke()
            assertEquals(1, cbFail2.failCount)
            assertFailsWith<IllegalStateException> {
                jobFail.addCallbackDeferred(TestCallback(), CoreCallbackExecutor.DIRECT)
            }
        } finally {
            engine.shutdown()
        }
    }
}
