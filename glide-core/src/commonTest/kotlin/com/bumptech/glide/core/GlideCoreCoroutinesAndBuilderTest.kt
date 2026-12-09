package com.bumptech.glide.core

import com.bumptech.glide.core.concurrent.AtomicInt
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreEncoder
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.MainFrameScheduler
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.engine.cache.CoreMemoryCache
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.request.CoreExperimentalRequestListener
import com.bumptech.glide.core.request.CoreRequestListener
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.coroutines.CoroutineContext
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okio.BufferedSink

@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("LargeClass")
public class GlideCoreCoroutinesAndBuilderTest {
    private class TrackedStringResource(
        private val value: String,
        override val size: Int = 64,
        private val onRecycle: () -> Unit = {},
    ) : CoreResource<String> {
        var recycleCount: Int = 0
            private set

        override val resourceClass: KClass<String> = String::class

        override fun get(): String = value

        override fun recycle() {
            recycleCount++
            onRecycle()
        }
    }

    private class FailingDispatcher : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            throw AssertionError("Synchronous memory hit must perform ZERO dispatcher hops")
        }
    }

    private fun registerStringPipeline(
        registry: CoreRegistry,
        fetchCount: AtomicInt = AtomicInt(0),
        cancelCount: AtomicInt = AtomicInt(0),
        pendingCallbacks: MutableList<CoreDataFetcher.DataCallback<in ByteArray>>? = null,
        failFetch: Boolean = false,
        onResourceCreated: (TrackedStringResource) -> Unit = {},
    ) {
        registry.append(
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
                                        when {
                                            failFetch ->
                                                callback.onLoadFailed(
                                                    IllegalStateException("network error")
                                                )
                                            pendingCallbacks != null ->
                                                pendingCallbacks.add(callback)
                                            else ->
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
                                    override val dataSource: CoreDataSource = CoreDataSource.REMOTE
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
        registry.append(
            ByteArray::class,
            object : CoreEncoder<ByteArray> {
                override fun encode(
                    data: ByteArray,
                    sink: BufferedSink,
                    options: CoreOptions,
                ): Boolean {
                    sink.write(data)
                    return true
                }
            },
        )
        registry.append(
            ByteArray::class,
            String::class,
            object : CoreResourceDecoder<ByteArray, String> {
                override fun handles(source: ByteArray, options: CoreOptions): Boolean = true

                override fun decode(
                    source: ByteArray,
                    width: Int,
                    height: Int,
                    options: CoreOptions,
                ): CoreResource<String> =
                    TrackedStringResource(source.decodeToString()).also(onResourceCreated)
            },
        )
    }

    @Test
    public fun builderRegistersModulesAndComponentsWithoutReflection() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val events = mutableListOf<String>()

        val module =
            object : GlideCoreModule {
                override fun applyOptions(builder: GlideCore.Builder) {
                    events.add("module:applyOptions")
                    builder.defaultRequestConfig {
                        priority(CorePriority.HIGH)
                        placeholder("module-placeholder")
                    }
                }

                override fun registerComponents(core: GlideCore, registry: CoreRegistry) {
                    events.add("module:registerComponents")
                    registerStringPipeline(registry)
                }
            }

        val core = glideCore {
            dispatchers(dispatchers)
            registerModule(module)
            components { events.add("builder:components") }
        }
        try {
            assertEquals(
                listOf("module:applyOptions", "module:registerComponents", "builder:components"),
                events,
            )
            assertEquals(CorePriority.HIGH, core.defaultRequestConfig.priority)
            assertEquals("module-placeholder", core.defaultRequestConfig.placeholderToken)

            val result = core.execute(imageRequest<String>("hello") { scope(this@runTest) })
            val success = assertIs<GlideResult.Success<String>>(result)
            assertEquals("img:hello", success.value)
            assertEquals(CoreDataSource.REMOTE, success.dataSource)
            success.release()
        } finally {
            core.shutdown()
        }
    }

    @Test
    public fun executeHitsMemorySynchronouslyWithoutSuspensionOrDispatcherHops() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val memoryCache = LruCoreMemoryCache(size = 1024L * 1024L)
        val core = glideCore {
            memoryCache(memoryCache)
            dispatchers(dispatchers)
            components { registerStringPipeline(this) }
        }
        try {
            val request =
                imageRequest<String>("warm-key") {
                    config { override(64, 64) }
                    scope(this@runTest)
                }

            // Warm cache via suspend preload().
            core.preload(request)
            assertTrue(memoryCache.currentSize > 0)

            // Now build a second GlideCore sharing the warmed memoryCache with a FailingDispatcher
            // that explodes on any dispatcher hop.
            val failingDispatcher = FailingDispatcher()
            val syncCore = glideCore {
                memoryCache(memoryCache)
                dispatchers(
                    GlideDispatchers(
                        failingDispatcher,
                        failingDispatcher,
                        failingDispatcher,
                        failingDispatcher,
                    )
                )
            }
            try {
                val syncResult = syncCore.execute(request)
                val success = assertIs<GlideResult.Success<String>>(syncResult)
                assertEquals("img:warm-key", success.value)
                assertEquals(CoreDataSource.MEMORY_CACHE, success.dataSource)
                success.use { assertFalse(it.releaseHandle?.isReleased ?: true) }
                assertTrue(success.releaseHandle?.isReleased ?: false)
                // Released back into memoryCache cleanly.
                assertTrue(memoryCache.currentSize > 0)
            } finally {
                syncCore.shutdown()
            }
        } finally {
            core.shutdown()
        }
    }

    @Test
    public fun executeCancellationCancelsInFlightJobAndReleasesConcurrentDelivery() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val memoryCache = LruCoreMemoryCache(size = 1024L * 1024L)
        val pendingCallbacks = mutableListOf<CoreDataFetcher.DataCallback<in ByteArray>>()
        val cancelCount = AtomicInt(0)
        val core = glideCore {
            memoryCache(memoryCache)
            dispatchers(dispatchers)
            components {
                registerStringPipeline(
                    registry = this,
                    cancelCount = cancelCount,
                    pendingCallbacks = pendingCallbacks,
                )
            }
        }
        try {
            var caughtCancellation = false
            val job =
                launch(dispatcher) {
                    try {
                        core.execute(
                            imageRequest<String>("cancel-me") {
                                config { override(32, 32) }
                                scope(this@runTest)
                            }
                        )
                    } catch (e: CancellationException) {
                        caughtCancellation = true
                        throw e
                    }
                }
            advanceUntilIdle()
            assertEquals(1, pendingCallbacks.size)
            assertEquals(1, core.engine.activeJobCount)

            // Cancel while in-flight: must cancel fetcher and drop active engine job cleanly.
            job.cancel()
            advanceUntilIdle()

            assertTrue(caughtCancellation)
            assertTrue(cancelCount.value >= 1)
            assertEquals(0, core.engine.activeJobCount)

            // Delivering late data after cancellation must not leak or crash.
            pendingCallbacks[0].onDataReady("late".encodeToByteArray())
            advanceUntilIdle()
            assertEquals(0, core.engine.activeJobCount)

            // Null model fails synchronously without hanging.
            val nullResult = core.execute(imageRequest<String>(null))
            assertIs<GlideResult.Failure>(nullResult)
        } finally {
            core.shutdown()
        }
    }

    @Test
    @Suppress("LongMethod")
    public fun loadFlowEmitsStatesAndReleasesResourceOnCollectorCancellation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val memoryCache = LruCoreMemoryCache(size = 1024L * 1024L)
        val core = glideCore {
            memoryCache(memoryCache)
            dispatchers(dispatchers)
            components { registerStringPipeline(this) }
        }
        try {
            val request =
                imageRequest<String>("flow-item") {
                    config {
                        override(40, 40)
                        placeholder("ph-flow")
                    }
                    scope(this@runTest)
                }

            val states = core.loadFlow(request).take(2).toList()
            assertEquals(2, states.size)
            assertEquals(LoadState.Loading("ph-flow"), states[0])
            val success = assertIs<LoadState.Success<String>>(states[1])
            assertEquals("img:flow-item", success.value)
            assertEquals(CoreDataSource.REMOTE, success.dataSource)

            // Because take(2) cancelled the flow collector, awaitClose MUST have cleared the
            // request and released the CoreEngineResource back into memoryCache!
            assertEquals(0, core.engine.activeJobCount)
            assertTrue(
                memoryCache.currentSize > 0,
                "Expected released resource to move into memoryCache after Flow cancellation",
            )

            // Failure path emits Loading -> Failure with resolved fallback/error token and
            // completes.
            val nullStates =
                core
                    .loadFlow(
                        imageRequest<String>(null) {
                            config {
                                placeholder("ph")
                                error("err")
                                fallback("fb")
                            }
                        }
                    )
                    .toList()
            assertEquals(2, nullStates.size)
            assertEquals(LoadState.Loading("ph"), nullStates[0])
            val failure = assertIs<LoadState.Failure>(nullStates[1])
            assertEquals("fb", failure.errorToken)

            // Collector cancellation mid-flight cancels underlying load cleanly.
            val pending = mutableListOf<CoreDataFetcher.DataCallback<in ByteArray>>()
            val cancelCount = AtomicInt(0)
            val cancellableCore = glideCore {
                dispatchers(dispatchers)
                components {
                    registerStringPipeline(
                        registry = this,
                        cancelCount = cancelCount,
                        pendingCallbacks = pending,
                    )
                }
            }
            try {
                val firstLoading =
                    cancellableCore
                        .loadFlow(
                            imageRequest<String>("inflight") {
                                config { placeholder("wait") }
                                scope(this@runTest)
                            }
                        )
                        .first()
                assertEquals(LoadState.Loading("wait"), firstLoading)
                advanceUntilIdle()
                assertEquals(0, cancellableCore.engine.activeJobCount)
            } finally {
                cancellableCore.shutdown()
            }
        } finally {
            core.shutdown()
        }
    }

    @Test
    public fun enqueuePreloadWarmsMemoryCacheViaMainFrameScheduler() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val memoryCache = LruCoreMemoryCache(size = 1024L * 1024L)
        val deferredActions = mutableListOf<() -> Unit>()
        val scheduler = MainFrameScheduler { action -> deferredActions.add(action) }

        val core = glideCore {
            memoryCache(memoryCache)
            dispatchers(dispatchers)
            mainFrameScheduler(scheduler)
            components { registerStringPipeline(this) }
        }
        try {
            val request =
                core.enqueuePreload(
                    imageRequest<String>("preloaded") {
                        config { override(24, 24) }
                        scope(this@runTest)
                    }
                )
            advanceUntilIdle()
            assertTrue(request.isComplete)
            assertEquals(1, deferredActions.size)
            // Execute next-frame clear so the preloaded resource returns into memoryCache.
            deferredActions.removeAt(0).invoke()
            assertTrue(request.isCleared)
            assertTrue(memoryCache.currentSize > 0)
        } finally {
            core.shutdown()
        }
    }

    @Test
    public fun memoryCleanupPreservesStrictIssue687CacheBeforePoolsOrder() {
        val callOrder = mutableListOf<String>()
        val backingCache = LruCoreMemoryCache(size = 1024L)
        val recordingCache =
            object : CoreMemoryCache by backingCache {
                override fun clearMemory() {
                    callOrder.add("memoryCache:clear")
                    backingCache.clearMemory()
                }

                override fun trimMemory(pressure: MemoryPressure) {
                    callOrder.add("memoryCache:trim:$pressure")
                    backingCache.trimMemory(pressure)
                }

                override fun setSizeMultiplier(multiplier: Float) {
                    callOrder.add("memoryCache:multiplier:$multiplier")
                    backingCache.setSizeMultiplier(multiplier)
                }
            }

        val poolCleaner =
            object : CoreMemoryPoolCleaner {
                override fun clearMemory() {
                    callOrder.add("poolCleaner:clear")
                }

                override fun trimMemory(pressure: MemoryPressure) {
                    callOrder.add("poolCleaner:trim:$pressure")
                }

                override fun setSizeMultiplier(multiplier: Float) {
                    callOrder.add("poolCleaner:multiplier:$multiplier")
                }
            }

        val arrayPool = CoreLruArrayPool(maxSize = 1024)
        val core = glideCore {
            memoryCache(recordingCache)
            arrayPool(arrayPool)
            registerPoolCleaner(poolCleaner)
            defaultRequestConfig(RequestConfig.DEFAULT)
        }
        try {
            // Put an entry into arrayPool and verify clearMemory flushes it AFTER memoryCache.
            arrayPool.put(ByteArray(128))
            assertTrue(arrayPool.currentSize > 0)
            core.clearMemory()
            assertEquals(listOf("memoryCache:clear", "poolCleaner:clear"), callOrder)
            assertEquals(0, arrayPool.currentSize)

            callOrder.clear()
            arrayPool.put(ByteArray(128))
            core.trimMemory(MemoryPressure.BACKGROUND)
            assertEquals(
                listOf("memoryCache:trim:BACKGROUND", "poolCleaner:trim:BACKGROUND"),
                callOrder,
            )
            assertEquals(0, arrayPool.currentSize)

            callOrder.clear()
            val previous = core.setMemoryCategory(CoreMemoryCategory.LOW)
            assertEquals(CoreMemoryCategory.NORMAL, previous)
            assertEquals(CoreMemoryCategory.LOW, core.memoryCategory)
            assertEquals(
                listOf("memoryCache:multiplier:0.5", "poolCleaner:multiplier:0.5"),
                callOrder,
            )
        } finally {
            core.shutdown()
        }
    }

    @Test
    public fun clearMemoryEvictsIntoPoolBeforePoolCleanerFlushesIssue687() {
        val pooledItems = mutableListOf<String>()
        val backingCache = LruCoreMemoryCache(size = 1024L)
        // Use an inline scheduler ONLY in this isolated pool test so eviction recycle returns
        // synchronously to pooledItems before poolCleaner runs.
        val deferred = mutableListOf<() -> Unit>()
        val cacheWithSyncEvictionHook =
            object : CoreMemoryCache by backingCache {
                override fun setResourceRemovedListener(
                    listener: CoreMemoryCache.ResourceRemovedListener?
                ) {
                    backingCache.setResourceRemovedListener { removed ->
                        pooledItems.add("returned-to-pool")
                        listener?.onResourceRemoved(removed)
                    }
                }
            }

        val poolCleaner =
            object : CoreMemoryPoolCleaner {
                override fun clearMemory() {
                    // Must see the item evicted from memoryCache already returned to the pool!
                    assertEquals(listOf("returned-to-pool"), pooledItems.toList())
                    pooledItems.clear()
                }

                override fun trimMemory(pressure: MemoryPressure) {
                    // No-op in clearMemory ordering test.
                }
            }

        val core = glideCore {
            memoryCache(cacheWithSyncEvictionHook)
            mainFrameScheduler { deferred.add(it) }
            registerPoolCleaner(poolCleaner)
        }
        try {
            backingCache.put(CoreObjectKey("evict-me") as CoreKey, TrackedStringResource("val"))
            core.clearMemory()
            assertTrue(
                pooledItems.isEmpty(),
                "Pool cleaner must flush re-pooled item after eviction",
            )
        } finally {
            core.shutdown()
        }
    }

    @Test
    public fun executeNotifiesOnRequestStartedOnBothAsyncMissAndSyncHit() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val memoryCache = LruCoreMemoryCache(size = 1024L * 1024L)
        val startedModels = mutableListOf<Any?>()
        val experimentalListener =
            object : CoreExperimentalRequestListener<String> {
                override fun onRequestStarted(model: Any?) {
                    startedModels.add(model)
                }

                override fun onLoadFailed(
                    e: CoreGlideException?,
                    model: Any?,
                    target: CoreTarget<String, *>,
                    isFirstResource: Boolean,
                ): Boolean = false

                override fun onResourceReady(
                    resource: String,
                    model: Any,
                    target: CoreTarget<String, *>,
                    dataSource: CoreDataSource,
                    isFirstResource: Boolean,
                ): Boolean = false
            }

        val core = glideCore {
            memoryCache(memoryCache)
            dispatchers(dispatchers)
            components { registerStringPipeline(this) }
        }
        try {
            val request =
                imageRequest<String>("started-key") {
                    config {
                        override(32, 32)
                        addListener(experimentalListener)
                    }
                    scope(this@runTest)
                }

            val asyncResult = assertIs<GlideResult.Success<String>>(core.execute(request))
            assertEquals(CoreDataSource.REMOTE, asyncResult.dataSource)
            assertEquals(listOf<Any?>("started-key"), startedModels)
            asyncResult.release()

            val syncResult = assertIs<GlideResult.Success<String>>(core.execute(request))
            assertEquals(CoreDataSource.MEMORY_CACHE, syncResult.dataSource)
            assertEquals(listOf<Any?>("started-key", "started-key"), startedModels)
            syncResult.release()
        } finally {
            core.shutdown()
        }
    }

    @Test
    public fun executeReleasesResourceWhenListenerThrowsOnAsyncOrSyncHit() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val memoryCache = LruCoreMemoryCache(size = 1024L * 1024L)
        val throwingListener =
            object : CoreRequestListener<String> {
                override fun onLoadFailed(
                    e: CoreGlideException?,
                    model: Any?,
                    target: CoreTarget<String, *>,
                    isFirstResource: Boolean,
                ): Boolean = false

                override fun onResourceReady(
                    resource: String,
                    model: Any,
                    target: CoreTarget<String, *>,
                    dataSource: CoreDataSource,
                    isFirstResource: Boolean,
                ): Boolean {
                    throw IllegalStateException("listener boom")
                }
            }

        val core = glideCore {
            memoryCache(memoryCache)
            dispatchers(dispatchers)
            components { registerStringPipeline(this) }
        }
        try {
            val request =
                imageRequest<String>("boom-key") {
                    config {
                        override(32, 32)
                        addListener(throwingListener)
                    }
                    scope(this@runTest)
                }

            // Async miss: listener throws, resource must be released back into memoryCache!
            assertFailsWith<IllegalStateException> { core.execute(request) }
            assertEquals(0, core.engine.activeJobCount)
            assertTrue(
                memoryCache.currentSize > 0,
                "Resource must return to memoryCache when async listener throws",
            )

            // Sync memory hit: listener throws, resource must be released back into memoryCache!
            assertFailsWith<IllegalStateException> { core.execute(request) }
            assertTrue(
                memoryCache.currentSize > 0,
                "Resource must return to memoryCache when sync-hit listener throws",
            )
        } finally {
            core.shutdown()
        }
    }

    @Test
    public fun executeOnAlreadyCancelledCoroutineDoesNotLaunchEngineJob() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val fetchCount = AtomicInt(0)
        val core = glideCore {
            dispatchers(dispatchers)
            components { registerStringPipeline(this, fetchCount = fetchCount) }
        }
        try {
            val cancelledJob = Job().apply { cancel() }
            assertFailsWith<CancellationException> {
                withContext(cancelledJob) {
                    core.execute(
                        imageRequest<String>("never-fetched") {
                            config { override(16, 16) }
                            scope(this@runTest)
                        }
                    )
                }
            }
            advanceUntilIdle()
            assertEquals(0, fetchCount.value)
            assertEquals(0, core.engine.activeJobCount)
        } finally {
            core.shutdown()
        }
    }

    @Test
    @Suppress("LongMethod")
    public fun cancelledRequestScopeDoesNotStrandEngineJobAcrossGlideCoreApis333() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val fetchCount = AtomicInt(0)
        val core = glideCore {
            dispatchers(dispatchers)
            components { registerStringPipeline(this, fetchCount = fetchCount) }
        }
        try {
            val cancelledScope = CoroutineScope(Job().apply { cancel() } + dispatcher)
            val healthyScope = CoroutineScope(SupervisorJob() + dispatcher)
            val key = "cancelled-request-scope-333"

            assertFailsWith<CancellationException> {
                core.execute(
                    imageRequest<String>(key) {
                        config { override(32, 32) }
                        scope(cancelledScope)
                    }
                )
            }
            assertEquals(0, fetchCount.value)
            assertEquals(0, core.engine.activeJobCount)

            assertFailsWith<CancellationException> {
                core
                    .loadFlow(
                        imageRequest<String>(key) {
                            config { override(32, 32) }
                            scope(cancelledScope)
                        }
                    )
                    .toList()
            }
            assertEquals(0, fetchCount.value)
            assertEquals(0, core.engine.activeJobCount)

            val preloadReq =
                core.enqueuePreload(
                    imageRequest<String>(key) {
                        config { override(32, 32) }
                        scope(cancelledScope)
                    }
                )
            assertTrue(preloadReq.isCleared)
            assertEquals(0, fetchCount.value)
            assertEquals(0, core.engine.activeJobCount)

            // Subsequent healthy request for the exact same key succeeds cleanly.
            val success =
                assertIs<GlideResult.Success<String>>(
                    core.execute(
                        imageRequest<String>(key) {
                            config { override(32, 32) }
                            scope(healthyScope)
                        }
                    )
                )
            assertEquals("img:$key", success.value)
            assertEquals(1, fetchCount.value)
            assertEquals(0, core.engine.activeJobCount)
            success.release()
            healthyScope.cancel()
        } finally {
            core.shutdown()
        }
    }

    @Test
    @Suppress("LongMethod")
    public fun cancellingOneRequestScopeDoesNotFailCoSubscriberOnSharedDecode333() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val fetchCount = AtomicInt(0)
        val cancelCount = AtomicInt(0)
        val pending = mutableListOf<CoreDataFetcher.DataCallback<in ByteArray>>()
        val core = glideCore {
            dispatchers(dispatchers)
            components {
                registerStringPipeline(
                    registry = this,
                    fetchCount = fetchCount,
                    cancelCount = cancelCount,
                    pendingCallbacks = pending,
                )
            }
        }
        try {
            // 1. Pre-entry scope1.cancel() before advanceUntilIdle() leaves scope2 healthy.
            val scope1 = CoroutineScope(SupervisorJob() + dispatcher)
            val scope2 = CoroutineScope(SupervisorJob() + dispatcher)
            val d1 =
                async(start = CoroutineStart.UNDISPATCHED) {
                    core.execute(
                        imageRequest<String>("pre-entry-shared") {
                            config { override(32, 32) }
                            scope(scope1)
                        }
                    )
                }
            val d2 =
                async(start = CoroutineStart.UNDISPATCHED) {
                    core.execute(
                        imageRequest<String>("pre-entry-shared") {
                            config { override(32, 32) }
                            scope(scope2)
                        }
                    )
                }
            assertEquals(1, core.engine.activeJobCount)
            scope1.cancel()
            advanceUntilIdle()

            assertEquals(1, fetchCount.value)
            assertEquals(1, pending.size)
            pending.removeAt(0).onDataReady("ok-pre-entry".encodeToByteArray())
            advanceUntilIdle()

            assertFailsWith<CancellationException> { d1.await() }
            val ok2 = assertIs<GlideResult.Success<String>>(d2.await())
            assertEquals("ok-pre-entry", ok2.value)
            assertEquals(0, core.engine.activeJobCount)
            assertEquals(0, cancelCount.value)
            ok2.release()

            // 2. Mid-decode scope3.cancel() detaches only caller 3 while caller 4 succeeds.
            val scope3 = CoroutineScope(SupervisorJob() + dispatcher)
            val scope4 = CoroutineScope(SupervisorJob() + dispatcher)
            val d3 =
                async(start = CoroutineStart.UNDISPATCHED) {
                    core.execute(
                        imageRequest<String>("mid-decode-shared") {
                            config { override(32, 32) }
                            scope(scope3)
                        }
                    )
                }
            val d4 =
                async(start = CoroutineStart.UNDISPATCHED) {
                    core.execute(
                        imageRequest<String>("mid-decode-shared") {
                            config { override(32, 32) }
                            scope(scope4)
                        }
                    )
                }
            advanceUntilIdle()
            assertEquals(1, pending.size)
            assertEquals(1, core.engine.activeJobCount)

            scope3.cancel()
            assertEquals(1, core.engine.activeJobCount)
            assertEquals(0, cancelCount.value)

            pending.removeAt(0).onDataReady("ok-mid-decode".encodeToByteArray())
            advanceUntilIdle()

            assertFailsWith<CancellationException> { d3.await() }
            val ok4 = assertIs<GlideResult.Success<String>>(d4.await())
            assertEquals("ok-mid-decode", ok4.value)
            assertEquals(0, core.engine.activeJobCount)
            ok4.release()
            scope2.cancel()
            scope4.cancel()
        } finally {
            core.shutdown()
        }
    }

    @Test
    public fun shutdownCancellingEngineScopeFailsCleanlyWithoutHangingOrStranding333() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val pending = mutableListOf<CoreDataFetcher.DataCallback<in ByteArray>>()
        val fetchCount = AtomicInt(0)
        val core = glideCore {
            dispatchers(dispatchers)
            components {
                registerStringPipeline(
                    registry = this,
                    fetchCount = fetchCount,
                    pendingCallbacks = pending,
                )
            }
        }
        val inFlight =
            async(start = CoroutineStart.UNDISPATCHED) {
                core.execute(
                    imageRequest<String>("inflight-shutdown") { config { override(16, 16) } }
                )
            }
        advanceUntilIdle()
        assertEquals(1, pending.size)
        assertEquals(1, core.engine.activeJobCount)

        core.shutdown()
        advanceUntilIdle()
        assertIs<GlideResult.Failure>(inFlight.await())
        assertEquals(0, core.engine.activeJobCount)

        val postShutdown =
            core.execute(imageRequest<String>("post-shutdown") { config { override(16, 16) } })
        assertIs<GlideResult.Failure>(postShutdown)
        assertEquals(0, core.engine.activeJobCount)
        assertEquals(1, fetchCount.value)
    }
}
