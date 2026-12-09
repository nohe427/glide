package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.concurrent.AtomicInt
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreEncoder
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.data.CoreDataRewinder
import com.bumptech.glide.core.load.engine.cache.CoreDiskCache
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
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.fail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import okio.IOException
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import okio.use

@OptIn(ExperimentalCoroutinesApi::class)
public class CoreSourceGeneratorCleanupTest {
    private class RewindablePayload(val text: String) {
        var bufferActive: Boolean = false
    }

    private class TrackingRewinder(
        private val initial: RewindablePayload,
        private val onCleanup: () -> Unit,
        private val rewindBehavior:
            (callIndex: Int, payload: RewindablePayload) -> RewindablePayload =
            { _, payload ->
                payload
            },
    ) : CoreDataRewinder<RewindablePayload> {
        var rewindCalls: Int = 0
            private set

        var cleanupCalls: Int = 0
            private set

        init {
            initial.bufferActive = true
        }

        override fun rewindAndGet(): RewindablePayload {
            rewindCalls++
            return rewindBehavior(rewindCalls, initial)
        }

        override fun cleanup() {
            cleanupCalls++
            initial.bufferActive = false
            onCleanup()
        }
    }

    private class TrackingFetcher(
        private val payload: RewindablePayload,
        override val dataSource: CoreDataSource = CoreDataSource.REMOTE,
    ) : CoreDataFetcher<RewindablePayload> {
        var cleanupCalls: Int = 0
            private set

        override fun loadData(
            priority: CorePriority,
            callback: CoreDataFetcher.DataCallback<in RewindablePayload>,
        ) {
            callback.onDataReady(payload)
        }

        override fun cleanup() {
            cleanupCalls++
        }

        override fun cancel() = Unit

        override val dataClass: KClass<RewindablePayload> = RewindablePayload::class
    }

    private class StringResource(private val text: String) : CoreResource<String> {
        override val resourceClass: KClass<String> = String::class

        override fun get(): String = text

        override val size: Int = text.length

        override fun recycle() = Unit
    }

    private fun createRegistry(
        fetcher: TrackingFetcher,
        rewinderFactory: CoreDataRewinder.Factory<RewindablePayload>,
        sourceEncoder: CoreEncoder<RewindablePayload>? =
            object : CoreEncoder<RewindablePayload> {
                override fun encode(
                    data: RewindablePayload,
                    sink: BufferedSink,
                    options: CoreOptions,
                ): Boolean {
                    sink.writeUtf8(data.text)
                    return true
                }
            },
    ): CoreRegistry =
        CoreRegistry().apply {
            append(
                String::class,
                RewindablePayload::class,
                object : CoreModelLoaderFactory<String, RewindablePayload> {
                    override fun build(
                        multiFactory: CoreMultiModelLoaderFactory
                    ): CoreModelLoader<String, RewindablePayload> =
                        object : CoreModelLoader<String, RewindablePayload> {
                            override fun buildLoadData(
                                model: String,
                                width: Int,
                                height: Int,
                                options: CoreOptions,
                            ): CoreModelLoader.LoadData<RewindablePayload> =
                                CoreModelLoader.LoadData(CoreObjectKey(model), fetcher)

                            override fun handles(model: String): Boolean = true
                        }

                    override fun teardown() = Unit
                },
            )
            register(rewinderFactory)
            if (sourceEncoder != null) {
                append(RewindablePayload::class, sourceEncoder)
            }
            append(
                RewindablePayload::class,
                String::class,
                object : CoreResourceDecoder<RewindablePayload, String> {
                    override fun handles(source: RewindablePayload, options: CoreOptions): Boolean =
                        true

                    override fun decode(
                        source: RewindablePayload,
                        width: Int,
                        height: Int,
                        options: CoreOptions,
                    ): CoreResource<String> = StringResource(source.text)
                },
            )
            append(
                BufferedSource::class,
                String::class,
                object : CoreResourceDecoder<BufferedSource, String> {
                    override fun handles(source: BufferedSource, options: CoreOptions): Boolean =
                        true

                    override fun decode(
                        source: BufferedSource,
                        width: Int,
                        height: Int,
                        options: CoreOptions,
                    ): CoreResource<String> = StringResource(source.readUtf8())
                },
            )
        }

    private fun createHelper(
        registry: CoreRegistry,
        diskCache: CoreDiskCache,
        diskCacheStrategy: CoreDiskCacheStrategy = CoreDiskCacheStrategy.DATA,
    ): CoreDecodeHelper<String> =
        CoreDecodeHelper(
            registry = registry,
            model = "model-key",
            signature = CoreEmptySignature,
            width = 64,
            height = 64,
            resourceClass = String::class,
            transcodeClass = String::class,
            transformations = emptyMap(),
            options = CoreOptions(),
            diskCacheStrategy = diskCacheStrategy,
            diskCache = diskCache,
            isTransformationRequired = false,
            isScaleOnlyOrNoTransform = true,
            priority = CorePriority.NORMAL,
        )

    @Test
    public fun rewinderCleanupRunsWhenDiskCacheGetReturnsNullProbeOnDirectFallback() = runTest {
        val payload = RewindablePayload("direct-fallback-payload")
        val fetcher = TrackingFetcher(payload)
        val createdRewinders = ArrayList<TrackingRewinder>()
        val rewinderFactory =
            object : CoreDataRewinder.Factory<RewindablePayload> {
                override fun build(data: RewindablePayload): CoreDataRewinder<RewindablePayload> =
                    TrackingRewinder(data, onCleanup = {}).also { createdRewinders.add(it) }

                override val dataClass: KClass<RewindablePayload> = RewindablePayload::class
            }
        val registry = createRegistry(fetcher, rewinderFactory)
        val generator = CoreSourceGenerator(createHelper(registry, NoOpDiskCache()))

        val outcome =
            assertIs<CoreDataFetcherGenerator.FetchOutcome.DataReady>(generator.fetchNext())
        assertSame(payload, outcome.data)
        assertSame(fetcher, outcome.fetcher)
        assertEquals(1, createdRewinders.size)
        val rewinder = createdRewinders.single()
        assertEquals(2, rewinder.rewindCalls)
        assertEquals(1, rewinder.cleanupCalls)
        assertEquals(false, payload.bufferActive)
        // Fetcher ownership transfers to caller (CoreDecodeJob) on direct fallback.
        assertEquals(0, fetcher.cleanupCalls)

        // Verify direct fallback + rewinder cleanup is compatible with CoreDecodeJob.runLoadPath().
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        var decodedText: String? = null
        val job =
            CoreDecodeJob(
                decodeHelper = createHelper(registry, NoOpDiskCache()),
                dispatchers = dispatchers,
                engineKey = CoreObjectKey("engine-key"),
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
                            decodedText = resource.get()
                            resource.recycle()
                        }

                        override fun onLoadFailed(e: CoreGlideException) {
                            fail("Unexpected failure: $e")
                        }
                    },
            )
        job.run()
        assertEquals("direct-fallback-payload", decodedText)
        assertEquals(3, createdRewinders.size)
        assertEquals(listOf(1, 1, 1), createdRewinders.map { it.cleanupCalls })
        assertEquals(1, fetcher.cleanupCalls)
    }

    @Test
    public fun rewinderCleanupRunsWhenEncoderReturnsFalseOrDiskCacheGetMisses() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val diskCache =
            CoreDiskLruCacheWrapper(
                fileSystem = fs,
                directory = "/cache-miss".toPath(),
                maxSize = 1024L * 1024L,
                dispatcher = dispatcher,
            )
        val payload = RewindablePayload("unpersisted")
        val fetcher = TrackingFetcher(payload)
        val createdRewinders = ArrayList<TrackingRewinder>()
        val rewinderFactory =
            object : CoreDataRewinder.Factory<RewindablePayload> {
                override fun build(data: RewindablePayload): CoreDataRewinder<RewindablePayload> =
                    TrackingRewinder(data, onCleanup = {}).also { createdRewinders.add(it) }

                override val dataClass: KClass<RewindablePayload> = RewindablePayload::class
            }
        val failingEncoder =
            object : CoreEncoder<RewindablePayload> {
                override fun encode(
                    data: RewindablePayload,
                    sink: BufferedSink,
                    options: CoreOptions,
                ): Boolean = false
            }
        val registry = createRegistry(fetcher, rewinderFactory, sourceEncoder = failingEncoder)
        val generator = CoreSourceGenerator(createHelper(registry, diskCache))

        val outcome =
            assertIs<CoreDataFetcherGenerator.FetchOutcome.DataReady>(generator.fetchNext())
        assertSame(payload, outcome.data)
        assertEquals(1, createdRewinders.size)
        assertEquals(1, createdRewinders.single().cleanupCalls)
        assertEquals(0, fetcher.cleanupCalls)
        diskCache.close()
        fs.checkNoOpenFiles()
    }

    @Test
    public fun rewinderAndFetcherCleanupRunWhenEncoderOrPutThrows() = runTest {
        // Case A: source encoder throws IOException -> caught in cacheDataAndPrepareOutcome.
        run {
            val payload = RewindablePayload("encoder-io-fail")
            val fetcher = TrackingFetcher(payload)
            val createdRewinders = ArrayList<TrackingRewinder>()
            val rewinderFactory =
                object : CoreDataRewinder.Factory<RewindablePayload> {
                    override fun build(
                        data: RewindablePayload
                    ): CoreDataRewinder<RewindablePayload> =
                        TrackingRewinder(data, onCleanup = {}).also { createdRewinders.add(it) }

                    override val dataClass: KClass<RewindablePayload> = RewindablePayload::class
                }
            val throwingEncoder =
                object : CoreEncoder<RewindablePayload> {
                    override fun encode(
                        data: RewindablePayload,
                        sink: BufferedSink,
                        options: CoreOptions,
                    ): Boolean = throw IOException("simulated encode failure")
                }
            val fakeCache =
                object : CoreDiskCache {
                    override suspend fun get(key: CoreKey): CoreDiskCache.Snapshot? = null

                    override suspend fun put(
                        key: CoreKey,
                        writer: suspend (BufferedSink) -> Boolean,
                    ) {
                        Buffer().use { sink -> writer(sink) }
                    }

                    override suspend fun delete(key: CoreKey) = Unit

                    override suspend fun clear() = Unit
                }
            val registry = createRegistry(fetcher, rewinderFactory, sourceEncoder = throwingEncoder)
            val generator = CoreSourceGenerator(createHelper(registry, fakeCache))

            assertNull(generator.fetchNext())
            assertEquals(1, createdRewinders.size)
            assertEquals(1, createdRewinders.single().cleanupCalls)
            assertEquals(1, fetcher.cleanupCalls)
        }

        // Case B: getSourceEncoder throws NoSourceEncoderAvailableException (non-IOException).
        run {
            val payload = RewindablePayload("missing-encoder")
            val fetcher = TrackingFetcher(payload)
            val createdRewinders = ArrayList<TrackingRewinder>()
            val rewinderFactory =
                object : CoreDataRewinder.Factory<RewindablePayload> {
                    override fun build(
                        data: RewindablePayload
                    ): CoreDataRewinder<RewindablePayload> =
                        TrackingRewinder(data, onCleanup = {}).also { createdRewinders.add(it) }

                    override val dataClass: KClass<RewindablePayload> = RewindablePayload::class
                }
            val registry = createRegistry(fetcher, rewinderFactory, sourceEncoder = null)
            val generator = CoreSourceGenerator(createHelper(registry, NoOpDiskCache()))

            assertFailsWith<CoreRegistry.NoSourceEncoderAvailableException> {
                generator.fetchNext()
            }
            assertEquals(1, createdRewinders.size)
            assertEquals(1, createdRewinders.single().cleanupCalls)
            assertEquals(1, fetcher.cleanupCalls)
        }

        // Case C: diskCache.put throws CancellationException.
        run {
            val payload = RewindablePayload("put-cancel")
            val fetcher = TrackingFetcher(payload)
            val createdRewinders = ArrayList<TrackingRewinder>()
            val rewinderFactory =
                object : CoreDataRewinder.Factory<RewindablePayload> {
                    override fun build(
                        data: RewindablePayload
                    ): CoreDataRewinder<RewindablePayload> =
                        TrackingRewinder(data, onCleanup = {}).also { createdRewinders.add(it) }

                    override val dataClass: KClass<RewindablePayload> = RewindablePayload::class
                }
            val cancellingCache =
                object : CoreDiskCache {
                    override suspend fun get(key: CoreKey): CoreDiskCache.Snapshot? = null

                    override suspend fun put(
                        key: CoreKey,
                        writer: suspend (BufferedSink) -> Boolean,
                    ) {
                        throw CancellationException("cancelled during put")
                    }

                    override suspend fun delete(key: CoreKey) = Unit

                    override suspend fun clear() = Unit
                }
            val registry = createRegistry(fetcher, rewinderFactory)
            val generator = CoreSourceGenerator(createHelper(registry, cancellingCache))

            assertFailsWith<CancellationException> { generator.fetchNext() }
            assertEquals(1, createdRewinders.size)
            assertEquals(1, createdRewinders.single().cleanupCalls)
            assertEquals(1, fetcher.cleanupCalls)
        }
    }

    @Test
    public fun fetcherAndRewinderCleanupBothRunWhenSecondRewindThrowsIOException() = runTest {
        val payload = RewindablePayload("second-rewind-io-fail")
        val fetcher = TrackingFetcher(payload)
        val createdRewinders = ArrayList<TrackingRewinder>()
        val rewinderFactory =
            object : CoreDataRewinder.Factory<RewindablePayload> {
                override fun build(data: RewindablePayload): CoreDataRewinder<RewindablePayload> =
                    TrackingRewinder(
                            data,
                            onCleanup = {},
                            rewindBehavior = { callIndex, p ->
                                if (callIndex == 2) {
                                    throw IOException("second rewind failed")
                                }
                                p
                            },
                        )
                        .also { createdRewinders.add(it) }

                override val dataClass: KClass<RewindablePayload> = RewindablePayload::class
            }
        val registry = createRegistry(fetcher, rewinderFactory)
        val generator = CoreSourceGenerator(createHelper(registry, NoOpDiskCache()))

        assertNull(generator.fetchNext())
        assertEquals(1, createdRewinders.size)
        val rewinder = createdRewinders.single()
        assertEquals(2, rewinder.rewindCalls)
        assertEquals(1, rewinder.cleanupCalls)
        assertEquals(1, fetcher.cleanupCalls)
    }

    @Test
    public fun fetcherAndRewinderCleanupBothRunWhenSecondRewindThrowsCancellationException() =
        runTest {
            val payload = RewindablePayload("second-rewind-cancel")
            val fetcher = TrackingFetcher(payload)
            val createdRewinders = ArrayList<TrackingRewinder>()
            val rewinderFactory =
                object : CoreDataRewinder.Factory<RewindablePayload> {
                    override fun build(
                        data: RewindablePayload
                    ): CoreDataRewinder<RewindablePayload> =
                        TrackingRewinder(
                                data,
                                onCleanup = {},
                                rewindBehavior = { callIndex, p ->
                                    if (callIndex == 2) {
                                        throw CancellationException("second rewind cancelled")
                                    }
                                    p
                                },
                            )
                            .also { createdRewinders.add(it) }

                    override val dataClass: KClass<RewindablePayload> = RewindablePayload::class
                }
            val registry = createRegistry(fetcher, rewinderFactory)
            val generator = CoreSourceGenerator(createHelper(registry, NoOpDiskCache()))

            assertFailsWith<CancellationException> { generator.fetchNext() }
            assertEquals(1, createdRewinders.size)
            val rewinder = createdRewinders.single()
            assertEquals(2, rewinder.rewindCalls)
            assertEquals(1, rewinder.cleanupCalls)
            assertEquals(1, fetcher.cleanupCalls)
        }

    @Test
    public fun rewinderCleanupRunsOnceOnDiskCachePersistenceSuccess() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val diskCache =
            CoreDiskLruCacheWrapper(
                fileSystem = fs,
                directory = "/cache-success".toPath(),
                maxSize = 1024L * 1024L,
                dispatcher = dispatcher,
            )
        val payload = RewindablePayload("persisted-payload")
        val fetcher = TrackingFetcher(payload)
        val cleanupCount = AtomicInt(0)
        val rewinderFactory =
            object : CoreDataRewinder.Factory<RewindablePayload> {
                override fun build(data: RewindablePayload): CoreDataRewinder<RewindablePayload> =
                    TrackingRewinder(data, onCleanup = { cleanupCount.incrementAndGet() })

                override val dataClass: KClass<RewindablePayload> = RewindablePayload::class
            }
        val registry = createRegistry(fetcher, rewinderFactory)
        val generator = CoreSourceGenerator(createHelper(registry, diskCache))

        val outcome =
            assertIs<CoreDataFetcherGenerator.FetchOutcome.DataReady>(generator.fetchNext())
        assertEquals(CoreDataSource.REMOTE, outcome.dataSource)
        assertEquals(1, cleanupCount.value)
        assertEquals(1, fetcher.cleanupCalls)

        outcome.fetcher.cleanup()
        generator.close()
        diskCache.close()
        fs.checkNoOpenFiles()
    }
}
