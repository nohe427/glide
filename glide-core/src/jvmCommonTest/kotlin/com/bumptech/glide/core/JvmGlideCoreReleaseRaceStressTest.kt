package com.bumptech.glide.core

import com.bumptech.glide.core.concurrent.AtomicInt
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreEncoder
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.signature.CoreObjectKey
import java.util.concurrent.Executors
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okio.BufferedSink

class JvmGlideCoreReleaseRaceStressTest {
    private class BytePayloadResource(
        private val value: String,
        override val size: Int = PAYLOAD_BYTES,
        private val onRecycle: (String) -> Unit = {},
    ) : CoreResource<String> {
        override val resourceClass: KClass<String> = String::class

        override fun get(): String = value

        override fun recycle() {
            onRecycle(value)
        }
    }

    @Test
    fun executeReleaseFollowedByClearMemoryLeavesMemoryCacheEmptyAcrossStressIterations() {
        val workerPool = Executors.newFixedThreadPool(WORKER_THREADS)
        val workerDispatcher = workerPool.asCoroutineDispatcher()
        val dispatchers = createDispatchers(workerDispatcher)
        val memoryCache = LruCoreMemoryCache(size = CACHE_BYTES)
        val glideCore =
            GlideCore.Builder()
                .memoryCache(memoryCache)
                .dispatchers(dispatchers)
                .components { registerFastStringPipeline(this) }
                .build()

        try {
            repeat(STRESS_ITERATIONS) { iteration ->
                val request = ImageRequest.Builder("race-key-$iteration", String::class).build()
                runBlocking {
                    val result = glideCore.execute(request)
                    val success = assertIs<GlideResult.Success<String>>(result)
                    assertEquals(CoreDataSource.REMOTE, success.dataSource)
                    success.release()
                }
                glideCore.clearMemory()
                assertEquals(
                    0L,
                    glideCore.memoryCache.currentSize,
                    "Memory cache leaked residual bytes after release()+clearMemory() at " +
                        "iteration $iteration",
                )
            }
        } finally {
            glideCore.shutdown()
            workerPool.shutdownNow()
        }
    }

    @Test
    fun preloadAndNonCacheableReleaseLeaveConsistentCacheAndRecycleStateAcrossIterations() {
        val workerPool = Executors.newFixedThreadPool(WORKER_THREADS)
        val workerDispatcher = workerPool.asCoroutineDispatcher()
        val dispatchers = createDispatchers(workerDispatcher)
        val memoryCache = LruCoreMemoryCache(size = CACHE_BYTES)
        val recycledCount = AtomicInt(0)
        val glideCore =
            GlideCore.Builder()
                .memoryCache(memoryCache)
                .dispatchers(dispatchers)
                .components {
                    registerFastStringPipeline(
                        this,
                        onRecycle = { value ->
                            if (value.startsWith("img:ephemeral-race-")) {
                                recycledCount.incrementAndGet()
                            }
                        },
                    )
                }
                .build()

        try {
            repeat(HALF_STRESS_ITERATIONS) { iteration ->
                val cacheableReq =
                    ImageRequest.Builder("preload-race-$iteration", String::class).build()
                runBlocking { glideCore.preload(cacheableReq) }
                assertEquals(
                    PAYLOAD_BYTES.toLong(),
                    glideCore.memoryCache.currentSize,
                    "Expected preload() to cache resource at iteration $iteration",
                )
                glideCore.clearMemory()
                assertEquals(
                    0L,
                    glideCore.memoryCache.currentSize,
                    "Memory cache leaked bytes after preload()+clearMemory() at $iteration",
                )

                val nonCacheableReq =
                    ImageRequest.Builder("ephemeral-race-$iteration", String::class)
                        .config { skipMemoryCache(true) }
                        .build()
                val beforeRecycles = recycledCount.value
                runBlocking {
                    val result = glideCore.execute(nonCacheableReq)
                    val success = assertIs<GlideResult.Success<String>>(result)
                    success.release()
                }
                assertEquals(
                    beforeRecycles + 1,
                    recycledCount.value,
                    "Non-cacheable resource must recycle synchronously on release() at $iteration",
                )
            }
        } finally {
            glideCore.shutdown()
            workerPool.shutdownNow()
        }
    }

    @Test
    fun loadFlowAndSharedMultiCallerExecuteLeaveMemoryCacheEmptyAfterClearMemory() {
        val workerPool = Executors.newFixedThreadPool(WORKER_THREADS)
        val workerDispatcher = workerPool.asCoroutineDispatcher()
        val dispatchers = createDispatchers(workerDispatcher)
        val memoryCache = LruCoreMemoryCache(size = CACHE_BYTES)
        val glideCore =
            GlideCore.Builder()
                .memoryCache(memoryCache)
                .dispatchers(dispatchers)
                .components { registerFastStringPipeline(this) }
                .build()

        try {
            repeat(HALF_STRESS_ITERATIONS) { iteration ->
                val flowReq = ImageRequest.Builder("flow-race-$iteration", String::class).build()
                runBlocking {
                    val states = glideCore.loadFlow(flowReq).take(2).toList()
                    assertEquals(2, states.size)
                    assertIs<LoadState.Success<String>>(states[1])
                }
                glideCore.clearMemory()
                assertEquals(
                    0L,
                    glideCore.memoryCache.currentSize,
                    "Memory cache leaked bytes after loadFlow()+clearMemory() at $iteration",
                )

                val sharedReq =
                    ImageRequest.Builder("shared-race-$iteration", String::class).build()
                runBlocking(Dispatchers.Default) {
                    val results =
                        listOf(
                                async { glideCore.execute(sharedReq) },
                                async { glideCore.execute(sharedReq) },
                            )
                            .awaitAll()
                    for (res in results) {
                        assertIs<GlideResult.Success<String>>(res).release()
                    }
                }
                glideCore.clearMemory()
                assertEquals(
                    0L,
                    glideCore.memoryCache.currentSize,
                    "Memory cache leaked bytes after shared execute()+clearMemory() at $iteration",
                )
            }
        } finally {
            glideCore.shutdown()
            workerPool.shutdownNow()
        }
    }

    private fun createDispatchers(
        workerDispatcher: kotlinx.coroutines.CoroutineDispatcher
    ): GlideDispatchers =
        GlideDispatchers(
            diskDispatcher = workerDispatcher,
            sourceDispatcher = workerDispatcher,
            sourceUnlimitedDispatcher = workerDispatcher,
            animationDispatcher = workerDispatcher,
            diskConcurrency = WORKER_THREADS,
            sourceConcurrency = WORKER_THREADS,
        )

    private fun registerFastStringPipeline(
        registry: CoreRegistry,
        onRecycle: (String) -> Unit = {},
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
                                        callback.onDataReady("img:$model".encodeToByteArray())
                                    }

                                    override fun cleanup() {
                                        // No-op in stress fetcher.
                                    }

                                    override fun cancel() {
                                        // No-op in stress fetcher.
                                    }

                                    override val dataClass: KClass<ByteArray> = ByteArray::class
                                    override val dataSource: CoreDataSource = CoreDataSource.REMOTE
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
                    BytePayloadResource(source.decodeToString(), onRecycle = onRecycle)
            },
        )
    }

    private companion object {
        private const val WORKER_THREADS = 2
        private const val CACHE_BYTES = 1024L * 1024L
        private const val PAYLOAD_BYTES = 384
        private const val STRESS_ITERATIONS = 1000
        private const val HALF_STRESS_ITERATIONS = 500
    }
}
