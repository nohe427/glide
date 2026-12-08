package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.concurrent.ReentrantLock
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
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel

class JvmCoreEngine289RaceTest {
    private class PayloadResource(private val payload: String) : CoreResource<String> {
        override val resourceClass: KClass<String> = String::class

        override fun get(): String = payload

        override val size: Int = 16

        override fun recycle() = Unit
    }

    @Test
    @Suppress("LongMethod", "TooGenericExceptionCaught")
    fun nonCacheableCancelAndConcurrentLoadRaceNeverThrowsReleasedJob289() {
        val workerExecutor = Executors.newFixedThreadPool(WORKER_THREADS)
        val coroutineDispatcher = workerExecutor.asCoroutineDispatcher()
        val dispatchers =
            GlideDispatchers(
                diskDispatcher = coroutineDispatcher,
                sourceDispatcher = coroutineDispatcher,
                sourceUnlimitedDispatcher = coroutineDispatcher,
                animationDispatcher = coroutineDispatcher,
            )
        val engine =
            CoreEngine(
                memoryCache = LruCoreMemoryCache(size = STRESS_CACHE_BYTES),
                diskCache = NoOpDiskCache(),
                dispatchers = dispatchers,
            )
        val scope = CoroutineScope(SupervisorJob() + coroutineDispatcher)
        val registry = createStressRegistry()
        val driverPool = Executors.newFixedThreadPool(WORKER_THREADS)
        val failure = AtomicReference<Throwable?>(null)
        val startGate = CountDownLatch(1)
        val doneLatch = CountDownLatch(WORKER_THREADS)

        try {
            for (t in 0 until WORKER_THREADS) {
                driverPool.execute {
                    try {
                        startGate.await()
                        runIterations(engine, registry, scope)
                    } catch (tError: Throwable) {
                        failure.compareAndSet(null, tError)
                    } finally {
                        doneLatch.countDown()
                    }
                }
            }

            startGate.countDown()
            assertTrue(doneLatch.await(STRESS_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            assertNull(failure.get(), "Unexpected #289 race failure: ${failure.get()}")
        } finally {
            scope.cancel()
            driverPool.shutdownNow()
            workerExecutor.shutdownNow()
            engine.shutdown()
        }
    }

    private fun runIterations(engine: CoreEngine, registry: CoreRegistry, scope: CoroutineScope) {
        for (i in 0 until STRESS_ITERATIONS) {
            val model = "uncacheable-289-${i % 2}"
            val requestLock = ReentrantLock()
            val held = AtomicReference<CoreResource<*>?>(null)
            val cb =
                object : CoreResourceCallback {
                    override val lock: ReentrantLock = requestLock

                    override fun onResourceReady(
                        resource: CoreResource<*>,
                        dataSource: CoreDataSource,
                        isLoadedFromAlternateCacheKey: Boolean,
                    ) {
                        held.set(resource)
                    }

                    override fun onLoadFailed(e: CoreGlideException) = Unit
                }
            val handle =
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
                    isMemoryCacheable = false,
                    useUnlimitedSourcePool = false,
                    useAnimationPool = false,
                    onlyRetrieveFromCache = false,
                    callback = cb,
                    callbackExecutor = CoreCallbackExecutor.DIRECT,
                    scope = scope,
                )
            if (handle != null && i % 2 == 0) {
                handle.cancel()
            }
            held.getAndSet(null)?.let { engine.release(it) }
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
                            ): CoreModelLoader.LoadData<ByteArray> =
                                CoreModelLoader.LoadData(
                                    CoreObjectKey(model),
                                    object : CoreDataFetcher<ByteArray> {
                                        override fun loadData(
                                            priority: CorePriority,
                                            callback: CoreDataFetcher.DataCallback<in ByteArray>,
                                        ) = callback.onDataReady("data:$model".encodeToByteArray())

                                        override fun cleanup() = Unit

                                        override fun cancel() = Unit

                                        override val dataClass: KClass<ByteArray> = ByteArray::class

                                        override val dataSource: CoreDataSource =
                                            CoreDataSource.REMOTE
                                    },
                                )

                            override fun handles(model: String): Boolean = true
                        }

                    override fun teardown() = Unit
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

    private companion object {
        private const val WORKER_THREADS = 4
        private const val STRESS_ITERATIONS = 120
        private const val STRESS_CACHE_BYTES = 64L * 1024L
        private const val STRESS_TIMEOUT_SECONDS = 15L
        private const val TARGET_DIM = 64
    }
}
