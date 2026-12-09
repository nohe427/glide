package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.concurrent.AtomicInt
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreEncodeStrategy
import com.bumptech.glide.core.load.CoreEncoder
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.CoreResourceEncoder
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.KeyDigest
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.data.CoreDataRewinder
import com.bumptech.glide.core.load.engine.cache.CoreDiskCache
import com.bumptech.glide.core.load.engine.cache.CoreDiskLruCacheWrapper
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.load.resource.transcode.CoreResourceTranscoder
import com.bumptech.glide.core.signature.CoreEmptySignature
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.BufferedSink
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem

@OptIn(ExperimentalCoroutinesApi::class)
public class CoreDecodePathDeferredEncodeTest {
    private fun TestScope.testDispatchers(): GlideDispatchers {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
    }

    @Test
    public fun decodeAndDecodeSuspendingRecycleTransformedWhenTranscoderReturnsNull() = runTest {
        val decodedResources = ArrayList<StrictStringResource>()
        val path =
            createStrictStringDecodePath(
                decodedResources = decodedResources,
                transcoder =
                    object : CoreResourceTranscoder<String, DisplayResult> {
                        override fun transcode(
                            toTranscode: CoreResource<String>,
                            options: CoreOptions,
                        ): CoreResource<DisplayResult>? = null
                    },
            )

        val syncResult =
            path.decode(
                rewinder = StringRewinder("sync"),
                width = 32,
                height = 32,
                options = CoreOptions(),
                callback = passthroughDecodeCallback(),
            )
        val suspendResult =
            path.decodeSuspending(
                rewinder = StringRewinder("suspend"),
                width = 32,
                height = 32,
                options = CoreOptions(),
                callback = passthroughDecodeCallback(),
            )

        assertNull(syncResult)
        assertNull(suspendResult)
        assertEquals(2, decodedResources.size)
        assertEquals(1, decodedResources[0].recycleCount)
        assertEquals(1, decodedResources[1].recycleCount)
    }

    @Test
    public fun decodeAndDecodeSuspendingRecycleTransformedWhenTranscoderThrows() = runTest {
        val decodedResources = ArrayList<StrictStringResource>()
        val path =
            createStrictStringDecodePath(
                decodedResources = decodedResources,
                transcoder =
                    object : CoreResourceTranscoder<String, DisplayResult> {
                        override fun transcode(
                            toTranscode: CoreResource<String>,
                            options: CoreOptions,
                        ): CoreResource<DisplayResult> =
                            throw IllegalStateException("transcode boom")
                    },
            )

        val syncError =
            assertFailsWith<IllegalStateException> {
                path.decode(
                    rewinder = StringRewinder("sync-err"),
                    width = 32,
                    height = 32,
                    options = CoreOptions(),
                    callback = passthroughDecodeCallback(),
                )
            }
        val suspendError =
            assertFailsWith<IllegalStateException> {
                path.decodeSuspending(
                    rewinder = StringRewinder("suspend-err"),
                    width = 32,
                    height = 32,
                    options = CoreOptions(),
                    callback = passthroughDecodeCallback(),
                )
            }

        assertEquals("transcode boom", syncError.message)
        assertEquals("transcode boom", suspendError.message)
        assertEquals(2, decodedResources.size)
        assertEquals(1, decodedResources[0].recycleCount)
        assertEquals(1, decodedResources[1].recycleCount)
    }

    @Test
    public fun decodeJobRecyclesLockedResourceAndSkipsEncodeWhenTranscoderReturnsNullOrThrows() =
        runTest {
            val dispatchers = testDispatchers()
            runFailingTranscodeCase(dispatchers, CoreDiskCacheStrategy.RESOURCE) { null }
            runFailingTranscodeCase(dispatchers, CoreDiskCacheStrategy.NONE) { null }
            runFailingTranscodeCase(dispatchers, CoreDiskCacheStrategy.RESOURCE) {
                throw CoreGlideException("transcode glide error")
            }
            runFailingTranscodeCase(dispatchers, CoreDiskCacheStrategy.RESOURCE) {
                throw IllegalStateException("transcode runtime boom")
            }
        }

    private suspend fun runFailingTranscodeCase(
        dispatchers: GlideDispatchers,
        strategy: CoreDiskCacheStrategy,
        transcodeFailure: () -> CoreResource<DisplayResult>?,
    ) {
        val diskCache = CountingDiskCache()
        val decodedResources = ArrayList<StrictStringResource>()
        var encodeCalls = 0
        val registry =
            CoreRegistry().apply {
                appendSingleByteArrayLoader(CoreDataSource.LOCAL, "payload")
                appendStrictStringDecoder(decodedResources)
                appendStringEncoder { encodeCalls++ }
                register(
                    String::class,
                    DisplayResult::class,
                    object : CoreResourceTranscoder<String, DisplayResult> {
                        override fun transcode(
                            toTranscode: CoreResource<String>,
                            options: CoreOptions,
                        ): CoreResource<DisplayResult>? = transcodeFailure()
                    },
                )
            }

        val (readyResource, failedException) =
            runDecodeJob(
                dispatchers = dispatchers,
                registry = registry,
                diskCache = diskCache,
                diskCacheStrategy = strategy,
                transcodeClass = DisplayResult::class,
                model = "fail-transcode",
                engineKey = "fail-transcode-$strategy",
            )

        assertNull(readyResource)
        assertNotNull(failedException)
        assertEquals(0, diskCache.putCalls)
        assertEquals(0, encodeCalls)
        assertEquals(1, decodedResources.size)
        assertEquals(1, decodedResources.single().recycleCount)
    }

    @Test
    public fun decodeJobRecyclesResourcesWhenPostDecodeTransformationOrEncoderLookupThrows() =
        runTest {
            val dispatchers = testDispatchers()
            runTransformationFailureCase(dispatchers)
            runEncoderLookupFailureCase(dispatchers)
        }

    private suspend fun runTransformationFailureCase(dispatchers: GlideDispatchers) {
        val decodedResources = ArrayList<StrictStringResource>()
        val registry =
            CoreRegistry().apply {
                appendSingleByteArrayLoader(CoreDataSource.LOCAL, "tx-boom")
                appendStrictStringDecoder(decodedResources)
            }
        val failingTransformation =
            object : CoreTransformation<String> {
                override fun transform(
                    resource: CoreResource<String>,
                    outWidth: Int,
                    outHeight: Int,
                ): CoreResource<String> = throw IllegalStateException("transform boom")

                override fun updateDiskCacheKey(digest: KeyDigest) = digest.updateUtf8("tx-boom")

                override fun equals(other: Any?): Boolean = other === this

                override fun hashCode(): Int = 11
            }

        val (readyResource, failedException) =
            runDecodeJob(
                dispatchers = dispatchers,
                registry = registry,
                diskCache = CountingDiskCache(),
                diskCacheStrategy = CoreDiskCacheStrategy.RESOURCE,
                transcodeClass = String::class,
                transformations = mapOf(String::class to failingTransformation),
                isScaleOnlyOrNoTransform = false,
                model = "tx-boom",
                engineKey = "tx-boom-key",
            )

        assertNull(readyResource)
        assertNotNull(failedException)
        assertEquals(1, decodedResources.size)
        assertEquals(1, decodedResources.single().recycleCount)
    }

    private suspend fun runEncoderLookupFailureCase(dispatchers: GlideDispatchers) {
        val decodedResources = ArrayList<StrictStringResource>()
        val transformedResources = ArrayList<StrictStringResource>()
        val registry =
            CoreRegistry().apply {
                appendSingleByteArrayLoader(CoreDataSource.LOCAL, "enc-boom")
                appendStrictStringDecoder(decodedResources)
                append(
                    String::class,
                    object : CoreResourceEncoder<String> {
                        override fun getEncodeStrategy(options: CoreOptions): CoreEncodeStrategy =
                            throw IllegalStateException("encode strategy boom")

                        override fun encode(
                            data: CoreResource<String>,
                            sink: BufferedSink,
                            options: CoreOptions,
                        ): Boolean = false
                    },
                )
            }
        val producingTransformation =
            object : CoreTransformation<String> {
                override fun transform(
                    resource: CoreResource<String>,
                    outWidth: Int,
                    outHeight: Int,
                ): CoreResource<String> =
                    StrictStringResource("tx:${resource.get()}").also {
                        transformedResources.add(it)
                    }

                override fun updateDiskCacheKey(digest: KeyDigest) = digest.updateUtf8("enc-boom")

                override fun equals(other: Any?): Boolean = other === this

                override fun hashCode(): Int = 13
            }

        val (readyResource, failedException) =
            runDecodeJob(
                dispatchers = dispatchers,
                registry = registry,
                diskCache = CountingDiskCache(),
                diskCacheStrategy = CoreDiskCacheStrategy.RESOURCE,
                transcodeClass = String::class,
                transformations = mapOf(String::class to producingTransformation),
                isScaleOnlyOrNoTransform = false,
                model = "enc-boom",
                engineKey = "enc-boom-key",
            )

        assertNull(readyResource)
        assertNotNull(failedException)
        assertEquals(1, decodedResources.size)
        assertEquals(1, decodedResources.single().recycleCount)
        assertEquals(1, transformedResources.size)
        assertEquals(1, transformedResources.single().recycleCount)
    }

    @Test
    public fun multiStageFallbackDoesNotEncodeStage1StaleResourceWhenStage2Succeeds() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        runMultiStageCase(dispatcher, dispatchers, throwFromStage1Transcode = false)
        runMultiStageCase(dispatcher, dispatchers, throwFromStage1Transcode = true)
    }

    private suspend fun runMultiStageCase(
        dispatcher: TestDispatcher,
        dispatchers: GlideDispatchers,
        throwFromStage1Transcode: Boolean,
    ) {
        val primaryKey = CoreObjectKey("primary-key")
        val alternateKey = CoreObjectKey("alternate-key")
        val diskCache =
            createSeededDiskCache(
                dispatcher = dispatcher,
                directory = "/multi-stage-$throwFromStage1Transcode",
                cacheKey = CoreDataCacheKey(alternateKey, CoreEmptySignature),
                payload = "stage1-alt",
            )
        val stage1Resources = ArrayList<StrictStringResource>()
        val stage2Resources = ArrayList<StrictStringResource>()
        var resourceEncodeCalls = 0
        val fetchCounter = AtomicInt(0)
        val registry =
            createMultiStageRegistry(
                primaryKey = primaryKey,
                alternateKey = alternateKey,
                fetchCounter = fetchCounter,
                stage1Resources = stage1Resources,
                stage2Resources = stage2Resources,
                throwFromStage1Transcode = throwFromStage1Transcode,
                onResourceEncode = { resourceEncodeCalls++ },
            )

        var readySource: CoreDataSource? = null
        var readyAlternate = true
        val (readyResource, loadFailed) =
            runDecodeJob(
                dispatchers = dispatchers,
                registry = registry,
                diskCache = diskCache,
                diskCacheStrategy = CoreDiskCacheStrategy.AUTOMATIC,
                transcodeClass = DisplayResult::class,
                model = "multi-stage",
                engineKey = "multi-stage-job-$throwFromStage1Transcode",
                onReadyDetails = { ds, isAlt ->
                    readySource = ds
                    readyAlternate = isAlt
                },
            )

        assertNull(loadFailed)
        assertEquals("stage2-src", assertNotNull(readyResource).get().text)
        assertEquals(CoreDataSource.REMOTE, readySource)
        assertFalse(readyAlternate)
        assertEquals(1, fetchCounter.value)
        assertEquals(0, resourceEncodeCalls)
        assertEquals(1, stage1Resources.single().recycleCount)
        assertEquals(0, stage2Resources.single().recycleCount)
        assertNull(diskCache.get(defaultStringResourceCacheKey(alternateKey)))
    }

    @Test
    public fun multiPathLoadPathDoesNotEncodePath1StaleResourceWhenPath2SucceedsWithoutEncoder() =
        runTest {
            val dispatchers = testDispatchers()
            runMultiPathCase(dispatchers, throwFromPath1Transcode = false)
            runMultiPathCase(dispatchers, throwFromPath1Transcode = true)
        }

    private suspend fun runMultiPathCase(
        dispatchers: GlideDispatchers,
        throwFromPath1Transcode: Boolean,
    ) {
        val diskCache = CountingDiskCache()
        val pathOneResources = ArrayList<StrictTypedResource<PathOnePayload>>()
        val pathTwoResources = ArrayList<StrictTypedResource<PathTwoPayload>>()
        var pathOneEncodeCalls = 0
        val registry =
            createMultiPathRegistry(
                pathOneResources = pathOneResources,
                pathTwoResources = pathTwoResources,
                throwFromPath1Transcode = throwFromPath1Transcode,
                onPathOneEncode = { pathOneEncodeCalls++ },
            )

        val (readyResource, loadFailed) =
            runDecodeJob(
                dispatchers = dispatchers,
                registry = registry,
                diskCache = diskCache,
                diskCacheStrategy = CoreDiskCacheStrategy.RESOURCE,
                transcodeClass = DisplayResult::class,
                model = "multi-path",
                engineKey = "multi-path-$throwFromPath1Transcode",
            )

        assertNull(loadFailed)
        assertEquals("p2:multi-path", assertNotNull(readyResource).get().text)
        assertEquals(1, pathOneResources.size)
        assertEquals(1, pathOneResources.single().recycleCount)
        assertEquals(1, pathTwoResources.size)
        assertEquals(0, pathTwoResources.single().recycleCount)
        assertEquals(0, pathOneEncodeCalls)
        assertEquals(0, diskCache.putCalls)
    }

    @Test
    public fun coreInitializableThrowingRecyclesResourceAcrossCacheStrategies() = runTest {
        val dispatchers = testDispatchers()
        runInitFailureCase(dispatchers, CoreDiskCacheStrategy.NONE, useWrapperTranscoder = false)
        runInitFailureCase(
            dispatchers,
            CoreDiskCacheStrategy.RESOURCE,
            useWrapperTranscoder = false,
        )
        runInitFailureCase(dispatchers, CoreDiskCacheStrategy.NONE, useWrapperTranscoder = true)
        runInitFailureCase(dispatchers, CoreDiskCacheStrategy.RESOURCE, useWrapperTranscoder = true)
    }

    private suspend fun runInitFailureCase(
        dispatchers: GlideDispatchers,
        strategy: CoreDiskCacheStrategy,
        useWrapperTranscoder: Boolean,
    ) {
        val diskCache = CountingDiskCache()
        val decodedResources = ArrayList<StrictStringResource>()
        var wrapperResource: StrictTypedResource<DisplayResult>? = null
        val registry =
            CoreRegistry().apply {
                appendSingleByteArrayLoader(CoreDataSource.LOCAL, "init-fail")
                appendStrictStringDecoder(
                    decodedResources = decodedResources,
                    onInitialize = {
                        if (!useWrapperTranscoder) {
                            throw IllegalStateException("init boom")
                        }
                    },
                )
                appendStringEncoder()
                if (useWrapperTranscoder) {
                    register(
                        String::class,
                        DisplayResult::class,
                        object : CoreResourceTranscoder<String, DisplayResult> {
                            override fun transcode(
                                toTranscode: CoreResource<String>,
                                options: CoreOptions,
                            ): CoreResource<DisplayResult> =
                                StrictTypedResource(
                                        value = DisplayResult(toTranscode.get()),
                                        resourceClass = DisplayResult::class,
                                        size = toTranscode.size,
                                        onInitialize = { throw IllegalStateException("init boom") },
                                        delegate = toTranscode,
                                    )
                                    .also { wrapperResource = it }
                        },
                    )
                }
            }

        val transcodeClass = if (useWrapperTranscoder) DisplayResult::class else String::class
        val (readyResource, failedException) =
            runDecodeJob(
                dispatchers = dispatchers,
                registry = registry,
                diskCache = diskCache,
                diskCacheStrategy = strategy,
                transcodeClass = transcodeClass,
                model = "init-fail",
                engineKey = "init-fail-$strategy-$useWrapperTranscoder",
            )

        assertNull(readyResource)
        val err = assertNotNull(failedException)
        assertTrue(err.causes.any { it.message == "init boom" })
        assertEquals(0, diskCache.putCalls)
        assertEquals(1, decodedResources.size)
        assertEquals(1, decodedResources.single().recycleCount)
        if (useWrapperTranscoder) {
            assertEquals(1, assertNotNull(wrapperResource).recycleCount)
        }
    }

    @Test
    public fun cancellationBeforeNotifyRecyclesAndUnlocksDeferredEncodeResource() = runTest {
        val dispatchers = testDispatchers()
        val diskCache = CountingDiskCache()
        val decodedResources = ArrayList<StrictStringResource>()
        lateinit var jobRef: CoreDecodeJob<String>

        val registry =
            CoreRegistry().apply {
                appendSingleByteArrayLoader(CoreDataSource.LOCAL, "cancel-pre-notify")
                appendStrictStringDecoder(
                    decodedResources = decodedResources,
                    onInitialize = { jobRef.cancel() },
                )
                appendStringEncoder()
            }

        var readyCalled = false
        var failedCalled = false
        val helper =
            buildDecodeHelper(
                registry = registry,
                model = "cancel-pre-notify",
                transcodeClass = String::class,
                diskCacheStrategy = CoreDiskCacheStrategy.RESOURCE,
                diskCache = diskCache,
            )
        jobRef =
            CoreDecodeJob(
                decodeHelper = helper,
                dispatchers = dispatchers,
                engineKey = CoreObjectKey("cancel-pre-notify-key"),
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
                            readyCalled = true
                        }

                        override fun onLoadFailed(e: CoreGlideException) {
                            failedCalled = true
                        }
                    },
            )

        jobRef.run()

        assertFalse(readyCalled)
        assertFalse(failedCalled)
        assertEquals(0, diskCache.putCalls)
        assertEquals(1, decodedResources.single().recycleCount)
    }

    @Test
    public fun cancellationExceptionInInitializeRecyclesAndUnlocksDeferredEncodeResource() =
        runTest {
            val dispatchers = testDispatchers()
            val diskCache = CountingDiskCache()
            val decodedResources = ArrayList<StrictStringResource>()
            val registry =
                CoreRegistry().apply {
                    appendSingleByteArrayLoader(CoreDataSource.LOCAL, "cancel-ex-init")
                    appendStrictStringDecoder(
                        decodedResources = decodedResources,
                        onInitialize = { throw CancellationException("cancelled in init") },
                    )
                    appendStringEncoder()
                }

            var readyCalled = false
            var failedCalled = false
            val job =
                CoreDecodeJob(
                    decodeHelper =
                        buildDecodeHelper(
                            registry = registry,
                            model = "cancel-ex-init",
                            transcodeClass = String::class,
                            diskCacheStrategy = CoreDiskCacheStrategy.RESOURCE,
                            diskCache = diskCache,
                        ),
                    dispatchers = dispatchers,
                    engineKey = CoreObjectKey("cancel-ex-init-key"),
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
                                readyCalled = true
                            }

                            override fun onLoadFailed(e: CoreGlideException) {
                                failedCalled = true
                            }
                        },
                )

            assertFailsWith<CancellationException> { job.run() }

            assertFalse(readyCalled)
            assertFalse(failedCalled)
            assertEquals(0, diskCache.putCalls)
            assertEquals(1, decodedResources.single().recycleCount)
        }

    @Test
    public fun callbackExceptionAfterNotifyPreservesUnlockOnlySemantics300() = runTest {
        val dispatchers = testDispatchers()
        val diskCache = CountingDiskCache()
        val decodedResources = ArrayList<StrictStringResource>()
        var deliveredResource: CoreResource<String>? = null
        val registry =
            CoreRegistry().apply {
                appendSingleByteArrayLoader(CoreDataSource.LOCAL, "cb-300")
                appendStrictStringDecoder(decodedResources)
                appendStringEncoder()
            }

        val job =
            CoreDecodeJob(
                decodeHelper =
                    buildDecodeHelper(
                        registry = registry,
                        model = "cb-300",
                        transcodeClass = String::class,
                        diskCacheStrategy = CoreDiskCacheStrategy.RESOURCE,
                        diskCache = diskCache,
                    ),
                dispatchers = dispatchers,
                engineKey = CoreObjectKey("cb-300-key"),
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
                            deliveredResource = resource
                            throw CoreCallbackException(IllegalStateException("cb boom"))
                        }

                        override fun onLoadFailed(e: CoreGlideException) {
                            throw AssertionError("Unexpected onLoadFailed: $e")
                        }
                    },
            )

        assertFailsWith<CoreCallbackException> { job.run() }

        val decodedResource = decodedResources.single()
        assertEquals(0, decodedResource.recycleCount)
        assertNotNull(deliveredResource).recycle()
        assertEquals(1, decodedResource.recycleCount)
        assertEquals(0, diskCache.putCalls)
    }
}

private class StrictStringResource(
    private val text: String,
    private val onInitialize: () -> Unit = {},
) : CoreResource<String>, CoreInitializable {
    var recycleCount: Int = 0
        private set

    override val resourceClass: KClass<String> = String::class

    override fun get(): String = text

    override val size: Int = text.length

    override fun initialize() {
        onInitialize()
    }

    override fun recycle() {
        recycleCount++
        check(recycleCount == 1) { "Resource recycled more than once ($recycleCount): $text" }
    }
}

private class PathOnePayload(val text: String)

private class PathTwoPayload(val text: String)

private class DisplayResult(val text: String)

private class StrictTypedResource<T : Any>(
    private val value: T,
    override val resourceClass: KClass<T>,
    override val size: Int,
    private val onInitialize: () -> Unit = {},
    private val delegate: CoreResource<*>? = null,
) : CoreResource<T>, CoreInitializable {
    var recycleCount: Int = 0
        private set

    override fun get(): T = value

    override fun initialize() {
        onInitialize()
    }

    override fun recycle() {
        recycleCount++
        check(recycleCount == 1) { "Resource recycled more than once ($recycleCount)" }
        delegate?.recycle()
    }
}

private class StringRewinder(private val value: String) : CoreDataRewinder<String> {
    override fun rewindAndGet(): String = value

    override fun cleanup() = Unit
}

private class CountingDiskCache : CoreDiskCache {
    var putCalls: Int = 0
        private set

    override suspend fun get(key: CoreKey): CoreDiskCache.Snapshot? = null

    override suspend fun put(key: CoreKey, writer: suspend (BufferedSink) -> Boolean) {
        putCalls++
        writer(Buffer())
    }

    override suspend fun delete(key: CoreKey) = Unit

    override suspend fun clear() = Unit
}

private fun passthroughDecodeCallback(): CoreDecodePath.DecodeCallback<String> =
    object : CoreDecodePath.DecodeCallback<String> {
        override fun onResourceDecoded(resource: CoreResource<String>): CoreResource<String> =
            resource
    }

private fun createStrictStringDecodePath(
    decodedResources: MutableList<StrictStringResource>,
    transcoder: CoreResourceTranscoder<String, DisplayResult>,
): CoreDecodePath<String, String, DisplayResult> =
    CoreDecodePath(
        dataClass = String::class,
        resourceClass = String::class,
        transcodeClass = DisplayResult::class,
        decoders =
            listOf(
                object : CoreResourceDecoder<String, String> {
                    override fun handles(source: String, options: CoreOptions): Boolean = true

                    override fun decode(
                        source: String,
                        width: Int,
                        height: Int,
                        options: CoreOptions,
                    ): CoreResource<String> =
                        StrictStringResource(source).also { decodedResources.add(it) }
                }
            ),
        transcoder = transcoder,
    )

@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun createSeededDiskCache(
    dispatcher: TestDispatcher,
    directory: String,
    cacheKey: CoreKey,
    payload: String,
): CoreDiskLruCacheWrapper =
    CoreDiskLruCacheWrapper(
            fileSystem = FakeFileSystem(),
            directory = directory.toPath(),
            maxSize = 1024L * 1024L,
            dispatcher = dispatcher,
        )
        .apply {
            put(cacheKey) { sink ->
                sink.writeUtf8(payload)
                true
            }
        }

private fun defaultStringResourceCacheKey(sourceKey: CoreKey): CoreResourceCacheKey =
    CoreResourceCacheKey(
        sourceKey = sourceKey,
        signature = CoreEmptySignature,
        width = 32,
        height = 32,
        transformation = null,
        decodedResourceClass = String::class,
        options = CoreOptions(),
    )

@Suppress("LongParameterList")
private fun createMultiStageRegistry(
    primaryKey: CoreKey,
    alternateKey: CoreKey,
    fetchCounter: AtomicInt,
    stage1Resources: MutableList<StrictStringResource>,
    stage2Resources: MutableList<StrictStringResource>,
    throwFromStage1Transcode: Boolean,
    onResourceEncode: () -> Unit,
): CoreRegistry =
    CoreRegistry().apply {
        appendAlternateKeyByteArrayLoader(primaryKey, alternateKey, fetchCounter)
        appendByteArraySourceEncoder()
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
                ): CoreResource<String> {
                    val text = source.decodeToString()
                    val res = StrictStringResource(text)
                    if (text == "stage1-alt") stage1Resources.add(res) else stage2Resources.add(res)
                    return res
                }
            },
        )
        appendStringEncoder(onResourceEncode)
        register(
            String::class,
            DisplayResult::class,
            object : CoreResourceTranscoder<String, DisplayResult> {
                override fun transcode(
                    toTranscode: CoreResource<String>,
                    options: CoreOptions,
                ): CoreResource<DisplayResult>? {
                    if (toTranscode.get() == "stage1-alt") {
                        if (throwFromStage1Transcode) {
                            throw CoreGlideException("stage1 transcode failed")
                        }
                        return null
                    }
                    return StrictTypedResource(
                        value = DisplayResult(toTranscode.get()),
                        resourceClass = DisplayResult::class,
                        size = toTranscode.size,
                        delegate = toTranscode,
                    )
                }
            },
        )
    }

private fun createMultiPathRegistry(
    pathOneResources: MutableList<StrictTypedResource<PathOnePayload>>,
    pathTwoResources: MutableList<StrictTypedResource<PathTwoPayload>>,
    throwFromPath1Transcode: Boolean,
    onPathOneEncode: () -> Unit,
): CoreRegistry =
    CoreRegistry().apply {
        appendSingleByteArrayLoader(CoreDataSource.LOCAL, "multi-path")
        append(
            ByteArray::class,
            PathOnePayload::class,
            object : CoreResourceDecoder<ByteArray, PathOnePayload> {
                override fun handles(source: ByteArray, options: CoreOptions): Boolean = true

                override fun decode(
                    source: ByteArray,
                    width: Int,
                    height: Int,
                    options: CoreOptions,
                ): CoreResource<PathOnePayload> =
                    StrictTypedResource(
                            value = PathOnePayload(source.decodeToString()),
                            resourceClass = PathOnePayload::class,
                            size = source.size,
                        )
                        .also { pathOneResources.add(it) }
            },
        )
        append(
            PathOnePayload::class,
            object : CoreResourceEncoder<PathOnePayload> {
                override fun getEncodeStrategy(options: CoreOptions): CoreEncodeStrategy =
                    CoreEncodeStrategy.TRANSFORMED

                override fun encode(
                    data: CoreResource<PathOnePayload>,
                    sink: BufferedSink,
                    options: CoreOptions,
                ): Boolean {
                    onPathOneEncode()
                    sink.writeUtf8(data.get().text)
                    return true
                }
            },
        )
        register(
            PathOnePayload::class,
            DisplayResult::class,
            object : CoreResourceTranscoder<PathOnePayload, DisplayResult> {
                override fun transcode(
                    toTranscode: CoreResource<PathOnePayload>,
                    options: CoreOptions,
                ): CoreResource<DisplayResult>? {
                    if (throwFromPath1Transcode) {
                        throw CoreGlideException("path1 transcode failed")
                    }
                    return null
                }
            },
        )
        append(
            ByteArray::class,
            PathTwoPayload::class,
            object : CoreResourceDecoder<ByteArray, PathTwoPayload> {
                override fun handles(source: ByteArray, options: CoreOptions): Boolean = true

                override fun decode(
                    source: ByteArray,
                    width: Int,
                    height: Int,
                    options: CoreOptions,
                ): CoreResource<PathTwoPayload> =
                    StrictTypedResource(
                            value = PathTwoPayload("p2:${source.decodeToString()}"),
                            resourceClass = PathTwoPayload::class,
                            size = source.size,
                        )
                        .also { pathTwoResources.add(it) }
            },
        )
        register(
            PathTwoPayload::class,
            DisplayResult::class,
            object : CoreResourceTranscoder<PathTwoPayload, DisplayResult> {
                override fun transcode(
                    toTranscode: CoreResource<PathTwoPayload>,
                    options: CoreOptions,
                ): CoreResource<DisplayResult> =
                    StrictTypedResource(
                        value = DisplayResult(toTranscode.get().text),
                        resourceClass = DisplayResult::class,
                        size = toTranscode.size,
                        delegate = toTranscode,
                    )
            },
        )
    }

@Suppress("LongParameterList")
private fun <T : Any> buildDecodeHelper(
    registry: CoreRegistry,
    model: String,
    transcodeClass: KClass<T>,
    diskCacheStrategy: CoreDiskCacheStrategy,
    diskCache: CoreDiskCache,
    transformations: Map<KClass<*>, CoreTransformation<*>> = emptyMap(),
    isScaleOnlyOrNoTransform: Boolean = true,
): CoreDecodeHelper<T> =
    CoreDecodeHelper(
        registry = registry,
        model = model,
        signature = CoreEmptySignature,
        width = 32,
        height = 32,
        resourceClass = Any::class,
        transcodeClass = transcodeClass,
        transformations = transformations,
        options = CoreOptions(),
        diskCacheStrategy = diskCacheStrategy,
        diskCache = diskCache,
        isTransformationRequired = false,
        isScaleOnlyOrNoTransform = isScaleOnlyOrNoTransform,
        priority = CorePriority.NORMAL,
    )

@Suppress("LongParameterList")
private suspend fun <T : Any> runDecodeJob(
    dispatchers: GlideDispatchers,
    registry: CoreRegistry,
    diskCache: CoreDiskCache,
    diskCacheStrategy: CoreDiskCacheStrategy,
    transcodeClass: KClass<T>,
    model: String,
    engineKey: String,
    transformations: Map<KClass<*>, CoreTransformation<*>> = emptyMap(),
    isScaleOnlyOrNoTransform: Boolean = true,
    onReadyDetails: (CoreDataSource, Boolean) -> Unit = { _, _ -> },
): Pair<CoreResource<T>?, CoreGlideException?> {
    var readyResource: CoreResource<T>? = null
    var failedException: CoreGlideException? = null
    val helper =
        buildDecodeHelper(
            registry = registry,
            model = model,
            transcodeClass = transcodeClass,
            diskCacheStrategy = diskCacheStrategy,
            diskCache = diskCache,
            transformations = transformations,
            isScaleOnlyOrNoTransform = isScaleOnlyOrNoTransform,
        )
    val job =
        CoreDecodeJob(
            decodeHelper = helper,
            dispatchers = dispatchers,
            engineKey = CoreObjectKey(engineKey),
            onlyRetrieveFromCache = false,
            useUnlimitedSourcePool = false,
            useAnimationPool = false,
            callback =
                object : CoreDecodeJob.Callback<T> {
                    override fun onResourceReady(
                        resource: CoreResource<T>,
                        dataSource: CoreDataSource,
                        isLoadedFromAlternateCacheKey: Boolean,
                    ) {
                        readyResource = resource
                        onReadyDetails(dataSource, isLoadedFromAlternateCacheKey)
                    }

                    override fun onLoadFailed(e: CoreGlideException) {
                        failedException = e
                    }
                },
        )
    job.run()
    return readyResource to failedException
}

private fun CoreRegistry.appendSingleByteArrayLoader(dataSource: CoreDataSource, payload: String) {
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
                                ) = callback.onDataReady(payload.encodeToByteArray())

                                override fun cleanup() = Unit

                                override fun cancel() = Unit

                                override val dataClass: KClass<ByteArray> = ByteArray::class

                                override val dataSource: CoreDataSource = dataSource
                            },
                        )

                    override fun handles(model: String): Boolean = true
                }

            override fun teardown() = Unit
        },
    )
}

private fun CoreRegistry.appendAlternateKeyByteArrayLoader(
    primaryKey: CoreKey,
    alternateKey: CoreKey,
    fetchCounter: AtomicInt,
) {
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
                            sourceKey = primaryKey,
                            alternateKeys = listOf(alternateKey),
                            fetcher =
                                object : CoreDataFetcher<ByteArray> {
                                    override fun loadData(
                                        priority: CorePriority,
                                        callback: CoreDataFetcher.DataCallback<in ByteArray>,
                                    ) {
                                        fetchCounter.incrementAndGet()
                                        callback.onDataReady("stage2-src".encodeToByteArray())
                                    }

                                    override fun cleanup() = Unit

                                    override fun cancel() = Unit

                                    override val dataClass: KClass<ByteArray> = ByteArray::class

                                    override val dataSource: CoreDataSource = CoreDataSource.REMOTE
                                },
                        )

                    override fun handles(model: String): Boolean = true
                }

            override fun teardown() = Unit
        },
    )
}

private fun CoreRegistry.appendByteArraySourceEncoder() {
    append(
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
}

private fun CoreRegistry.appendStrictStringDecoder(
    decodedResources: MutableList<StrictStringResource>,
    onInitialize: () -> Unit = {},
) {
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
            ): CoreResource<String> =
                StrictStringResource(text = source.decodeToString(), onInitialize = onInitialize)
                    .also { decodedResources.add(it) }
        },
    )
}

private fun CoreRegistry.appendStringEncoder(onEncode: () -> Unit = {}) {
    append(
        String::class,
        object : CoreResourceEncoder<String> {
            override fun getEncodeStrategy(options: CoreOptions): CoreEncodeStrategy =
                CoreEncodeStrategy.TRANSFORMED

            override fun encode(
                data: CoreResource<String>,
                sink: BufferedSink,
                options: CoreOptions,
            ): Boolean {
                onEncode()
                sink.writeUtf8(data.get())
                return true
            }
        },
    )
}
