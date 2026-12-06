package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.concurrent.AtomicInt
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreDataSource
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

    private companion object {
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
