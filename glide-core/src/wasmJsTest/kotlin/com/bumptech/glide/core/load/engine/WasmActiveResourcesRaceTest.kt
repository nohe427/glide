package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.concurrent.AtomicInt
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
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

public class WasmActiveResourcesRaceTest {
    private class WasmTestResource(
        private val value: String,
        override val size: Int = RESOURCE_BYTES,
    ) : CoreResource<String> {
        var recycleCount: Int = 0
            private set

        override val resourceClass: KClass<String> = String::class

        override fun get(): String = value

        override fun recycle() {
            recycleCount++
        }
    }

    private class RecordingCallback : CoreResourceCallback {
        override val lock: ReentrantLock = ReentrantLock()
        var resource: CoreResource<*>? = null
        var readyCount: Int = 0

        override fun onResourceReady(
            resource: CoreResource<*>,
            dataSource: CoreDataSource,
            isLoadedFromAlternateCacheKey: Boolean,
        ) {
            readyCount++
            this.resource = resource
        }

        override fun onLoadFailed(e: CoreGlideException) {
            // No-op in test.
        }
    }

    private fun createRegistry(fetchCount: AtomicInt): CoreRegistry =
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
                                            callback.onDataReady("wasm:$model".encodeToByteArray())
                                        }

                                        override fun cleanup() {
                                            // No-op.
                                        }

                                        override fun cancel() {
                                            // No-op.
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
                        // No-op.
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
                    ): CoreResource<String> = WasmTestResource(source.decodeToString())
                },
            )
        }

    private fun loadReplacement(
        engine: CoreEngine,
        registry: CoreRegistry,
        model: String,
        callback: CoreResourceCallback,
    ): CoreEngine.JobHandle? =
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
            callback = callback,
            callbackExecutor = CoreCallbackExecutor.DIRECT,
            scope = CoroutineScope(Dispatchers.Unconfined),
        )

    private fun createUnconfinedEngine(memoryCache: LruCoreMemoryCache): CoreEngine {
        val dispatchers =
            GlideDispatchers(
                diskDispatcher = Dispatchers.Unconfined,
                sourceDispatcher = Dispatchers.Unconfined,
                sourceUnlimitedDispatcher = Dispatchers.Unconfined,
                animationDispatcher = Dispatchers.Unconfined,
            )
        return CoreEngine(
            memoryCache = memoryCache,
            diskCache = NoOpDiskCache(),
            dispatchers = dispatchers,
        )
    }

    @Test
    public fun wasmActiveResourcesPreservesReplacementDuringReleaseLoadRace() {
        val memoryCache = LruCoreMemoryCache(size = CACHE_BYTES)
        val engine = createUnconfinedEngine(memoryCache)
        try {
            val model = "wasm-race-model"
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
            val registry = createRegistry(AtomicInt(0))
            val cb2 = RecordingCallback()
            val r1Raw = WasmTestResource("wasm-stale-r1")

            val r1 =
                CoreEngineResource(
                    resource = r1Raw,
                    isMemoryCacheable = true,
                    isRecyclable = true,
                    key = key,
                    listener =
                        CoreEngineResource.ResourceListener { k, res ->
                            val handle = loadReplacement(engine, registry, model, cb2)
                            assertNotNull(handle)
                            assertEquals(1, cb2.readyCount)
                            engine.onResourceReleased(k, res)
                        },
                )
            r1.acquire()
            engine.activeResources.activate(key, r1)
            engine.release(r1)

            val r2 = cb2.resource as CoreEngineResource<*>
            assertSame(r2, engine.activeResources.get(key))
            assertEquals(0L, memoryCache.currentSize)
            assertEquals(1, r1Raw.recycleCount)
            val hit = engine.tryLoadFromMemory(key)
            assertSame(r2, hit)
            engine.release(hit!!)
            engine.release(r2)
            assertEquals(RESOURCE_BYTES.toLong(), memoryCache.currentSize)
        } finally {
            engine.shutdown()
        }
    }

    private companion object {
        private const val TARGET_DIM = 64
        private const val RESOURCE_BYTES = 64
        private const val CACHE_BYTES = 4096L
    }
}
