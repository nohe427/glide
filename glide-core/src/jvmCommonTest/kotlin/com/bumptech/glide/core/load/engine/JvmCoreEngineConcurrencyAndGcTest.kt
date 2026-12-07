package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.concurrent.AtomicInt
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.cache.CoreMemoryCache
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.engine.cache.NoOpDiskCache
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.signature.CoreEmptySignature
import com.bumptech.glide.core.signature.CoreObjectKey
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel

class JvmCoreEngineConcurrencyAndGcTest {
    private class PayloadResource(private val payload: String) : CoreResource<String> {
        override val resourceClass: KClass<String> = String::class

        override fun get(): String = payload

        override val size: Int = 16

        override fun recycle() {
            // No-op test resource.
        }
    }

    private class TrackedPayloadResource(
        private val payload: String,
        override val size: Int = TRACKED_SIZE,
    ) : CoreResource<String> {
        val recycleCount = AtomicInt(0)

        override val resourceClass: KClass<String> = String::class

        override fun get(): String = payload

        override fun recycle() {
            recycleCount.incrementAndGet()
        }
    }

    private class RecordingCallback : CoreResourceCallback {
        override val lock: ReentrantLock = ReentrantLock()
        val readyLatch = CountDownLatch(1)
        val resourceRef = AtomicReference<CoreResource<*>?>(null)

        override fun onResourceReady(
            resource: CoreResource<*>,
            dataSource: CoreDataSource,
            isLoadedFromAlternateCacheKey: Boolean,
        ) {
            resourceRef.set(resource)
            readyLatch.countDown()
        }

        override fun onLoadFailed(e: CoreGlideException) {
            readyLatch.countDown()
        }
    }

    @Test
    @Suppress("ExplicitGarbageCollectionCall")
    fun activeResourcesReclaimsGarbageCollectedCacheableResourceViaReferenceQueue() {
        val reclaimedLatch = CountDownLatch(1)
        val reclaimedResource = AtomicReference<CoreEngineResource<*>?>(null)
        val listener =
            CoreEngineResource.ResourceListener { _, resource ->
                reclaimedResource.set(resource)
                reclaimedLatch.countDown()
            }

        val activeResources =
            CoreActiveResources(isActiveResourceRetentionAllowed = true, listener = listener)
        try {
            val key = CoreObjectKey("gc-reclaim-key")
            val underlying = PayloadResource("retained-payload")

            fun activateTransient() {
                val transient =
                    CoreEngineResource(
                        resource = underlying,
                        isMemoryCacheable = true,
                        isRecyclable = true,
                        key = key,
                        listener = listener,
                    )
                transient.acquire()
                activeResources.activate(key, transient)
            }

            activateTransient()

            var reclaimed = false
            for (attempt in 0 until GC_MAX_ATTEMPTS) {
                System.gc()
                if (reclaimedLatch.await(GC_POLL_MILLIS, TimeUnit.MILLISECONDS)) {
                    reclaimed = true
                    break
                }
            }

            assertTrue(reclaimed, "Expected ReferenceQueue reaper to reclaim GC'd active resource")
            val wrapped = assertNotNull(reclaimedResource.get())
            assertEquals("retained-payload", wrapped.get())
            assertTrue(wrapped.isMemoryCacheable)
            assertFalse(wrapped.isRecyclable, "Reclaimed resource must have isRecyclable = false")
            assertNull(activeResources.get(key))
        } finally {
            activeResources.shutdown()
        }
    }

    @Test
    @Suppress("LongMethod", "TooGenericExceptionCaught")
    fun concurrentLoadCancelAndCallbackDeliveryPreservesLockOrderWithoutDeadlockB136032534() {
        val workerExecutor = Executors.newFixedThreadPool(WORKER_THREADS)
        val callbackPool = Executors.newFixedThreadPool(WORKER_THREADS)
        val callbackExecutor = CoreCallbackExecutor { action -> callbackPool.execute(action) }
        val coroutineDispatcher = workerExecutor.asCoroutineDispatcher()
        val dispatchers =
            GlideDispatchers(
                diskDispatcher = coroutineDispatcher,
                sourceDispatcher = coroutineDispatcher,
                sourceUnlimitedDispatcher = coroutineDispatcher,
                animationDispatcher = coroutineDispatcher,
                diskConcurrency = 2,
                sourceConcurrency = WORKER_THREADS,
            )
        val memoryCache = LruCoreMemoryCache(size = STRESS_CACHE_BYTES)
        val engine =
            CoreEngine(
                memoryCache = memoryCache,
                diskCache = NoOpDiskCache(),
                dispatchers = dispatchers,
            )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val registry = createStressRegistry()

        val failures = AtomicReference<Throwable?>(null)
        val completedOperations = AtomicInt(0)
        val startGate = CountDownLatch(1)
        val doneLatch = CountDownLatch(STRESS_DRIVER_THREADS)
        val driverPool = Executors.newFixedThreadPool(STRESS_DRIVER_THREADS)

        try {
            for (t in 0 until STRESS_DRIVER_THREADS) {
                driverPool.execute {
                    try {
                        startGate.await()
                        runStressIterations(
                            threadIndex = t,
                            engine = engine,
                            registry = registry,
                            callbackExecutor = callbackExecutor,
                            scope = scope,
                            completedOperations = completedOperations,
                        )
                    } catch (tError: Throwable) {
                        failures.compareAndSet(null, tError)
                    } finally {
                        doneLatch.countDown()
                    }
                }
            }

            startGate.countDown()
            assertTrue(
                doneLatch.await(STRESS_TIMEOUT_SECONDS, TimeUnit.SECONDS),
                "Stress test timed out — possible deadlock under b/136032534 lock hierarchy",
            )
            assertNull(
                failures.get(),
                "Unexpected failure during concurrency stress test: ${failures.get()}",
            )
            assertEquals(STRESS_DRIVER_THREADS * STRESS_ITERATIONS, completedOperations.value)
        } finally {
            scope.cancel()
            driverPool.shutdownNow()
            callbackPool.shutdownNow()
            workerExecutor.shutdownNow()
            engine.shutdown()
        }
    }

    private fun runStressIterations(
        threadIndex: Int,
        engine: CoreEngine,
        registry: CoreRegistry,
        callbackExecutor: CoreCallbackExecutor,
        scope: CoroutineScope,
        completedOperations: AtomicInt,
    ) {
        for (i in 0 until STRESS_ITERATIONS) {
            val model = "stress-key-${(threadIndex + i) % KEY_SPACE_SIZE}"
            val requestLock = ReentrantLock()
            val held = AtomicReference<CoreResource<*>?>(null)
            val cb = createStressCallback(engine, i, requestLock, held)

            val handle =
                requestLock.withLock {
                    engine.load(
                        registry = registry,
                        model = model,
                        signature = CoreEmptySignature,
                        width = TARGET_DIM,
                        height = TARGET_DIM,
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
                        callback = cb,
                        callbackExecutor = callbackExecutor,
                        scope = scope,
                    )
                }

            if (handle != null && i % 2 == 0) {
                requestLock.withLock { handle.cancel() }
            }

            held.getAndSet(null)?.let { engine.release(it) }
            completedOperations.incrementAndGet()
        }
    }

    private fun createStressCallback(
        engine: CoreEngine,
        iteration: Int,
        requestLock: ReentrantLock,
        held: AtomicReference<CoreResource<*>?>,
    ): CoreResourceCallback =
        object : CoreResourceCallback {
            override val lock: ReentrantLock = requestLock

            override fun onResourceReady(
                resource: CoreResource<*>,
                dataSource: CoreDataSource,
                isLoadedFromAlternateCacheKey: Boolean,
            ) {
                val nestedKey =
                    CoreEngineKey(
                        model = "stress-key-${(iteration + 1) % KEY_SPACE_SIZE}",
                        signature = CoreEmptySignature,
                        width = TARGET_DIM,
                        height = TARGET_DIM,
                        resourceClass = String::class,
                        transcodeClass = String::class,
                        transformations = emptyMap(),
                        options = CoreOptions(),
                    )
                engine.tryLoadFromMemory(nestedKey)?.let { engine.release(it) }
                held.set(resource)
            }

            override fun onLoadFailed(e: CoreGlideException) {
                // Ignored in stress test.
            }
        }

    private fun createStressRegistry(): CoreRegistry =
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
                                            callback.onDataReady("data:$model".encodeToByteArray())
                                        }

                                        override fun cleanup() {
                                            // No-op in stress fetcher.
                                        }

                                        override fun cancel() {
                                            // No-op in stress fetcher.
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
                        // No-op in stress factory.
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
                    ): CoreResource<String> = PayloadResource(source.decodeToString())
                },
            )
        }

    @Test
    @Suppress("LongMethod")
    fun unconfinedScopeOnLoadFailedDoesNotHoldEngineLockAcrossThreads() {
        val unconfinedDispatchers =
            GlideDispatchers(
                diskDispatcher = Dispatchers.Unconfined,
                sourceDispatcher = Dispatchers.Unconfined,
                sourceUnlimitedDispatcher = Dispatchers.Unconfined,
                animationDispatcher = Dispatchers.Unconfined,
            )
        val engine =
            CoreEngine(
                memoryCache = LruCoreMemoryCache(size = STRESS_CACHE_BYTES),
                diskCache = NoOpDiskCache(),
                dispatchers = unconfinedDispatchers,
            )
        val probePool = Executors.newSingleThreadExecutor()
        try {
            val scope = CoroutineScope(Dispatchers.Unconfined)
            var otherThreadAcquiredEngineLock = false
            val cb =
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
                        // If engineLock were still held on this thread, a second thread calling
                        // engine.tryLoadFromMemory() would deadlock until timeout!
                        val latch = CountDownLatch(1)
                        probePool.execute {
                            engine.tryLoadFromMemory(CoreObjectKey("probe"))
                            latch.countDown()
                        }
                        otherThreadAcquiredEngineLock =
                            latch.await(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    }
                }

            engine.load(
                registry = CoreRegistry(),
                model = "unconfined-miss",
                signature = CoreEmptySignature,
                width = TARGET_DIM,
                height = TARGET_DIM,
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
                callback = cb,
                callbackExecutor = CoreCallbackExecutor.DIRECT,
                scope = scope,
            )

            assertTrue(
                otherThreadAcquiredEngineLock,
                "engineLock must be released BEFORE CoreResourceCallback.onLoadFailed runs",
            )
        } finally {
            probePool.shutdownNow()
            engine.shutdown()
        }
    }

    @Test
    @Suppress("LongMethod")
    fun multithreadedReleaseLoadRacePreservesReplacementAndMemoryCache5782() {
        runMultithreadedReleaseLoadRace(releaseReplacementBeforeStaleResumes = false)
        runMultithreadedReleaseLoadRace(releaseReplacementBeforeStaleResumes = true)
    }

    @Suppress("LongMethod")
    private fun runMultithreadedReleaseLoadRace(releaseReplacementBeforeStaleResumes: Boolean) {
        val workerExecutor = Executors.newSingleThreadExecutor()
        val coroutineDispatcher = workerExecutor.asCoroutineDispatcher()
        val dispatchers =
            GlideDispatchers(
                diskDispatcher = coroutineDispatcher,
                sourceDispatcher = coroutineDispatcher,
                sourceUnlimitedDispatcher = coroutineDispatcher,
                animationDispatcher = coroutineDispatcher,
            )
        val memoryCache = LruCoreMemoryCache(size = STRESS_CACHE_BYTES)
        val engine =
            CoreEngine(
                memoryCache = memoryCache,
                diskCache = NoOpDiskCache(),
                dispatchers = dispatchers,
            )
        val scope = CoroutineScope(SupervisorJob() + coroutineDispatcher)
        val releaserPool = Executors.newSingleThreadExecutor()
        try {
            val model =
                if (releaseReplacementBeforeStaleResumes) {
                    "mt-race-cached-r2"
                } else {
                    "mt-race-active-r2"
                }
            val key =
                CoreEngineKey(
                    model = model,
                    signature = CoreEmptySignature,
                    width = TARGET_DIM,
                    height = TARGET_DIM,
                    resourceClass = String::class,
                    transcodeClass = String::class,
                    transformations = emptyMap(),
                    options = CoreOptions(),
                )
            val r1Raw = TrackedPayloadResource("stale-r1")
            val beforeOnResourceReleased = CountDownLatch(1)
            val proceedOnResourceReleased = CountDownLatch(1)
            val releaseFinished = CountDownLatch(1)

            val r1 =
                CoreEngineResource(
                    resource = r1Raw,
                    isMemoryCacheable = true,
                    isRecyclable = true,
                    key = key,
                    listener =
                        CoreEngineResource.ResourceListener { k, res ->
                            beforeOnResourceReleased.countDown()
                            assertTrue(
                                proceedOnResourceReleased.await(
                                    PROBE_TIMEOUT_SECONDS,
                                    TimeUnit.SECONDS,
                                )
                            )
                            engine.onResourceReleased(k, res)
                        },
                )
            r1.acquire()
            engine.activeResources.activate(key, r1)

            // Thread 1 drops r1's refcount to 0 and pauses before entering onResourceReleased.
            releaserPool.execute {
                engine.release(r1)
                releaseFinished.countDown()
            }
            assertTrue(beforeOnResourceReleased.await(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            assertEquals(0, r1.acquiredCount)

            // Thread 2 (test thread) loads the same key -> #5782 miss -> decodes & activates r2.
            val registry = createStressRegistry()
            val cb2 = RecordingCallback()
            engine.load(
                registry = registry,
                model = model,
                signature = CoreEmptySignature,
                width = TARGET_DIM,
                height = TARGET_DIM,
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
                scope = scope,
            )
            assertTrue(cb2.readyLatch.await(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            val r2 = assertNotNull(cb2.resourceRef.get()) as CoreEngineResource<*>
            assertSame(r2, engine.activeResources.get(key))

            if (releaseReplacementBeforeStaleResumes) {
                engine.release(r2)
                assertNull(engine.activeResources.get(key))
                assertEquals(r2.size.toLong(), memoryCache.currentSize)
            }

            // Resume Thread 1 into synchronized CoreEngine.onResourceReleased(key, r1).
            proceedOnResourceReleased.countDown()
            assertTrue(releaseFinished.await(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS))

            assertEquals(1, r1Raw.recycleCount.value)
            if (releaseReplacementBeforeStaleResumes) {
                assertEquals(r2.size.toLong(), memoryCache.currentSize)
                val cachedHit = engine.tryLoadFromMemory(key)
                assertSame(r2, cachedHit)
                engine.release(cachedHit!!)
            } else {
                assertSame(r2, engine.activeResources.get(key))
                assertEquals(0L, memoryCache.currentSize)
                val activeHit = engine.tryLoadFromMemory(key)
                assertSame(r2, activeHit)
                engine.release(activeHit!!)
                engine.release(r2)
                val cachedHit = engine.tryLoadFromMemory(key)
                assertSame(r2, cachedHit)
                engine.release(cachedHit!!)
            }
        } finally {
            scope.cancel()
            releaserPool.shutdownNow()
            workerExecutor.shutdownNow()
            engine.shutdown()
        }
    }

    @Test
    @Suppress("ExplicitGarbageCollectionCall", "LongMethod")
    fun multithreadedGcReaperRacePreservesReplacementInActiveResourcesAndMemoryCache() {
        runGcReaperRace(releaseReplacementBeforeReaperResumes = false)
        runGcReaperRace(releaseReplacementBeforeReaperResumes = true)
    }

    @Suppress("ExplicitGarbageCollectionCall", "LongMethod")
    private fun runGcReaperRace(releaseReplacementBeforeReaperResumes: Boolean) {
        val workerExecutor = Executors.newSingleThreadExecutor()
        val coroutineDispatcher = workerExecutor.asCoroutineDispatcher()
        val dispatchers =
            GlideDispatchers(
                diskDispatcher = coroutineDispatcher,
                sourceDispatcher = coroutineDispatcher,
                sourceUnlimitedDispatcher = coroutineDispatcher,
                animationDispatcher = coroutineDispatcher,
            )
        val memoryCache = LruCoreMemoryCache(size = STRESS_CACHE_BYTES)
        val scope = CoroutineScope(SupervisorJob() + coroutineDispatcher)

        val model =
            if (releaseReplacementBeforeReaperResumes) {
                "gc-reaper-race-cached-r2"
            } else {
                "gc-reaper-race-active-r2"
            }
        val key =
            CoreEngineKey(
                model = model,
                signature = CoreEmptySignature,
                width = TARGET_DIM,
                height = TARGET_DIM,
                resourceClass = String::class,
                transcodeClass = String::class,
                transformations = emptyMap(),
                options = CoreOptions(),
            )

        val reaperAtListener = CountDownLatch(1)
        val proceedReaper = CountDownLatch(1)
        val reaperCompleted = CountDownLatch(1)
        val intercepted = AtomicBoolean(false)
        lateinit var engine: CoreEngine

        val activeResources =
            CoreActiveResources(
                isActiveResourceRetentionAllowed = true,
                listener =
                    CoreEngineResource.ResourceListener { k, resource ->
                        if (
                            k == key &&
                                !resource.isRecyclable &&
                                intercepted.compareAndSet(false, true)
                        ) {
                            reaperAtListener.countDown()
                            assertTrue(proceedReaper.await(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
                            engine.onResourceReleased(k, resource)
                            reaperCompleted.countDown()
                        } else {
                            engine.onResourceReleased(k, resource)
                        }
                    },
            )
        engine =
            CoreEngine(
                memoryCache = memoryCache,
                diskCache = NoOpDiskCache(),
                dispatchers = dispatchers,
                activeResources = activeResources,
            )

        try {
            val retained1 = TrackedPayloadResource("gc-retained-1")
            fun activateTransient() {
                val transient =
                    CoreEngineResource(
                        resource = retained1,
                        isMemoryCacheable = true,
                        isRecyclable = true,
                        key = key,
                        listener = engine,
                    )
                transient.acquire()
                activeResources.activate(key, transient)
            }
            activateTransient()

            var reclaimed = false
            for (attempt in 0 until GC_MAX_ATTEMPTS) {
                System.gc()
                if (reaperAtListener.await(GC_POLL_MILLIS, TimeUnit.MILLISECONDS)) {
                    reclaimed = true
                    break
                }
            }
            assertTrue(reclaimed, "Expected reaperThread to enter listener for GC'd resource")

            // While reaperThread is paused after cleanupActiveReference dropped its lock,
            // load a replacement r2 for the same key.
            val registry = createStressRegistry()
            val cb2 = RecordingCallback()
            engine.load(
                registry = registry,
                model = model,
                signature = CoreEmptySignature,
                width = TARGET_DIM,
                height = TARGET_DIM,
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
                scope = scope,
            )
            assertTrue(cb2.readyLatch.await(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            val r2 = assertNotNull(cb2.resourceRef.get()) as CoreEngineResource<*>
            assertSame(r2, activeResources.get(key))

            if (releaseReplacementBeforeReaperResumes) {
                engine.release(r2)
                assertNull(activeResources.get(key))
                assertEquals(r2.size.toLong(), memoryCache.currentSize)
            }

            // Let reaperThread proceed into engine.onResourceReleased(key, newResource1).
            proceedReaper.countDown()
            assertTrue(reaperCompleted.await(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS))

            assertEquals(0, retained1.recycleCount.value)
            if (releaseReplacementBeforeReaperResumes) {
                assertEquals(r2.size.toLong(), memoryCache.currentSize)
                val cachedHit = engine.tryLoadFromMemory(key)
                assertSame(r2, cachedHit)
                engine.release(cachedHit!!)
            } else {
                assertSame(r2, activeResources.get(key))
                assertEquals(0L, memoryCache.currentSize)
                val activeHit = engine.tryLoadFromMemory(key)
                assertSame(r2, activeHit)
                engine.release(activeHit!!)
                engine.release(r2)
                val cachedHit = engine.tryLoadFromMemory(key)
                assertSame(r2, cachedHit)
                engine.release(cachedHit!!)
            }
        } finally {
            proceedReaper.countDown()
            scope.cancel()
            workerExecutor.shutdownNow()
            engine.shutdown()
        }
    }

    @Test
    @Suppress("LongMethod")
    fun onResourceReleasedHoldsEngineLockWithoutDeadlockingConcurrentMemoryChecks() {
        val enteredPut = CountDownLatch(1)
        val proceedPut = CountDownLatch(1)
        val backingCache = LruCoreMemoryCache(size = STRESS_CACHE_BYTES)
        val blockingCache =
            object : CoreMemoryCache by backingCache {
                override fun put(key: CoreKey, resource: CoreResource<*>?): CoreResource<*>? {
                    enteredPut.countDown()
                    assertTrue(proceedPut.await(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
                    return backingCache.put(key, resource)
                }
            }
        val engine = CoreEngine(memoryCache = blockingCache)
        val releasePool = Executors.newSingleThreadExecutor()
        val probeCompleted = CountDownLatch(1)
        try {
            val key = CoreObjectKey("lock-proof-key")
            val res =
                CoreEngineResource(
                    resource = PayloadResource("lock-proof"),
                    isMemoryCacheable = true,
                    isRecyclable = true,
                    key = key,
                    listener = engine,
                )
            res.acquire()
            engine.activeResources.activate(key, res)

            val releaseDone = CountDownLatch(1)
            releasePool.execute {
                engine.release(res)
                releaseDone.countDown()
            }
            assertTrue(enteredPut.await(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS))

            val probeThread =
                Thread {
                        engine.tryLoadFromMemory(CoreObjectKey("other-key"))
                        probeCompleted.countDown()
                    }
                    .apply { start() }

            // Wait until probeThread parks waiting on engineLock inside tryLoadFromMemory.
            val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(PROBE_TIMEOUT_SECONDS)
            while (
                probeThread.state != Thread.State.WAITING &&
                    probeThread.state != Thread.State.TIMED_WAITING &&
                    System.nanoTime() < deadlineNanos
            ) {
                Thread.yield()
            }
            assertEquals(
                1L,
                probeCompleted.count,
                "tryLoadFromMemory must block on engineLock while onResourceReleased is running",
            )

            proceedPut.countDown()
            assertTrue(releaseDone.await(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            assertTrue(probeCompleted.await(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            probeThread.join(TimeUnit.SECONDS.toMillis(PROBE_TIMEOUT_SECONDS))
        } finally {
            proceedPut.countDown()
            releasePool.shutdownNow()
            engine.shutdown()
        }
    }

    private companion object {
        private const val TRACKED_SIZE = 64
        private const val GC_MAX_ATTEMPTS = 40
        private const val GC_POLL_MILLIS = 50L
        private const val WORKER_THREADS = 4
        private const val STRESS_DRIVER_THREADS = 8
        private const val STRESS_ITERATIONS = 60
        private const val STRESS_CACHE_BYTES = 64L * 1024L
        private const val STRESS_TIMEOUT_SECONDS = 15L
        private const val PROBE_TIMEOUT_SECONDS = 5L
        private const val KEY_SPACE_SIZE = 6
        private const val TARGET_DIM = 64
    }
}
