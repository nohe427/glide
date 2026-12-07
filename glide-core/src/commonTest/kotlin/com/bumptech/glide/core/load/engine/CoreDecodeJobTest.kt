package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.concurrent.AtomicInt
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreEncodeStrategy
import com.bumptech.glide.core.load.CoreEncoder
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOption
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.CoreResourceEncoder
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.KeyDigest
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.cache.CoreDiskCache
import com.bumptech.glide.core.load.engine.cache.CoreDiskLruCacheWrapper
import com.bumptech.glide.core.load.engine.cache.NoOpDiskCache
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.registry.DagTypeHierarchy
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
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.BufferedSink
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem

@OptIn(ExperimentalCoroutinesApi::class)
public class CoreDecodeJobTest {
    private class StringResource(
        private val text: String,
        private val onInitialize: () -> Unit = {},
    ) : CoreResource<String>, CoreInitializable {
        var initialized: Boolean = false
            private set

        var recycled: Boolean = false
            private set

        override val resourceClass: KClass<String> = String::class

        override fun get(): String = text

        override val size: Int = text.length

        override fun initialize() {
            initialized = true
            onInitialize()
        }

        override fun recycle() {
            recycled = true
        }
    }

    private class PrefixTransformation(private val prefix: String) : CoreTransformation<String> {
        var transformCalls: Int = 0
            private set

        override fun transform(
            resource: CoreResource<String>,
            outWidth: Int,
            outHeight: Int,
        ): CoreResource<String> {
            transformCalls++
            return StringResource("$prefix:${resource.get()}")
        }

        override fun updateDiskCacheKey(digest: KeyDigest) {
            digest.updateUtf8("prefix:$prefix")
        }

        override fun equals(other: Any?): Boolean =
            other is PrefixTransformation && prefix == other.prefix

        override fun hashCode(): Int = prefix.hashCode()
    }

    private class ByteArrayToStringDecoder(private val onDecode: (CoreOptions) -> Unit = {}) :
        CoreResourceDecoder<ByteArray, String> {
        override fun handles(source: ByteArray, options: CoreOptions): Boolean = true

        override fun decode(
            source: ByteArray,
            width: Int,
            height: Int,
            options: CoreOptions,
        ): CoreResource<String> {
            onDecode(options)
            return StringResource(source.decodeToString())
        }
    }

    private class ByteArraySourceEncoder : CoreEncoder<ByteArray> {
        override fun encode(data: ByteArray, sink: BufferedSink, options: CoreOptions): Boolean {
            sink.write(data)
            return true
        }
    }

    private class StringResourceEncoder : CoreResourceEncoder<String> {
        override fun getEncodeStrategy(options: CoreOptions): CoreEncodeStrategy =
            CoreEncodeStrategy.TRANSFORMED

        override fun encode(
            data: CoreResource<String>,
            sink: BufferedSink,
            options: CoreOptions,
        ): Boolean {
            sink.writeUtf8(data.get())
            return true
        }
    }

    private class StaticBytesModelLoader(
        private val dataSource: CoreDataSource,
        private val payloadProvider: (String) -> ByteArray,
        private val fetchCounter: AtomicInt,
    ) : CoreModelLoader<String, ByteArray> {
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
                        fetchCounter.incrementAndGet()
                        callback.onDataReady(payloadProvider(model))
                    }

                    override fun cleanup() {
                        // No-op in test fetcher.
                    }

                    override fun cancel() {
                        // No-op in test fetcher.
                    }

                    override val dataClass: KClass<ByteArray> = ByteArray::class

                    override val dataSource: CoreDataSource = this@StaticBytesModelLoader.dataSource
                }
            return CoreModelLoader.LoadData(CoreObjectKey(model), fetcher)
        }

        override fun handles(model: String): Boolean = true
    }

    private fun createRegistry(
        dataSource: CoreDataSource = CoreDataSource.REMOTE,
        fetchCounter: AtomicInt = AtomicInt(0),
        onDecodeOptions: (CoreOptions) -> Unit = {},
        payloadProvider: (String) -> ByteArray = { "raw-$it".encodeToByteArray() },
    ): CoreRegistry =
        CoreRegistry().apply {
            append(
                String::class,
                ByteArray::class,
                object : CoreModelLoaderFactory<String, ByteArray> {
                    override fun build(
                        multiFactory: CoreMultiModelLoaderFactory
                    ): CoreModelLoader<String, ByteArray> =
                        StaticBytesModelLoader(dataSource, payloadProvider, fetchCounter)

                    override fun teardown() {
                        // No-op in test factory.
                    }
                },
            )
            append(ByteArray::class, ByteArraySourceEncoder())
            append(ByteArray::class, String::class, ByteArrayToStringDecoder(onDecodeOptions))
            append(String::class, StringResourceEncoder())
        }

    @Test
    public fun decodeJobProgressesAcrossSourceDataCacheAndResourceCacheStages() = runTest {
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
        val registry = createRegistry(CoreDataSource.REMOTE, fetchCounter)
        val transformation = PrefixTransformation("tx")
        val transformations =
            mapOf<KClass<*>, CoreTransformation<*>>(String::class to transformation)

        suspend fun runDecode(
            strategy: CoreDiskCacheStrategy,
            onlyRetrieveFromCache: Boolean = false,
        ): Triple<CoreResource<String>?, CoreDataSource?, CoreGlideException?> {
            var res: CoreResource<String>? = null
            var ds: CoreDataSource? = null
            var err: CoreGlideException? = null
            val helper =
                CoreDecodeHelper(
                    registry = registry,
                    model = "image-1",
                    signature = CoreEmptySignature,
                    width = 100,
                    height = 100,
                    resourceClass = String::class,
                    transcodeClass = String::class,
                    transformations = transformations,
                    options = CoreOptions(),
                    diskCacheStrategy = strategy,
                    diskCache = diskCache,
                    isTransformationRequired = false,
                    isScaleOnlyOrNoTransform = false,
                    priority = CorePriority.NORMAL,
                )
            val job =
                CoreDecodeJob(
                    decodeHelper = helper,
                    dispatchers = dispatchers,
                    engineKey = CoreObjectKey("engine-1"),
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
                                res = resource
                                ds = dataSource
                            }

                            override fun onLoadFailed(e: CoreGlideException) {
                                err = e
                            }
                        },
                )
            job.run()
            return Triple(res, ds, err)
        }

        // 1. Cold load with ALL: fetches from REMOTE, writes both DATA_CACHE and RESOURCE_CACHE.
        val (res1, ds1, err1) = runDecode(CoreDiskCacheStrategy.ALL)
        assertNull(err1)
        assertEquals("tx:raw-image-1", res1?.get())
        assertEquals(CoreDataSource.REMOTE, ds1)
        assertEquals(1, fetchCounter.value)
        assertEquals(1, transformation.transformCalls)

        // 2. Warm load with ALL: hits RESOURCE_DISK_CACHE without invoking source or
        // transformation!
        val (res2, ds2, err2) = runDecode(CoreDiskCacheStrategy.ALL)
        assertNull(err2)
        assertEquals("tx:raw-image-1", res2?.get())
        assertEquals(CoreDataSource.RESOURCE_DISK_CACHE, ds2)
        assertEquals(1, fetchCounter.value)
        assertEquals(1, transformation.transformCalls)

        // 3. Load with DATA strategy: skips RESOURCE_CACHE, hits DATA_DISK_CACHE, applies
        // transform.
        val (res3, ds3, err3) = runDecode(CoreDiskCacheStrategy.DATA)
        assertNull(err3)
        assertEquals("tx:raw-image-1", res3?.get())
        assertEquals(CoreDataSource.DATA_DISK_CACHE, ds3)
        assertEquals(1, fetchCounter.value)
        assertEquals(2, transformation.transformCalls)

        // 4. Cold miss with onlyRetrieveFromCache = true fails with CoreGlideException without
        // source.
        val (res4, _, err4) = runDecode(CoreDiskCacheStrategy.NONE, onlyRetrieveFromCache = true)
        assertNull(res4)
        assertNotNull(err4)
        assertEquals(1, fetchCounter.value)
    }

    @Test
    @Suppress("LongMethod")
    public fun deferredEncodeNotifiesCallbackBeforeDiskWriteCompletesAndLocksResource() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val encodeStarted = CompletableDeferred<Unit>()
        val allowEncodeFinish = CompletableDeferred<Unit>()
        val events = ArrayList<String>()

        val gatingDiskCache =
            object : CoreDiskCache {
                override suspend fun get(key: CoreKey): CoreDiskCache.Snapshot? = null

                override suspend fun put(key: CoreKey, writer: suspend (BufferedSink) -> Boolean) {
                    events.add("diskPut:start")
                    encodeStarted.complete(Unit)
                    allowEncodeFinish.await()
                    val buffer = Buffer()
                    writer(buffer)
                    events.add("diskPut:end:${buffer.readUtf8()}")
                }

                override suspend fun delete(key: CoreKey) {
                    // Unused in this test.
                }

                override suspend fun clear() {
                    // Unused in this test.
                }
            }

        lateinit var underlyingResource: StringResource
        val registry =
            CoreRegistry().apply {
                append(
                    String::class,
                    ByteArray::class,
                    object : CoreModelLoaderFactory<String, ByteArray> {
                        override fun build(
                            multiFactory: CoreMultiModelLoaderFactory
                        ): CoreModelLoader<String, ByteArray> =
                            StaticBytesModelLoader(
                                CoreDataSource.LOCAL,
                                { "hello".encodeToByteArray() },
                                AtomicInt(0),
                            )

                        override fun teardown() {
                            // No-op in test factory.
                        }
                    },
                )
                append(
                    ByteArray::class,
                    String::class,
                    object : CoreResourceDecoder<ByteArray, String> {
                        override fun handles(source: ByteArray, options: CoreOptions): Boolean =
                            true

                        override fun decode(
                            source: ByteArray,
                            width: Int,
                            height: Int,
                            options: CoreOptions,
                        ): CoreResource<String> {
                            underlyingResource = StringResource(source.decodeToString())
                            return underlyingResource
                        }
                    },
                )
                append(String::class, StringResourceEncoder())
            }

        val helper =
            CoreDecodeHelper(
                registry = registry,
                model = "local-1",
                signature = CoreEmptySignature,
                width = 50,
                height = 50,
                resourceClass = String::class,
                transcodeClass = String::class,
                transformations = emptyMap(),
                options = CoreOptions(),
                diskCacheStrategy = CoreDiskCacheStrategy.RESOURCE,
                diskCache = gatingDiskCache,
                isTransformationRequired = false,
                isScaleOnlyOrNoTransform = true,
                priority = CorePriority.NORMAL,
            )

        var deliveredResource: CoreResource<String>? = null
        val job =
            CoreDecodeJob(
                decodeHelper = helper,
                dispatchers = dispatchers,
                engineKey = CoreObjectKey("deferred-1"),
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
                            events.add("callback:ready")
                            deliveredResource = resource
                            // Recycle immediately while disk encode has not finished yet!
                            resource.recycle()
                        }

                        override fun onLoadFailed(e: CoreGlideException) {
                            events.add("callback:failed")
                        }
                    },
            )

        val runJob = launch { job.run() }
        advanceUntilIdle()

        // Callback must already have been notified BEFORE disk encode finishes,
        // and underlying resource must NOT be recycled yet because CoreLockedResource holds lock!
        assertTrue(encodeStarted.isCompleted)
        assertNotNull(deliveredResource)
        assertTrue(underlyingResource.initialized, "CoreInitializable.initialize must run first")
        assertFalse(
            underlyingResource.recycled,
            "Underlying resource must stay locked until deferred disk encode finishes",
        )
        assertEquals(listOf("callback:ready", "diskPut:start"), events)

        // Now allow deferred disk encode to finish and unlock!
        allowEncodeFinish.complete(Unit)
        advanceUntilIdle()
        runJob.join()

        assertTrue(
            underlyingResource.recycled,
            "Underlying resource must recycle once CoreLockedResource unlocks",
        )
        assertEquals(listOf("callback:ready", "diskPut:start", "diskPut:end:hello"), events)
    }

    @Test
    public fun decodePolicyHookPreparesOptionsBypassesTransformAndExitsScope() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val policyOption = CoreOption.memory("hw_config", false)
        var observedOptionValue: Boolean? = null
        var enteredScope = false
        var exitedToken: Any? = null

        val hook =
            object : DecodePolicyHook {
                override fun prepareDecodeOptions(
                    options: CoreOptions,
                    dataSource: CoreDataSource,
                    isScaleOnlyOrNoTransform: Boolean,
                ): CoreOptions =
                    CoreOptions().apply {
                        putAll(options)
                        set(policyOption, true)
                    }

                override fun shouldBypassTransformation(
                    decoded: CoreResource<*>,
                    options: CoreOptions,
                ): Boolean = true

                override fun enterDecodeScope(options: CoreOptions): Any {
                    enteredScope = true
                    return "scope-token-42"
                }

                override fun exitDecodeScope(token: Any?) {
                    exitedToken = token
                }
            }

        val registry =
            createRegistry(
                dataSource = CoreDataSource.LOCAL,
                onDecodeOptions = { opts -> observedOptionValue = opts.get(policyOption) },
            )
        val transformation = PrefixTransformation("should-bypass")
        val helper =
            CoreDecodeHelper(
                registry = registry,
                model = "m1",
                signature = CoreEmptySignature,
                width = 10,
                height = 10,
                resourceClass = String::class,
                transcodeClass = String::class,
                transformations = mapOf(String::class to transformation),
                options = CoreOptions(),
                diskCacheStrategy = CoreDiskCacheStrategy.NONE,
                diskCache = NoOpDiskCache(),
                isTransformationRequired = false,
                isScaleOnlyOrNoTransform = true,
                priority = CorePriority.NORMAL,
            )

        var decodedText: String? = null
        val job =
            CoreDecodeJob(
                decodeHelper = helper,
                dispatchers = dispatchers,
                engineKey = CoreObjectKey("policy-1"),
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
                        }

                        override fun onLoadFailed(e: CoreGlideException) {
                            throw AssertionError("Unexpected failure: $e")
                        }
                    },
                decodePolicyHook = hook,
            )

        job.run()

        assertEquals(true, observedOptionValue)
        assertTrue(enteredScope)
        assertEquals("scope-token-42", exitedToken)
        assertEquals(0, transformation.transformCalls)
        assertEquals("raw-m1", decodedText)
    }

    @Test
    @Suppress("LongMethod")
    public fun cancellationExceptionPropagatesAndCancelsActiveFetcherWithoutSwallowing() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val fetchStarted = CompletableDeferred<Unit>()
        val fetcherCancelled = AtomicBoolean(false)
        val loadFailedCalled = AtomicBoolean(false)

        val hangingFetcher =
            object : CoreDataFetcher<ByteArray> {
                override fun loadData(
                    priority: CorePriority,
                    callback: CoreDataFetcher.DataCallback<in ByteArray>,
                ) {
                    fetchStarted.complete(Unit)
                    // Never completes; waits until cancelled.
                }

                override fun cleanup() {
                    // No-op in test fetcher.
                }

                override fun cancel() {
                    fetcherCancelled.value = true
                }

                override val dataClass: KClass<ByteArray> = ByteArray::class

                override val dataSource: CoreDataSource = CoreDataSource.REMOTE
            }

        val registry =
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
                                    CoreModelLoader.LoadData(CoreObjectKey(model), hangingFetcher)

                                override fun handles(model: String): Boolean = true
                            }

                        override fun teardown() {
                            // No-op in test factory.
                        }
                    },
                )
                append(ByteArray::class, String::class, ByteArrayToStringDecoder())
            }

        val helper =
            CoreDecodeHelper(
                registry = registry,
                model = "hang",
                signature = CoreEmptySignature,
                width = 10,
                height = 10,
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

        val decodeJob =
            CoreDecodeJob(
                decodeHelper = helper,
                dispatchers = dispatchers,
                engineKey = CoreObjectKey("cancel-1"),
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
                            throw AssertionError("Should not succeed after cancel")
                        }

                        override fun onLoadFailed(e: CoreGlideException) {
                            loadFailedCalled.value = true
                        }
                    },
            )

        var caughtCancellation: CancellationException? = null
        val runner = launch {
            try {
                decodeJob.run()
            } catch (e: CancellationException) {
                caughtCancellation = e
                throw e
            }
        }

        advanceUntilIdle()
        assertTrue(fetchStarted.isCompleted)

        runner.cancel()
        advanceUntilIdle()
        runner.join()

        assertNotNull(caughtCancellation, "CancellationException must propagate")
        assertTrue(fetcherCancelled.value, "Active fetcher must be cancelled on coroutine cancel")
        assertFalse(loadFailedCalled.value, "Cancellation must never report CoreGlideException")
    }

    @Test
    @Suppress("LongMethod")
    public fun initializeRunsOnDecodeWorkerAndDeferredEncodeRunsOnDiskDispatcher() = runTest {
        val activeTag = ArrayDeque<String>()
        val base = StandardTestDispatcher(testScheduler)

        fun taggedDispatcher(tag: String): CoroutineDispatcher =
            object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    base.dispatch(context) {
                        activeTag.addLast(tag)
                        try {
                            block.run()
                        } finally {
                            activeTag.removeLast()
                        }
                    }
                }
            }

        val diskDispatcher = taggedDispatcher("disk")
        val sourceDispatcher = taggedDispatcher("source")
        val dispatchers =
            GlideDispatchers(
                diskDispatcher = diskDispatcher,
                sourceDispatcher = sourceDispatcher,
                sourceUnlimitedDispatcher = sourceDispatcher,
                animationDispatcher = sourceDispatcher,
            )

        var initializeDispatcherTag: String? = null
        var encodeDispatcherTag: String? = null

        val recordingDiskCache =
            object : CoreDiskCache {
                override suspend fun get(key: CoreKey): CoreDiskCache.Snapshot? = null

                override suspend fun put(key: CoreKey, writer: suspend (BufferedSink) -> Boolean) {
                    encodeDispatcherTag = activeTag.lastOrNull()
                    writer(Buffer())
                }

                override suspend fun delete(key: CoreKey) {
                    // Unused in this test.
                }

                override suspend fun clear() {
                    // Unused in this test.
                }
            }

        val registry =
            CoreRegistry().apply {
                append(
                    String::class,
                    ByteArray::class,
                    object : CoreModelLoaderFactory<String, ByteArray> {
                        override fun build(
                            multiFactory: CoreMultiModelLoaderFactory
                        ): CoreModelLoader<String, ByteArray> =
                            StaticBytesModelLoader(
                                CoreDataSource.LOCAL,
                                { "payload".encodeToByteArray() },
                                AtomicInt(0),
                            )

                        override fun teardown() {
                            // No-op in test factory.
                        }
                    },
                )
                append(
                    ByteArray::class,
                    String::class,
                    object : CoreResourceDecoder<ByteArray, String> {
                        override fun handles(source: ByteArray, options: CoreOptions): Boolean =
                            true

                        override fun decode(
                            source: ByteArray,
                            width: Int,
                            height: Int,
                            options: CoreOptions,
                        ): CoreResource<String> =
                            StringResource(source.decodeToString()) {
                                initializeDispatcherTag = activeTag.lastOrNull()
                            }
                    },
                )
                append(String::class, StringResourceEncoder())
            }

        val helper =
            CoreDecodeHelper(
                registry = registry,
                model = "worker-check",
                signature = CoreEmptySignature,
                width = 32,
                height = 32,
                resourceClass = String::class,
                transcodeClass = String::class,
                transformations = emptyMap(),
                options = CoreOptions(),
                diskCacheStrategy = CoreDiskCacheStrategy.RESOURCE,
                diskCache = recordingDiskCache,
                isTransformationRequired = false,
                isScaleOnlyOrNoTransform = true,
                priority = CorePriority.NORMAL,
            )

        var ready = false
        val job =
            CoreDecodeJob(
                decodeHelper = helper,
                dispatchers = dispatchers,
                engineKey = CoreObjectKey("worker-check-key"),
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
                            ready = true
                        }

                        override fun onLoadFailed(e: CoreGlideException) {
                            throw AssertionError("Unexpected failure: $e")
                        }
                    },
            )

        job.run()
        assertTrue(ready)
        assertEquals("source", initializeDispatcherTag)
        assertEquals("disk", encodeDispatcherTag)
    }

    @Test
    public fun directCancellationOnAlreadyCancelledJobPropagatesCancellationException() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)

        fun buildJob(key: String): CoreDecodeJob<String> {
            val helper =
                CoreDecodeHelper(
                    registry = createRegistry(),
                    model = "m",
                    signature = CoreEmptySignature,
                    width = 10,
                    height = 10,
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
                engineKey = CoreObjectKey(key),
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
                            throw AssertionError("onResourceReady must not run when cancelled")
                        }

                        override fun onLoadFailed(e: CoreGlideException) {
                            throw AssertionError("onLoadFailed must not run when cancelled: $e")
                        }
                    },
            )
        }

        // (a) Invoking run() inside an already-cancelled coroutine context throws
        // CancellationException without notifying either callback.
        val jobA = buildJob("cancel-ctx")
        val cancelledContext = Job().apply { cancel() }
        assertFailsWith<CancellationException> { withContext(cancelledContext) { jobA.run() } }

        // (b) Calling cancel() before run() returns cleanly without notifying either callback.
        val jobB = buildJob("cancel-flag")
        jobB.cancel()
        jobB.run()
    }

    private sealed class SealedPayload(val text: String) {
        class Variant(text: String) : SealedPayload(text)
    }

    private class SealedPayloadResource(private val payload: SealedPayload) :
        CoreResource<SealedPayload> {
        override val resourceClass: KClass<SealedPayload> = SealedPayload::class

        override fun get(): SealedPayload = payload

        override val size: Int = payload.text.length

        override fun recycle() = Unit
    }

    @Test
    @Suppress("LongMethod")
    public fun resourceAndAllStrategiesSkipResourceWriteGracefullyWhenNoEncoderRegistered() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
            val diskCache =
                CoreDiskLruCacheWrapper(
                    fileSystem = FakeFileSystem(),
                    directory = "/no-encoder-cache".toPath(),
                    maxSize = 1024L * 1024L,
                    dispatcher = dispatcher,
                )
            val fetchCounter = AtomicInt(0)
            val registry =
                CoreRegistry().apply {
                    append(
                        String::class,
                        ByteArray::class,
                        object : CoreModelLoaderFactory<String, ByteArray> {
                            override fun build(
                                multiFactory: CoreMultiModelLoaderFactory
                            ): CoreModelLoader<String, ByteArray> =
                                StaticBytesModelLoader(
                                    CoreDataSource.REMOTE,
                                    { "raw-$it".encodeToByteArray() },
                                    fetchCounter,
                                )

                            override fun teardown() = Unit
                        },
                    )
                    append(ByteArray::class, ByteArraySourceEncoder())
                    append(ByteArray::class, String::class, ByteArrayToStringDecoder())
                }

            suspend fun runLoad(
                model: String,
                strategy: CoreDiskCacheStrategy,
            ): Triple<CoreResource<String>?, CoreDataSource?, CoreGlideException?> {
                var res: CoreResource<String>? = null
                var ds: CoreDataSource? = null
                var err: CoreGlideException? = null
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
                        diskCache = diskCache,
                        isTransformationRequired = false,
                        isScaleOnlyOrNoTransform = true,
                        priority = CorePriority.NORMAL,
                    )
                val job =
                    CoreDecodeJob(
                        decodeHelper = helper,
                        dispatchers = dispatchers,
                        engineKey = CoreObjectKey("no-enc-$model-$strategy"),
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
                                    res = resource
                                    ds = dataSource
                                }

                                override fun onLoadFailed(e: CoreGlideException) {
                                    err = e
                                }
                            },
                    )
                job.run()
                return Triple(res, ds, err)
            }

            // RESOURCE without a CoreResourceEncoder succeeds cleanly instead of failing.
            val (resResource, dsResource, errResource) =
                runLoad("res-only", CoreDiskCacheStrategy.RESOURCE)
            assertNull(errResource)
            assertEquals("raw-res-only", resResource?.get())
            assertEquals(CoreDataSource.REMOTE, dsResource)
            assertEquals(1, fetchCounter.value)

            // ALL without a CoreResourceEncoder succeeds and still caches source data.
            val (resAll1, dsAll1, errAll1) = runLoad("all-1", CoreDiskCacheStrategy.ALL)
            assertNull(errAll1)
            assertEquals("raw-all-1", resAll1?.get())
            assertEquals(CoreDataSource.REMOTE, dsAll1)
            assertEquals(2, fetchCounter.value)

            val (resAll2, dsAll2, errAll2) = runLoad("all-1", CoreDiskCacheStrategy.ALL)
            assertNull(errAll2)
            assertEquals("raw-all-1", resAll2?.get())
            assertEquals(CoreDataSource.DATA_DISK_CACHE, dsAll2)
            assertEquals(2, fetchCounter.value)
        }

    @Test
    @Suppress("LongMethod")
    public fun sealedResourceUsesDeclaredResourceClassForResourceCacheKeyAndHitsResourceCache() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
            val diskCache =
                CoreDiskLruCacheWrapper(
                    fileSystem = FakeFileSystem(),
                    directory = "/sealed-cache".toPath(),
                    maxSize = 1024L * 1024L,
                    dispatcher = dispatcher,
                )
            val fetchCounter = AtomicInt(0)
            var transformCalls = 0
            val hierarchy =
                DagTypeHierarchy(seedBuiltins = true).apply {
                    registerSubtype(SealedPayload.Variant::class, SealedPayload::class)
                }
            val registry =
                CoreRegistry(hierarchy).apply {
                    append(
                        String::class,
                        ByteArray::class,
                        object : CoreModelLoaderFactory<String, ByteArray> {
                            override fun build(
                                multiFactory: CoreMultiModelLoaderFactory
                            ): CoreModelLoader<String, ByteArray> =
                                StaticBytesModelLoader(
                                    CoreDataSource.REMOTE,
                                    { "raw-$it".encodeToByteArray() },
                                    fetchCounter,
                                )

                            override fun teardown() = Unit
                        },
                    )
                    append(
                        ByteArray::class,
                        SealedPayload::class,
                        object : CoreResourceDecoder<ByteArray, SealedPayload> {
                            override fun handles(source: ByteArray, options: CoreOptions): Boolean =
                                true

                            override fun decode(
                                source: ByteArray,
                                width: Int,
                                height: Int,
                                options: CoreOptions,
                            ): CoreResource<SealedPayload> =
                                SealedPayloadResource(
                                    SealedPayload.Variant(source.decodeToString())
                                )
                        },
                    )
                    append(
                        SealedPayload::class,
                        object : CoreResourceEncoder<SealedPayload> {
                            override fun getEncodeStrategy(
                                options: CoreOptions
                            ): CoreEncodeStrategy = CoreEncodeStrategy.TRANSFORMED

                            override fun encode(
                                data: CoreResource<SealedPayload>,
                                sink: BufferedSink,
                                options: CoreOptions,
                            ): Boolean {
                                sink.writeUtf8(data.get().text)
                                return true
                            }
                        },
                    )
                }
            val transformation =
                object : CoreTransformation<SealedPayload> {
                    override fun transform(
                        resource: CoreResource<SealedPayload>,
                        outWidth: Int,
                        outHeight: Int,
                    ): CoreResource<SealedPayload> {
                        transformCalls++
                        return SealedPayloadResource(
                            SealedPayload.Variant("tx:${resource.get().text}")
                        )
                    }

                    override fun updateDiskCacheKey(digest: KeyDigest) {
                        digest.updateUtf8("sealed-tx")
                    }

                    override fun equals(other: Any?): Boolean = other === this

                    override fun hashCode(): Int = 17
                }

            suspend fun runSealedLoad():
                Triple<CoreResource<SealedPayload>?, CoreDataSource?, CoreGlideException?> {
                var res: CoreResource<SealedPayload>? = null
                var ds: CoreDataSource? = null
                var err: CoreGlideException? = null
                val helper =
                    CoreDecodeHelper(
                        registry = registry,
                        model = "sealed-1",
                        signature = CoreEmptySignature,
                        width = 48,
                        height = 48,
                        resourceClass = Any::class,
                        transcodeClass = SealedPayload::class,
                        transformations = mapOf(SealedPayload::class to transformation),
                        options = CoreOptions(),
                        diskCacheStrategy = CoreDiskCacheStrategy.RESOURCE,
                        diskCache = diskCache,
                        isTransformationRequired = false,
                        isScaleOnlyOrNoTransform = false,
                        priority = CorePriority.NORMAL,
                    )
                val job =
                    CoreDecodeJob(
                        decodeHelper = helper,
                        dispatchers = dispatchers,
                        engineKey = CoreObjectKey("sealed-job"),
                        onlyRetrieveFromCache = false,
                        useUnlimitedSourcePool = false,
                        useAnimationPool = false,
                        callback =
                            object : CoreDecodeJob.Callback<SealedPayload> {
                                override fun onResourceReady(
                                    resource: CoreResource<SealedPayload>,
                                    dataSource: CoreDataSource,
                                    isLoadedFromAlternateCacheKey: Boolean,
                                ) {
                                    res = resource
                                    ds = dataSource
                                }

                                override fun onLoadFailed(e: CoreGlideException) {
                                    err = e
                                }
                            },
                    )
                job.run()
                return Triple(res, ds, err)
            }

            val (res1, ds1, err1) = runSealedLoad()
            assertNull(err1)
            assertEquals("tx:raw-sealed-1", res1?.get()?.text)
            assertEquals(CoreDataSource.REMOTE, ds1)
            assertEquals(1, fetchCounter.value)
            assertEquals(1, transformCalls)

            val (res2, ds2, err2) = runSealedLoad()
            assertNull(err2)
            assertEquals("tx:raw-sealed-1", res2?.get()?.text)
            assertEquals(CoreDataSource.RESOURCE_DISK_CACHE, ds2)
            assertEquals(1, fetchCounter.value)
            assertEquals(1, transformCalls)
        }
}
