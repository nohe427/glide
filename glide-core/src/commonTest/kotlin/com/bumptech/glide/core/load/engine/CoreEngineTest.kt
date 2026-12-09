package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.concurrent.AtomicInt
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.engine.cache.NoOpDiskCache
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.signature.CoreEmptySignature
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.coroutines.CoroutineContext
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("LargeClass")
public class CoreEngineTest {
    private class TestResource(private val value: String, override val size: Int = 100) :
        CoreResource<String> {
        var recycleCount: Int = 0
            private set

        override val resourceClass: KClass<String> = String::class

        override fun get(): String = value

        override fun recycle() {
            recycleCount++
        }
    }

    private class RecordingCallback(
        private val onReadyHook: (CoreResource<*>, CoreDataSource) -> Unit = { _, _ -> }
    ) : CoreResourceCallback {
        override val lock: ReentrantLock = ReentrantLock()
        var resource: CoreResource<*>? = null
        var dataSource: CoreDataSource? = null
        var exception: CoreGlideException? = null
        var readyCount: Int = 0
        var failCount: Int = 0

        override fun onResourceReady(
            resource: CoreResource<*>,
            dataSource: CoreDataSource,
            isLoadedFromAlternateCacheKey: Boolean,
        ) {
            readyCount++
            this.resource = resource
            this.dataSource = dataSource
            onReadyHook(resource, dataSource)
        }

        override fun onLoadFailed(e: CoreGlideException) {
            failCount++
            this.exception = e
        }
    }

    private class FailingDispatcher : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            throw AssertionError("Synchronous memory hit must perform ZERO dispatcher hops")
        }
    }

    private fun createControlledRegistry(
        fetchCount: AtomicInt,
        pendingCallbacks: MutableList<CoreDataFetcher.DataCallback<in ByteArray>>? = null,
        cancelCount: AtomicInt = AtomicInt(0),
    ): CoreRegistry =
        CoreRegistry().apply {
            append(
                String::class,
                ByteArray::class,
                object : CoreModelLoaderFactory<String, ByteArray> {
                    override fun build(
                        multiFactory: CoreMultiModelLoaderFactory
                    ): CoreModelLoader<String, ByteArray> =
                        object : CoreModelLoader<String, ByteArray> {
                            override fun buildLoadData(
                                model: String,
                                width: Int,
                                height: Int,
                                options: CoreOptions,
                            ): CoreModelLoader.LoadData<ByteArray> {
                                val fetcher =
                                    object : CoreDataFetcher<ByteArray> {
                                        override fun loadData(
                                            priority: CorePriority,
                                            callback: CoreDataFetcher.DataCallback<in ByteArray>,
                                        ) {
                                            fetchCount.incrementAndGet()
                                            if (pendingCallbacks != null) {
                                                pendingCallbacks.add(callback)
                                            } else {
                                                callback.onDataReady(
                                                    "img:$model".encodeToByteArray()
                                                )
                                            }
                                        }

                                        override fun cleanup() {
                                            // No-op in test fetcher.
                                        }

                                        override fun cancel() {
                                            cancelCount.incrementAndGet()
                                        }

                                        override val dataClass: KClass<ByteArray> = ByteArray::class

                                        override val dataSource: CoreDataSource =
                                            CoreDataSource.REMOTE
                                    }
                                return CoreModelLoader.LoadData(CoreObjectKey(model), fetcher)
                            }

                            override fun handles(model: String): Boolean = true
                        }

                    override fun teardown() {
                        // No-op in test factory.
                    }
                },
            )
            append(
                ByteArray::class,
                String::class,
                object : CoreResourceDecoder<ByteArray, String> {
                    override fun handles(source: ByteArray, options: CoreOptions): Boolean = true

                    override fun decode(
                        source: ByteArray,
                        width: Int,
                        height: Int,
                        options: CoreOptions,
                    ): CoreResource<String> = TestResource(source.decodeToString())
                },
            )
        }

    private fun defaultKey(model: Any = "photo"): CoreEngineKey =
        CoreEngineKey(
            model = model,
            signature = CoreEmptySignature,
            width = 100,
            height = 100,
            resourceClass = String::class,
            transcodeClass = String::class,
            transformations = emptyMap(),
            options = CoreOptions(),
        )

    @Test
    @Suppress("LongMethod")
    public fun syncActiveAndMemoryCacheHitsExecuteWithZeroCoroutineLaunchesOrDispatcherHops() {
        val failingDispatcher = FailingDispatcher()
        val dispatchers =
            GlideDispatchers(
                failingDispatcher,
                failingDispatcher,
                failingDispatcher,
                failingDispatcher,
            )
        val memoryCache = LruCoreMemoryCache(size = 10_000L)
        val engine =
            CoreEngine(
                memoryCache = memoryCache,
                diskCache = NoOpDiskCache(),
                dispatchers = dispatchers,
            )
        try {
            val key = defaultKey("cached-photo")
            val wrapped = TestResource("cached-value")
            val engineResource =
                CoreEngineResource(
                    resource = wrapped,
                    isMemoryCacheable = true,
                    isRecyclable = true,
                    key = key,
                    listener = engine,
                )
            memoryCache.put(key, engineResource)

            // 1. Memory cache hit via load() on a FailingDispatcher scope: 0 launches, 0 hops!
            val noLaunchScope = CoroutineScope(failingDispatcher)
            val registry = CoreRegistry()
            var nestedMemoryHitInsideCallback: CoreEngineResource<*>? = null
            val cb1 = RecordingCallback { _, _ ->
                // Proves engineLock is NOT held when callback.onResourceReady runs (b/136032534).
                nestedMemoryHitInsideCallback = engine.tryLoadFromMemory(key)
            }

            val handle1 =
                engine.load(
                    registry = registry,
                    model = "cached-photo",
                    signature = CoreEmptySignature,
                    width = 100,
                    height = 100,
                    resourceClass = String::class,
                    transcodeClass = String::class,
                    priority = CorePriority.NORMAL,
                    diskCacheStrategy = CoreDiskCacheStrategy.NONE,
                    transformations = emptyMap(),
                    isTransformationRequired = false,
                    isScaleOnlyOrNoTransform = true,
                    options = CoreOptions(),
                    isMemoryCacheable = true,
                    useUnlimitedSourcePool = false,
                    useAnimationPool = false,
                    onlyRetrieveFromCache = false,
                    callback = cb1,
                    callbackExecutor = CoreCallbackExecutor.DIRECT,
                    scope = noLaunchScope,
                )

            assertNull(handle1, "Synchronous memory hit must return null JobHandle")
            assertEquals(1, cb1.readyCount)
            assertEquals(CoreDataSource.MEMORY_CACHE, cb1.dataSource)
            assertSame(engineResource, cb1.resource)
            assertSame(engineResource, nestedMemoryHitInsideCallback)
            assertEquals(2, engineResource.acquiredCount)
            // Promoted out of memory cache into active resources.
            assertEquals(0L, memoryCache.currentSize)
            assertSame(engineResource, engine.activeResources.get(key))

            // Release both holds -> moves back into memoryCache.
            engine.release(engineResource)
            assertEquals(1, engineResource.acquiredCount)
            engine.release(engineResource)
            assertEquals(0, engineResource.acquiredCount)
            assertNull(engine.activeResources.get(key))
            assertEquals(100L, memoryCache.currentSize)
        } finally {
            engine.shutdown()
        }
    }

    @Test
    public fun tryLoadFromMemoryHonors5782ReleaseRaceFix() {
        val memoryCache = LruCoreMemoryCache(size = 10_000L)
        val engine = CoreEngine(memoryCache = memoryCache)
        try {
            val key = defaultKey("race-5782")
            val unacquiredActive =
                CoreEngineResource(
                    resource = TestResource("v"),
                    isMemoryCacheable = true,
                    isRecyclable = true,
                    key = key,
                    listener = engine,
                )
            // Simulate window where resource is still in activeResources but acquired == 0.
            engine.activeResources.activate(key, unacquiredActive)

            // With #5782 fix enabled (default), must treat count == 0 as a miss!
            assertNull(engine.tryLoadFromMemory(key, isReleaseRaceFixEnabled = true))
            assertEquals(0, unacquiredActive.acquiredCount)

            // With fix disabled, legacy behavior acquires it.
            val legacyHit = engine.tryLoadFromMemory(key, isReleaseRaceFixEnabled = false)
            assertSame(unacquiredActive, legacyHit)
            assertEquals(1, unacquiredActive.acquiredCount)
        } finally {
            engine.shutdown()
        }
    }

    @Test
    @Suppress("LongMethod")
    public fun concurrentCallersDeduplicateOntoSingleEngineJobAndReleaseBackToMemoryCache() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
            val memoryCache = LruCoreMemoryCache(size = 10_000L)
            val engine =
                CoreEngine(
                    memoryCache = memoryCache,
                    diskCache = NoOpDiskCache(),
                    dispatchers = dispatchers,
                )
            try {
                val fetchCount = AtomicInt(0)
                val pending = ArrayList<CoreDataFetcher.DataCallback<in ByteArray>>()
                val registry = createControlledRegistry(fetchCount, pending)
                val cb1 = RecordingCallback()
                val cb2 = RecordingCallback()

                val handle1 =
                    engine.load(
                        registry = registry,
                        model = "shared-url",
                        signature = CoreEmptySignature,
                        width = 100,
                        height = 100,
                        resourceClass = String::class,
                        transcodeClass = String::class,
                        priority = CorePriority.NORMAL,
                        diskCacheStrategy = CoreDiskCacheStrategy.NONE,
                        transformations = emptyMap(),
                        isTransformationRequired = false,
                        isScaleOnlyOrNoTransform = true,
                        options = CoreOptions(),
                        isMemoryCacheable = true,
                        useUnlimitedSourcePool = false,
                        useAnimationPool = false,
                        onlyRetrieveFromCache = false,
                        callback = cb1,
                        callbackExecutor = CoreCallbackExecutor.DIRECT,
                        scope = this,
                    )
                val handle2 =
                    engine.load(
                        registry = registry,
                        model = "shared-url",
                        signature = CoreEmptySignature,
                        width = 100,
                        height = 100,
                        resourceClass = String::class,
                        transcodeClass = String::class,
                        priority = CorePriority.NORMAL,
                        diskCacheStrategy = CoreDiskCacheStrategy.NONE,
                        transformations = emptyMap(),
                        isTransformationRequired = false,
                        isScaleOnlyOrNoTransform = true,
                        options = CoreOptions(),
                        isMemoryCacheable = true,
                        useUnlimitedSourcePool = false,
                        useAnimationPool = false,
                        onlyRetrieveFromCache = false,
                        callback = cb2,
                        callbackExecutor = CoreCallbackExecutor.DIRECT,
                        scope = this,
                    )

                assertNotNull(handle1)
                assertNotNull(handle2)
                assertEquals(1, engine.activeJobCount)

                advanceUntilIdle()
                assertEquals(1, fetchCount.value)
                assertEquals(1, pending.size)

                // Complete the single underlying fetch.
                pending[0].onDataReady("shared-bytes".encodeToByteArray())
                advanceUntilIdle()

                assertEquals(0, engine.activeJobCount)
                assertEquals(1, cb1.readyCount)
                assertEquals(1, cb2.readyCount)
                assertSame(cb1.resource, cb2.resource)
                assertEquals("shared-bytes", cb1.resource?.get())

                val sharedRes = cb1.resource as CoreEngineResource<*>
                assertEquals(2, sharedRes.acquiredCount)

                engine.release(sharedRes)
                assertEquals(1, sharedRes.acquiredCount)
                assertEquals(0L, memoryCache.currentSize)

                engine.release(sharedRes)
                assertEquals(0, sharedRes.acquiredCount)
                assertEquals(100L, memoryCache.currentSize)
            } finally {
                engine.shutdown()
            }
        }

    @Test
    @Suppress("LongMethod")
    public fun jobHandleCancelDetachesSingleCallerAndCancelsJobWhenLastCallerLeaves() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val memoryCache = LruCoreMemoryCache(size = 10_000L)
        val engine =
            CoreEngine(
                memoryCache = memoryCache,
                diskCache = NoOpDiskCache(),
                dispatchers = dispatchers,
            )
        try {
            val fetchCount = AtomicInt(0)
            val cancelCount = AtomicInt(0)
            val pending = ArrayList<CoreDataFetcher.DataCallback<in ByteArray>>()
            val registry = createControlledRegistry(fetchCount, pending, cancelCount)
            val cb1 = RecordingCallback()
            val cb2 = RecordingCallback()

            val handle1 =
                engine.load(
                    registry = registry,
                    model = "cancel-me",
                    signature = CoreEmptySignature,
                    width = 100,
                    height = 100,
                    resourceClass = String::class,
                    transcodeClass = String::class,
                    priority = CorePriority.NORMAL,
                    diskCacheStrategy = CoreDiskCacheStrategy.NONE,
                    transformations = emptyMap(),
                    isTransformationRequired = false,
                    isScaleOnlyOrNoTransform = true,
                    options = CoreOptions(),
                    isMemoryCacheable = true,
                    useUnlimitedSourcePool = false,
                    useAnimationPool = false,
                    onlyRetrieveFromCache = false,
                    callback = cb1,
                    callbackExecutor = CoreCallbackExecutor.DIRECT,
                    scope = this,
                )
            val handle2 =
                engine.load(
                    registry = registry,
                    model = "cancel-me",
                    signature = CoreEmptySignature,
                    width = 100,
                    height = 100,
                    resourceClass = String::class,
                    transcodeClass = String::class,
                    priority = CorePriority.NORMAL,
                    diskCacheStrategy = CoreDiskCacheStrategy.NONE,
                    transformations = emptyMap(),
                    isTransformationRequired = false,
                    isScaleOnlyOrNoTransform = true,
                    options = CoreOptions(),
                    isMemoryCacheable = true,
                    useUnlimitedSourcePool = false,
                    useAnimationPool = false,
                    onlyRetrieveFromCache = false,
                    callback = cb2,
                    callbackExecutor = CoreCallbackExecutor.DIRECT,
                    scope = this,
                )
            advanceUntilIdle()
            assertEquals(1, engine.activeJobCount)

            // Cancelling only handle1 keeps the job active for handle2.
            handle1!!.cancel()
            assertEquals(1, engine.activeJobCount)
            assertEquals(0, cancelCount.value)

            // Cancelling handle2 cancels the job, cancels fetcher, and removes job atomically.
            handle2!!.cancel()
            advanceUntilIdle()
            assertEquals(0, engine.activeJobCount)
            assertTrue(cancelCount.value >= 1)
            assertEquals(0, cb1.readyCount)
            assertEquals(0, cb2.readyCount)
        } finally {
            engine.shutdown()
        }
    }

    @Test
    public fun memoryCacheEvictionRecyclesViaForceNextFrameB145519760() {
        val queued = ArrayDeque<() -> Unit>()
        val scheduler = MainFrameScheduler { action -> queued.addLast(action) }
        val recycler = CoreResourceRecycler(scheduler)
        val memoryCache = LruCoreMemoryCache(size = 150L)
        val engine = CoreEngine(memoryCache = memoryCache, resourceRecycler = recycler)
        try {
            val res1 = TestResource("first", size = 100)
            val res2 = TestResource("second", size = 100)
            val key1 = defaultKey("k1")
            val key2 = defaultKey("k2")

            memoryCache.put(key1, res1)
            assertEquals(0, res1.recycleCount)

            // Adding res2 evicts res1 -> onResourceRemoved -> forceNextFrame = true!
            memoryCache.put(key2, res2)
            assertEquals(
                0,
                res1.recycleCount,
                "Evicted resource must NOT recycle synchronously (b/145519760)",
            )
            assertEquals(1, queued.size)

            queued.removeFirst().invoke()
            assertEquals(1, res1.recycleCount)
        } finally {
            engine.shutdown()
        }
    }

    @Test
    public fun nonCacheableResourceRecyclesWhenReleased() {
        val memoryCache = LruCoreMemoryCache(size = 10_000L)
        val engine = CoreEngine(memoryCache = memoryCache)
        try {
            val key = defaultKey("non-cacheable")
            val wrapped = TestResource("ephemeral")
            val engineResource =
                CoreEngineResource(
                    resource = wrapped,
                    isMemoryCacheable = false,
                    isRecyclable = true,
                    key = key,
                    listener = engine,
                )
            engineResource.acquire()
            engine.activeResources.activate(key, engineResource)

            engine.release(engineResource)
            assertNull(engine.activeResources.get(key))
            assertEquals(0L, memoryCache.currentSize)
            assertEquals(1, wrapped.recycleCount)
        } finally {
            engine.shutdown()
        }
    }

    @Test
    @Suppress("LongMethod")
    public fun onlyRetrieveFromCacheJobsAreIsolatedFromNormalJobs() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val memoryCache = LruCoreMemoryCache(size = 10_000L)
        val engine = CoreEngine(memoryCache = memoryCache, dispatchers = dispatchers)
        try {
            val fetchCount = AtomicInt(0)
            val pending = ArrayList<CoreDataFetcher.DataCallback<in ByteArray>>()
            val registry = createControlledRegistry(fetchCount, pending)
            val cbNormal = RecordingCallback()
            val cbCacheOnly = RecordingCallback()

            val h1 =
                engine.load(
                    registry = registry,
                    model = "same-model",
                    signature = CoreEmptySignature,
                    width = 100,
                    height = 100,
                    resourceClass = String::class,
                    transcodeClass = String::class,
                    priority = CorePriority.NORMAL,
                    diskCacheStrategy = CoreDiskCacheStrategy.NONE,
                    transformations = emptyMap(),
                    isTransformationRequired = false,
                    isScaleOnlyOrNoTransform = true,
                    options = CoreOptions(),
                    isMemoryCacheable = true,
                    useUnlimitedSourcePool = false,
                    useAnimationPool = false,
                    onlyRetrieveFromCache = false,
                    callback = cbNormal,
                    callbackExecutor = CoreCallbackExecutor.DIRECT,
                    scope = this,
                )
            val h2 =
                engine.load(
                    registry = registry,
                    model = "same-model",
                    signature = CoreEmptySignature,
                    width = 100,
                    height = 100,
                    resourceClass = String::class,
                    transcodeClass = String::class,
                    priority = CorePriority.NORMAL,
                    diskCacheStrategy = CoreDiskCacheStrategy.NONE,
                    transformations = emptyMap(),
                    isTransformationRequired = false,
                    isScaleOnlyOrNoTransform = true,
                    options = CoreOptions(),
                    isMemoryCacheable = true,
                    useUnlimitedSourcePool = false,
                    useAnimationPool = false,
                    onlyRetrieveFromCache = true,
                    callback = cbCacheOnly,
                    callbackExecutor = CoreCallbackExecutor.DIRECT,
                    scope = this,
                )
            assertNotNull(h1)
            assertNotNull(h2)
            assertEquals(2, engine.activeJobCount)

            advanceUntilIdle()
            assertEquals(1, cbCacheOnly.failCount)
            assertEquals(0, cbNormal.readyCount)
            assertFalse(pending.isEmpty())

            pending[0].onDataReady("normal-ok".encodeToByteArray())
            advanceUntilIdle()
            assertEquals(1, cbNormal.readyCount)
            assertEquals("normal-ok", cbNormal.resource?.get())
        } finally {
            engine.shutdown()
        }
    }

    @Test
    @Suppress("LongMethod")
    public fun unconfinedScopeFailingLoadReleasesEngineLockBeforeOnLoadFailed() {
        val unconfinedDispatchers =
            GlideDispatchers(
                diskDispatcher = Dispatchers.Unconfined,
                sourceDispatcher = Dispatchers.Unconfined,
                sourceUnlimitedDispatcher = Dispatchers.Unconfined,
                animationDispatcher = Dispatchers.Unconfined,
            )
        val memoryCache = LruCoreMemoryCache(size = 10_000L)
        val engine =
            CoreEngine(
                memoryCache = memoryCache,
                diskCache = NoOpDiskCache(),
                dispatchers = unconfinedDispatchers,
            )
        try {
            val scope = CoroutineScope(Dispatchers.Unconfined)
            val registry = CoreRegistry()
            var primaryFailCount = 0
            var observedActiveJobsInsideCallback = -1
            val nestedCallback = RecordingCallback()
            val primaryCallback =
                object : CoreResourceCallback {
                    override val lock: ReentrantLock = ReentrantLock()

                    override fun onResourceReady(
                        resource: CoreResource<*>,
                        dataSource: CoreDataSource,
                        isLoadedFromAlternateCacheKey: Boolean,
                    ) {
                        throw AssertionError("Expected cache-only miss to fail")
                    }

                    override fun onLoadFailed(e: CoreGlideException) {
                        primaryFailCount++
                        observedActiveJobsInsideCallback = engine.activeJobCount
                        // Re-enter engine safely from inside onLoadFailed (requestLock ->
                        // engineLock).
                        assertNull(engine.tryLoadFromMemory(defaultKey("missing-key")))
                        engine.load(
                            registry = registry,
                            model = "nested-missing",
                            signature = CoreEmptySignature,
                            width = 32,
                            height = 32,
                            resourceClass = String::class,
                            transcodeClass = String::class,
                            priority = CorePriority.NORMAL,
                            diskCacheStrategy = CoreDiskCacheStrategy.NONE,
                            transformations = emptyMap(),
                            isTransformationRequired = false,
                            isScaleOnlyOrNoTransform = true,
                            options = CoreOptions(),
                            isMemoryCacheable = true,
                            useUnlimitedSourcePool = false,
                            useAnimationPool = false,
                            onlyRetrieveFromCache = true,
                            callback = nestedCallback,
                            callbackExecutor = CoreCallbackExecutor.DIRECT,
                            scope = scope,
                        )
                    }
                }

            engine.load(
                registry = registry,
                model = "missing-key",
                signature = CoreEmptySignature,
                width = 32,
                height = 32,
                resourceClass = String::class,
                transcodeClass = String::class,
                priority = CorePriority.NORMAL,
                diskCacheStrategy = CoreDiskCacheStrategy.NONE,
                transformations = emptyMap(),
                isTransformationRequired = false,
                isScaleOnlyOrNoTransform = true,
                options = CoreOptions(),
                isMemoryCacheable = true,
                useUnlimitedSourcePool = false,
                useAnimationPool = false,
                onlyRetrieveFromCache = true,
                callback = primaryCallback,
                callbackExecutor = CoreCallbackExecutor.DIRECT,
                scope = scope,
            )

            assertEquals(1, primaryFailCount)
            assertEquals(0, observedActiveJobsInsideCallback)
            assertEquals(1, nestedCallback.failCount)
            assertEquals(0, engine.activeJobCount)
        } finally {
            engine.shutdown()
        }
    }

    @Test
    public fun engineJobAddCallbackThrowsIllegalStateExceptionAfterRelease() {
        val key = defaultKey("released-job")
        val listener =
            object : CoreEngineJobListener {
                override fun onEngineJobComplete(
                    engineJob: CoreEngineJob<*>,
                    key: CoreKey,
                    resource: CoreEngineResource<*>?,
                ) {
                    // No-op in test listener.
                }

                override fun onEngineJobCancelled(engineJob: CoreEngineJob<*>, key: CoreKey) {
                    // No-op in test listener.
                }
            }
        val resourceListener = CoreEngineResource.ResourceListener { _, _ -> }
        val job =
            CoreEngineJob<String>(
                key = key,
                isCacheable = true,
                onlyRetrieveFromCache = false,
                engineJobListener = listener,
                resourceListener = resourceListener,
            )
        val cb1 = RecordingCallback()
        job.addCallback(cb1, CoreCallbackExecutor.DIRECT)
        job.onResourceReady(TestResource("done"), CoreDataSource.LOCAL, false)

        assertEquals(1, cb1.readyCount)
        val lateCallback = RecordingCallback()
        assertFailsWith<IllegalStateException> {
            job.addCallback(lateCallback, CoreCallbackExecutor.DIRECT)
        }
    }

    private fun loadString(
        engine: CoreEngine,
        registry: CoreRegistry,
        model: String,
        callback: CoreResourceCallback,
        scope: CoroutineScope,
    ): CoreEngine.JobHandle? =
        engine.load(
            registry = registry,
            model = model,
            signature = CoreEmptySignature,
            width = 100,
            height = 100,
            resourceClass = String::class,
            transcodeClass = String::class,
            priority = CorePriority.NORMAL,
            diskCacheStrategy = CoreDiskCacheStrategy.NONE,
            transformations = emptyMap(),
            isTransformationRequired = false,
            isScaleOnlyOrNoTransform = true,
            options = CoreOptions(),
            isMemoryCacheable = true,
            useUnlimitedSourcePool = false,
            useAnimationPool = false,
            onlyRetrieveFromCache = false,
            callback = callback,
            callbackExecutor = CoreCallbackExecutor.DIRECT,
            scope = scope,
        )

    @Test
    public fun cancelledScopeBeforeCoroutineEntryDoesNotStrandJobAndNotifiesCallbacks333() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
            val engine =
                CoreEngine(
                    memoryCache = LruCoreMemoryCache(size = 10_000L),
                    diskCache = NoOpDiskCache(),
                    dispatchers = dispatchers,
                )
            try {
                val fetchCount = AtomicInt(0)
                val registry = createControlledRegistry(fetchCount)

                // 1. Already-cancelled scope fails caller cleanly without stranding CoreEngineJob.
                val preCancelledScope = CoroutineScope(Job().apply { cancel() } + dispatcher)
                val cbCancelled = RecordingCallback()
                loadString(engine, registry, "cancelled-key-333", cbCancelled, preCancelledScope)
                assertEquals(0, engine.activeJobCount)
                assertEquals(0, fetchCount.value)
                assertEquals(1, cbCancelled.failCount)

                // Subsequent healthy request for the same key succeeds.
                val healthyScope = CoroutineScope(SupervisorJob() + dispatcher)
                val cbHealthy = RecordingCallback()
                loadString(engine, registry, "cancelled-key-333", cbHealthy, healthyScope)
                advanceUntilIdle()
                assertEquals(0, engine.activeJobCount)
                assertEquals(1, fetchCount.value)
                assertEquals(1, cbHealthy.readyCount)
                assertEquals("img:cancelled-key-333", cbHealthy.resource?.get())
                engine.release(cbHealthy.resource!!)

                // 2. Active scope cancelled BEFORE advanceUntilIdle (pre-entry LAZY cancellation)
                //    with a coalesced co-subscriber notifies both and cleans CoreEngine.jobs.
                val scope1 = CoroutineScope(SupervisorJob() + dispatcher)
                val scope2 = CoroutineScope(SupervisorJob() + dispatcher)
                val cb1 = RecordingCallback()
                val cb2 = RecordingCallback()
                loadString(engine, registry, "pre-entry-shared-333", cb1, scope1)
                loadString(engine, registry, "pre-entry-shared-333", cb2, scope2)
                assertEquals(1, engine.activeJobCount)

                scope1.cancel()
                advanceUntilIdle()
                assertEquals(0, engine.activeJobCount)
                assertEquals(1, cb1.failCount)
                assertEquals(1, cb2.failCount)

                val cbRetry = RecordingCallback()
                loadString(engine, registry, "pre-entry-shared-333", cbRetry, scope2)
                advanceUntilIdle()
                assertEquals(0, engine.activeJobCount)
                assertEquals(1, cbRetry.readyCount)
                engine.release(cbRetry.resource!!)
            } finally {
                engine.shutdown()
            }
        }

    @Test
    public fun midDecodeScopeCancellationFailsAllCoSubscribersAndCleansUpJob333() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val engine =
            CoreEngine(
                memoryCache = LruCoreMemoryCache(size = 10_000L),
                diskCache = NoOpDiskCache(),
                dispatchers = dispatchers,
            )
        try {
            val fetchCount = AtomicInt(0)
            val cancelCount = AtomicInt(0)
            val pending = ArrayList<CoreDataFetcher.DataCallback<in ByteArray>>()
            val registry = createControlledRegistry(fetchCount, pending, cancelCount)
            val scope1 = CoroutineScope(SupervisorJob() + dispatcher)
            val scope2 = CoroutineScope(SupervisorJob() + dispatcher)
            val cb1 = RecordingCallback()
            val cb2 = RecordingCallback()

            loadString(engine, registry, "mid-decode-shared-333", cb1, scope1)
            loadString(engine, registry, "mid-decode-shared-333", cb2, scope2)
            advanceUntilIdle()
            assertEquals(1, fetchCount.value)
            assertEquals(1, pending.size)
            assertEquals(1, engine.activeJobCount)

            scope1.cancel()
            advanceUntilIdle()

            assertEquals(0, engine.activeJobCount)
            assertTrue(cancelCount.value >= 1)
            assertEquals(1, cb1.failCount)
            assertEquals(1, cb2.failCount)
        } finally {
            engine.shutdown()
        }
    }

    private fun createDummyDecodeJob(
        key: CoreKey,
        dispatchers: GlideDispatchers,
        callback: CoreDecodeJob.Callback<String>,
    ): CoreDecodeJob<String> {
        val helper =
            CoreDecodeHelper<String>(
                registry = CoreRegistry(),
                model = "x",
                signature = CoreEmptySignature,
                width = 16,
                height = 16,
                resourceClass = String::class,
                transcodeClass = String::class,
                transformations = emptyMap(),
                options = CoreOptions(),
                diskCacheStrategy = CoreDiskCacheStrategy.NONE,
                diskCache = NoOpDiskCache(),
                isTransformationRequired = false,
                isScaleOnlyOrNoTransform = true,
                priority = CorePriority.NORMAL,
            )
        return CoreDecodeJob(
            decodeHelper = helper,
            dispatchers = dispatchers,
            engineKey = key,
            onlyRetrieveFromCache = false,
            useUnlimitedSourcePool = false,
            useAnimationPool = false,
            callback = callback,
        )
    }

    @Test
    public fun engineJobStartOnCancelledScopeNotifiesListenerAndCallbacks333() = runTest {
        val key = defaultKey("direct-job-cancelled-scope")
        var completedCount = 0
        var cancelledCount = 0
        val listener =
            object : CoreEngineJobListener {
                override fun onEngineJobComplete(
                    engineJob: CoreEngineJob<*>,
                    key: CoreKey,
                    resource: CoreEngineResource<*>?,
                ) {
                    completedCount++
                }

                override fun onEngineJobCancelled(engineJob: CoreEngineJob<*>, key: CoreKey) {
                    cancelledCount++
                }
            }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val preCancelledScope = CoroutineScope(Job().apply { cancel() } + dispatcher)

        // 1. With callback: completes with onLoadFailed and notifies onEngineJobComplete.
        val jobWithCb =
            CoreEngineJob<String>(
                key = key,
                isCacheable = true,
                onlyRetrieveFromCache = false,
                engineJobListener = listener,
                resourceListener = CoreEngineResource.ResourceListener { _, _ -> },
            )
        val cb = RecordingCallback()
        jobWithCb.addCallback(cb, CoreCallbackExecutor.DIRECT)
        jobWithCb.start(createDummyDecodeJob(key, dispatchers, jobWithCb), preCancelledScope)
        assertEquals(1, completedCount)
        assertEquals(1, cb.failCount)
        assertTrue(jobWithCb.isCancelled)

        // 2. Without callbacks: invokes onEngineJobCancelled directly.
        val jobWithoutCb =
            CoreEngineJob<String>(
                key = key,
                isCacheable = true,
                onlyRetrieveFromCache = false,
                engineJobListener = listener,
                resourceListener = CoreEngineResource.ResourceListener { _, _ -> },
            )
        jobWithoutCb.start(createDummyDecodeJob(key, dispatchers, jobWithoutCb), preCancelledScope)
        assertEquals(1, cancelledCount)
        assertTrue(jobWithoutCb.isCancelled)
    }
}
