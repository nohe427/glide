package com.bumptech.glide.core.registry

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.concurrent.AtomicInt
import com.bumptech.glide.core.load.BufferedSourceEncoder
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreEncoder
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreDecodeHelper
import com.bumptech.glide.core.load.engine.CoreDecodeJob
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.cache.CoreDiskLruCacheWrapper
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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import okio.Path.Companion.toPath
import okio.Source
import okio.buffer
import okio.fakefilesystem.FakeFileSystem

@OptIn(ExperimentalCoroutinesApi::class)
public class DagTypeHierarchyPipelineRegressionTest {
    private class StringResource(private val value: String) : CoreResource<String> {
        override val resourceClass: KClass<String> = String::class

        override fun get(): String = value

        override val size: Int = value.length

        override fun recycle() = Unit
    }

    private interface StreamingRequestModel {
        val id: String
    }

    private class ConcreteStreamingRequestModel(override val id: String) : StreamingRequestModel

    private fun createStreamingRegistry(
        fetchCounter: AtomicInt,
        payloadProvider: (String) -> String,
    ): CoreRegistry =
        CoreRegistry(DagTypeHierarchy(seedBuiltins = true)).apply {
            append(
                StreamingRequestModel::class,
                BufferedSource::class,
                object : CoreModelLoaderFactory<StreamingRequestModel, BufferedSource> {
                    override fun build(
                        multiFactory: CoreMultiModelLoaderFactory
                    ): CoreModelLoader<StreamingRequestModel, BufferedSource> =
                        object : CoreModelLoader<StreamingRequestModel, BufferedSource> {
                            override fun buildLoadData(
                                model: StreamingRequestModel,
                                width: Int,
                                height: Int,
                                options: CoreOptions,
                            ): CoreModelLoader.LoadData<BufferedSource> {
                                val fetcher =
                                    object : CoreDataFetcher<BufferedSource> {
                                        private var openSource: BufferedSource? = null

                                        override fun loadData(
                                            priority: CorePriority,
                                            callback:
                                                CoreDataFetcher.DataCallback<in BufferedSource>,
                                        ) {
                                            fetchCounter.incrementAndGet()
                                            val stream =
                                                (Buffer().writeUtf8(payloadProvider(model.id))
                                                        as Source)
                                                    .buffer()
                                            openSource = stream
                                            callback.onDataReady(stream)
                                        }

                                        override fun cleanup() {
                                            openSource?.close()
                                            openSource = null
                                        }

                                        override fun cancel() = Unit

                                        override val dataClass: KClass<BufferedSource> =
                                            BufferedSource::class

                                        override val dataSource: CoreDataSource =
                                            CoreDataSource.REMOTE
                                    }
                                return CoreModelLoader.LoadData(CoreObjectKey(model.id), fetcher)
                            }

                            override fun handles(model: StreamingRequestModel): Boolean = true
                        }

                    override fun teardown() = Unit
                },
            )
            append(BufferedSource::class, BufferedSourceEncoder())
            append(
                BufferedSource::class,
                String::class,
                object : CoreResourceDecoder<BufferedSource, String> {
                    override fun handles(source: BufferedSource, options: CoreOptions): Boolean =
                        !source.peek().exhausted()

                    override fun decode(
                        source: BufferedSource,
                        width: Int,
                        height: Int,
                        options: CoreOptions,
                    ): CoreResource<String> = StringResource(source.readUtf8())
                },
            )
        }

    @Test
    public fun streamingRealBufferedSourceAndOkioDiskCacheSnapshotDecodeEndToEndWithDagHierarchy() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
            val diskCache =
                CoreDiskLruCacheWrapper(
                    fileSystem = FakeFileSystem(),
                    directory = "/cache".toPath(),
                    maxSize = 1024L * 1024L,
                    dispatcher = dispatcher,
                )
            val fetchCounter = AtomicInt(0)
            val registry = createStreamingRegistry(fetchCounter) { id -> "streamed:$id" }

            suspend fun runDecode(
                model: Any,
                strategy: CoreDiskCacheStrategy,
                onlyRetrieveFromCache: Boolean = false,
                useNoOpDiskCache: Boolean = false,
            ): Triple<String?, CoreDataSource?, CoreGlideException?> {
                var value: String? = null
                var resolvedDataSource: CoreDataSource? = null
                var failure: CoreGlideException? = null
                val helper =
                    CoreDecodeHelper(
                        registry = registry,
                        model = model,
                        signature = CoreEmptySignature,
                        width = 64,
                        height = 64,
                        resourceClass = String::class,
                        transcodeClass = String::class,
                        transformations = emptyMap(),
                        options = CoreOptions(),
                        diskCacheStrategy = strategy,
                        diskCache = if (useNoOpDiskCache) NoOpDiskCache() else diskCache,
                        isTransformationRequired = false,
                        isScaleOnlyOrNoTransform = true,
                        priority = CorePriority.NORMAL,
                    )
                val job =
                    CoreDecodeJob(
                        decodeHelper = helper,
                        dispatchers = dispatchers,
                        engineKey = CoreObjectKey("key-$model"),
                        onlyRetrieveFromCache = onlyRetrieveFromCache,
                        useUnlimitedSourcePool = false,
                        useAnimationPool = false,
                        callback =
                            object : CoreDecodeJob.Callback<String> {
                                override fun onResourceReady(
                                    resource: CoreResource<String>,
                                    dataSource: CoreDataSource,
                                    isLoadedFromAlternateCacheKey: Boolean,
                                ) {
                                    value = resource.get()
                                    resolvedDataSource = dataSource
                                }

                                override fun onLoadFailed(e: CoreGlideException) {
                                    failure = e
                                }
                            },
                    )
                job.run()
                return Triple(value, resolvedDataSource, failure)
            }

            val model = ConcreteStreamingRequestModel("photo-106")

            // 1. Cold load with DATA strategy: encodes RealBufferedSource via BufferedSourceEncoder
            //    into OkioDiskLruCache, then decodes via SnapshotBufferedSourceFetcher
            //    (OkioDiskLruCache.Snapshot.openSource() -> RealBufferedSource).
            val (val1, ds1, err1) = runDecode(model, CoreDiskCacheStrategy.DATA)
            assertNull(err1)
            assertEquals("streamed:photo-106", val1)
            assertEquals(CoreDataSource.REMOTE, ds1)
            assertEquals(1, fetchCounter.value)

            // 2. Warm cache-only load: decodes directly from OkioDiskLruCache.Snapshot.openSource()
            //    (RealBufferedSource) without touching the network fetcher.
            val (val2, ds2, err2) =
                runDecode(model, CoreDiskCacheStrategy.DATA, onlyRetrieveFromCache = true)
            assertNull(err2)
            assertEquals("streamed:photo-106", val2)
            assertEquals(CoreDataSource.DATA_DISK_CACHE, ds2)
            assertEquals(1, fetchCounter.value)

            // 3. Direct streaming decode (diskCacheStrategy = NONE) and NoOpDiskCache fallback
            //    decode both succeed with RealBufferedSource from the streaming fetcher.
            val directModel = ConcreteStreamingRequestModel("direct-106")
            val (val3, ds3, err3) =
                runDecode(directModel, CoreDiskCacheStrategy.NONE, useNoOpDiskCache = true)
            assertNull(err3)
            assertEquals("streamed:direct-106", val3)
            assertEquals(CoreDataSource.REMOTE, ds3)
            assertEquals(2, fetchCounter.value)

            val fallbackModel = ConcreteStreamingRequestModel("fallback-106")
            val (val4, ds4, err4) =
                runDecode(fallbackModel, CoreDiskCacheStrategy.DATA, useNoOpDiskCache = true)
            assertNull(err4)
            assertEquals("streamed:fallback-106", val4)
            assertEquals(CoreDataSource.REMOTE, ds4)
            assertNotNull(val4)
            assertEquals(3, fetchCounter.value)
        }

    private interface UnseededFetcherDataContract {
        val text: String
    }

    private interface UnseededDecoderDataContract {
        val text: String
    }

    private class UnseededConcreteData(override val text: String) :
        UnseededFetcherDataContract, UnseededDecoderDataContract

    @Test
    @Suppress("LongMethod")
    public fun decodeFromFetcherLearnsUnseededDataSubtypesWithoutSourceEncoder302() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)

        @Suppress("UNCHECKED_CAST")
        fun createUnseededDataRegistry(
            fetcherDeclaredClass: KClass<*>,
            decoderRegisteredClass: KClass<*>,
        ): CoreRegistry {
            val hierarchy = DagTypeHierarchy(seedBuiltins = true)
            return CoreRegistry(hierarchy).apply {
                val modelLoaderFactory =
                    object : CoreModelLoaderFactory<String, Any> {
                        override fun build(
                            multiFactory: CoreMultiModelLoaderFactory
                        ): CoreModelLoader<String, Any> =
                            object : CoreModelLoader<String, Any> {
                                override fun buildLoadData(
                                    model: String,
                                    width: Int,
                                    height: Int,
                                    options: CoreOptions,
                                ): CoreModelLoader.LoadData<Any> =
                                    CoreModelLoader.LoadData(
                                        CoreObjectKey(model),
                                        object : CoreDataFetcher<Any> {
                                            override fun loadData(
                                                priority: CorePriority,
                                                callback: CoreDataFetcher.DataCallback<in Any>,
                                            ) {
                                                callback.onDataReady(UnseededConcreteData(model))
                                            }

                                            override fun cleanup() = Unit

                                            override fun cancel() = Unit

                                            override val dataClass: KClass<Any> =
                                                fetcherDeclaredClass as KClass<Any>

                                            override val dataSource: CoreDataSource =
                                                CoreDataSource.LOCAL
                                        },
                                    )

                                override fun handles(model: String): Boolean = true
                            }

                        override fun teardown() = Unit
                    }
                append(String::class, fetcherDeclaredClass as KClass<Any>, modelLoaderFactory)
                append(
                    decoderRegisteredClass as KClass<Any>,
                    String::class,
                    object : CoreResourceDecoder<Any, String> {
                        override fun handles(source: Any, options: CoreOptions): Boolean = true

                        override fun decode(
                            source: Any,
                            width: Int,
                            height: Int,
                            options: CoreOptions,
                        ): CoreResource<String> {
                            val text =
                                when (source) {
                                    is UnseededFetcherDataContract -> source.text
                                    is UnseededDecoderDataContract -> source.text
                                    else -> error("Unexpected data: $source")
                                }
                            return StringResource("decoded:$text")
                        }
                    },
                )
            }
        }

        suspend fun runJob(registry: CoreRegistry, model: String, strategy: CoreDiskCacheStrategy) {
            var value: String? = null
            var failure: CoreGlideException? = null
            val helper =
                CoreDecodeHelper(
                    registry = registry,
                    model = model,
                    signature = CoreEmptySignature,
                    width = 32,
                    height = 32,
                    resourceClass = String::class,
                    transcodeClass = String::class,
                    transformations = emptyMap(),
                    options = CoreOptions(),
                    diskCacheStrategy = strategy,
                    diskCache = NoOpDiskCache(),
                    isTransformationRequired = false,
                    isScaleOnlyOrNoTransform = true,
                    priority = CorePriority.NORMAL,
                )
            CoreDecodeJob(
                    decodeHelper = helper,
                    dispatchers = dispatchers,
                    engineKey = CoreObjectKey("unseeded-$model"),
                    onlyRetrieveFromCache = false,
                    useUnlimitedSourcePool = false,
                    useAnimationPool = false,
                    callback =
                        object : CoreDecodeJob.Callback<String> {
                            override fun onResourceReady(
                                resource: CoreResource<String>,
                                dataSource: CoreDataSource,
                                isLoadedFromAlternateCacheKey: Boolean,
                            ) {
                                value = resource.get()
                            }

                            override fun onLoadFailed(e: CoreGlideException) {
                                failure = e
                            }
                        },
                )
                .run()
            assertNull(failure)
            assertEquals("decoded:$model", value)
        }

        // Case A: fetcher declares UnseededFetcherDataContract, decoder matches it, and no
        // CoreEncoder is invoked (DiskCacheStrategy.NONE / RESOURCE / AUTOMATIC with LOCAL).
        val registryA =
            createUnseededDataRegistry(
                fetcherDeclaredClass = UnseededFetcherDataContract::class,
                decoderRegisteredClass = UnseededFetcherDataContract::class,
            )
        // Poison loadPathCache with NO_PATHS_SIGNAL before decodeFromFetcher runs.
        assertNull(registryA.getLoadPath(UnseededConcreteData::class, String::class, String::class))
        assertFalse(
            registryA.typeHierarchy.isAssignableFrom(
                UnseededFetcherDataContract::class,
                UnseededConcreteData::class,
            )
        )
        runJob(registryA, "none-load", CoreDiskCacheStrategy.NONE)
        assertTrue(
            registryA.typeHierarchy.isAssignableFrom(
                UnseededFetcherDataContract::class,
                UnseededConcreteData::class,
            )
        )
        runJob(registryA, "automatic-local", CoreDiskCacheStrategy.AUTOMATIC)
        assertNotNull(
            registryA.getLoadPath(UnseededConcreteData::class, String::class, String::class)
        )

        // Case B: fetcher declares UnseededFetcherDataContract while decoder is registered on
        // UnseededDecoderDataContract (unrelated in DagTypeHierarchy until KClass.isInstance runs).
        val registryB =
            createUnseededDataRegistry(
                    fetcherDeclaredClass = UnseededFetcherDataContract::class,
                    decoderRegisteredClass = UnseededDecoderDataContract::class,
                )
                .apply {
                    append(
                        UnseededFetcherDataContract::class,
                        object : CoreEncoder<UnseededFetcherDataContract> {
                            override fun encode(
                                data: UnseededFetcherDataContract,
                                sink: BufferedSink,
                                options: CoreOptions,
                            ): Boolean = true
                        },
                    )
                }
        // CoreSourceGenerator uses DATA strategy with NoOpDiskCache, so source encoder learns
        // UnseededConcreteData -> UnseededFetcherDataContract, then falls back to decodeFromFetcher
        // where dataSubtypeLearner learns UnseededConcreteData -> UnseededDecoderDataContract.
        runJob(registryB, "decoder-fallback", CoreDiskCacheStrategy.DATA)
        assertTrue(
            registryB.typeHierarchy.isAssignableFrom(
                UnseededDecoderDataContract::class,
                UnseededConcreteData::class,
            )
        )
    }
}
