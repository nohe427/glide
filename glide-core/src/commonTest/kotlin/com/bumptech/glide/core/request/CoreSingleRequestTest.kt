package com.bumptech.glide.core.request

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreEncoder
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreCallbackExecutor
import com.bumptech.glide.core.load.engine.CoreEngine
import com.bumptech.glide.core.load.engine.CoreEngineKey
import com.bumptech.glide.core.load.engine.CoreEngineResource
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModel
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.request.target.CoreSizeReadyCallback
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.request.transition.CoreTransition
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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okio.BufferedSink

@OptIn(ExperimentalCoroutinesApi::class)
public class CoreSingleRequestTest {
    private class StringResource(private val value: String, override val size: Int = 64) :
        CoreResource<String> {
        var recycleCount: Int = 0

        override val resourceClass: KClass<String> = String::class

        override fun get(): String = value

        override fun recycle() {
            recycleCount++
        }
    }

    private class IntResource(private val value: Int, override val size: Int = 16) :
        CoreResource<Int> {
        var recycleCount: Int = 0

        override val resourceClass: KClass<Int> = Int::class

        override fun get(): Int = value

        override fun recycle() {
            recycleCount++
        }
    }

    private class RecordingTarget<R, P>(
        private val width: Int = 100,
        private val height: Int = 100,
        private val immediateSize: Boolean = true,
        private val onReadyHook: (R) -> Unit = {},
        private val onFailedHook: (P?) -> Unit = {},
    ) : CoreTarget<R, P> {
        override var request: CoreRequest? = null
        val startedPlaceholders = mutableListOf<P?>()
        val failedPlaceholders = mutableListOf<P?>()
        val clearedPlaceholders = mutableListOf<P?>()
        val readyResources = mutableListOf<R>()
        var pendingSizeCallback: CoreSizeReadyCallback? = null

        override fun onLoadStarted(placeholder: P?) {
            startedPlaceholders.add(placeholder)
        }

        override fun onLoadFailed(errorPlaceholder: P?) {
            failedPlaceholders.add(errorPlaceholder)
            onFailedHook(errorPlaceholder)
        }

        override fun onResourceReady(resource: R, transition: CoreTransition<in R, *>?) {
            readyResources.add(resource)
            onReadyHook(resource)
        }

        override fun onLoadCleared(placeholder: P?) {
            clearedPlaceholders.add(placeholder)
        }

        override fun getSize(cb: CoreSizeReadyCallback) {
            if (immediateSize) {
                cb.onSizeReady(width, height)
            } else {
                pendingSizeCallback = cb
            }
        }

        override fun removeCallback(cb: CoreSizeReadyCallback) {
            if (pendingSizeCallback == cb) {
                pendingSizeCallback = null
            }
        }
    }

    private class FailingDispatcher : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            throw AssertionError("Synchronous memory hit must perform ZERO dispatcher hops")
        }
    }

    private class CustomModel(private val id: String, private val source: String) : CoreModel {
        override fun isEquivalentTo(other: Any?): Boolean =
            other is CustomModel && id == other.id && source == other.source

        override fun equals(other: Any?): Boolean = other is CustomModel && id == other.id

        override fun hashCode(): Int = id.hashCode()
    }

    private fun createStringRegistry(
        failDecode: Boolean = false,
        onDimensions: (Int, Int) -> Unit = { _, _ -> },
    ): CoreRegistry =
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
                                onDimensions(width, height)
                                val fetcher =
                                    object : CoreDataFetcher<ByteArray> {
                                        override fun loadData(
                                            priority: CorePriority,
                                            callback: CoreDataFetcher.DataCallback<in ByteArray>,
                                        ) {
                                            if (failDecode) {
                                                callback.onLoadFailed(
                                                    IllegalStateException("fetch failed")
                                                )
                                            } else {
                                                callback.onDataReady(
                                                    "decoded:$model".encodeToByteArray()
                                                )
                                            }
                                        }

                                        override fun cleanup() {
                                            // No-op in test fetcher.
                                        }

                                        override fun cancel() {
                                            // No-op in test fetcher.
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
                        // No-op in test factory.
                    }
                },
            )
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
                    ): CoreResource<String> = StringResource(source.decodeToString())
                },
            )
        }

    @Test
    public fun synchronousMemoryHitCompletesWithZeroDispatcherHops() = runTest {
        val memoryCache = LruCoreMemoryCache(size = 1024L * 1024L)
        val failingDispatcher = FailingDispatcher()
        val dispatchers =
            GlideDispatchers(
                diskDispatcher = failingDispatcher,
                sourceDispatcher = failingDispatcher,
                sourceUnlimitedDispatcher = failingDispatcher,
                animationDispatcher = failingDispatcher,
            )
        val engine = CoreEngine(memoryCache = memoryCache, dispatchers = dispatchers)
        try {
            val key =
                CoreEngineKey(
                    model = "cached-url",
                    signature = CoreEmptySignature,
                    width = 80,
                    height = 60,
                    resourceClass = Any::class,
                    transcodeClass = String::class,
                    transformations = emptyMap(),
                    options = CoreOptions(),
                )
            memoryCache.put(key, StringResource("from-memory"))

            val target = RecordingTarget<String, String>()
            val request =
                CoreSingleRequest(
                    registry = CoreRegistry(),
                    engine = engine,
                    model = "cached-url",
                    transcodeClass = String::class,
                    requestConfig =
                        requestConfig {
                            override(80, 60)
                            placeholder("loading")
                        },
                    target = target,
                    scope = this,
                    callbackExecutor = CoreCallbackExecutor.DIRECT,
                )

            request.begin()
            assertTrue(request.isComplete)
            assertEquals(listOf("from-memory"), target.readyResources)
            // Synchronous hit must skip onLoadStarted.
            assertTrue(target.startedPlaceholders.isEmpty())

            // Restarting a COMPLETE request re-delivers synchronously from memory.
            request.begin()
            assertEquals(listOf("from-memory", "from-memory"), target.readyResources)

            request.clear()
            assertTrue(request.isCleared)
            assertEquals(listOf<String?>("loading"), target.clearedPlaceholders)
        } finally {
            engine.shutdown()
        }
    }

    @Test
    public fun isCallingCallbacksGuardsAgainstReentrantClearAndBegin() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val engine = CoreEngine(LruCoreMemoryCache(1024L * 1024L), dispatchers = dispatchers)
        try {
            var requestRef: CoreSingleRequest<String, String>? = null
            var caughtInReady: Throwable? = null
            val target =
                RecordingTarget<String, String>(
                    onReadyHook = {
                        caughtInReady =
                            assertFailsWith<IllegalStateException> { requestRef?.clear() }
                        assertFailsWith<IllegalStateException> { requestRef?.begin() }
                    }
                )
            val request =
                CoreSingleRequest(
                    registry = createStringRegistry(),
                    engine = engine,
                    model = "item",
                    transcodeClass = String::class,
                    target = target,
                    scope = this,
                    callbackExecutor = CoreCallbackExecutor.DIRECT,
                )
            requestRef = request
            request.begin()
            advanceUntilIdle()

            assertNotNull(caughtInReady)
            assertTrue(request.isComplete)

            // Also verify re-entrancy guard inside onLoadFailed callback.
            var failRequestRef: CoreSingleRequest<String, String>? = null
            var caughtInFail: Throwable? = null
            val failTarget =
                RecordingTarget<String, String>(
                    onFailedHook = {
                        caughtInFail =
                            assertFailsWith<IllegalStateException> { failRequestRef?.clear() }
                    }
                )
            val failRequest =
                CoreSingleRequest(
                    registry = createStringRegistry(failDecode = true),
                    engine = engine,
                    model = null,
                    transcodeClass = String::class,
                    target = failTarget,
                    scope = this,
                    callbackExecutor = CoreCallbackExecutor.DIRECT,
                )
            failRequestRef = failRequest
            failRequest.begin()
            assertNotNull(caughtInFail)
        } finally {
            engine.shutdown()
        }
    }

    @Test
    public fun typeMismatchUsesKClassIsInstanceAndReleasesResource() = runTest {
        val engine = CoreEngine(LruCoreMemoryCache(1024L * 1024L))
        try {
            val target = RecordingTarget<String, String>()
            var recordedFailure: CoreGlideException? = null
            val listener =
                object : CoreRequestListener<String> {
                    override fun onLoadFailed(
                        e: CoreGlideException?,
                        model: Any?,
                        target: CoreTarget<String, *>,
                        isFirstResource: Boolean,
                    ): Boolean {
                        recordedFailure = e
                        return false
                    }

                    override fun onResourceReady(
                        resource: String,
                        model: Any,
                        target: CoreTarget<String, *>,
                        dataSource: CoreDataSource,
                        isFirstResource: Boolean,
                    ): Boolean = false
                }
            val request =
                CoreSingleRequest(
                    registry = CoreRegistry(),
                    engine = engine,
                    model = "mismatched",
                    transcodeClass = String::class,
                    requestConfig = requestConfig { error("err-token") },
                    target = target,
                    scope = this,
                    requestListeners = listOf(listener),
                    callbackExecutor = CoreCallbackExecutor.DIRECT,
                )

            var releasedCount = 0
            val wrongEngineResource =
                CoreEngineResource(
                    resource = IntResource(42),
                    isMemoryCacheable = true,
                    isRecyclable = true,
                    key = CoreObjectKey("wrong"),
                    listener = CoreEngineResource.ResourceListener { _, _ -> releasedCount++ },
                )
            wrongEngineResource.acquire()
            assertEquals(1, wrongEngineResource.acquiredCount)

            request.onResourceReady(
                resource = wrongEngineResource,
                dataSource = CoreDataSource.REMOTE,
                isLoadedFromAlternateCacheKey = false,
            )

            assertEquals(0, wrongEngineResource.acquiredCount)
            assertEquals(1, releasedCount)
            assertNotNull(recordedFailure)
            assertEquals(listOf<String?>("err-token"), target.failedPlaceholders)
            assertFalse(request.isComplete)
        } finally {
            engine.shutdown()
        }
    }

    @Test
    @Suppress("LongMethod")
    public fun experimentalListenerSizeMultiplierAndNullModelFallbackWork() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val engine = CoreEngine(LruCoreMemoryCache(1024L * 1024L), dispatchers = dispatchers)
        try {
            var observedWidth = -1
            var observedHeight = -1
            val startedModels = mutableListOf<Any?>()
            var experimentalReadyCalled = false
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

                    override fun onResourceReady(
                        resource: String,
                        model: Any,
                        target: CoreTarget<String, *>,
                        dataSource: CoreDataSource,
                        isFirstResource: Boolean,
                        isAlternateCacheKey: Boolean,
                    ): Boolean {
                        experimentalReadyCalled = true
                        return false
                    }
                }

            val target = RecordingTarget<String, String>(width = 200, height = 100)
            val request =
                CoreSingleRequest(
                    registry =
                        createStringRegistry { w, h ->
                            observedWidth = w
                            observedHeight = h
                        },
                    engine = engine,
                    model = "scaled",
                    transcodeClass = String::class,
                    requestConfig =
                        requestConfig {
                            sizeMultiplier(0.5f)
                            placeholder("ph")
                            addListener(experimentalListener)
                        },
                    target = target,
                    scope = this,
                    callbackExecutor = CoreCallbackExecutor.DIRECT,
                )

            request.begin()
            assertFailsWith<IllegalArgumentException> { request.begin() }
            assertEquals(listOf<String?>("ph"), target.startedPlaceholders)
            advanceUntilIdle()

            assertEquals(listOf<Any?>("scaled"), startedModels)
            assertEquals(100, observedWidth)
            assertEquals(50, observedHeight)
            assertTrue(experimentalReadyCalled)
            assertEquals(listOf("decoded:scaled"), target.readyResources)

            // Null model prefers fallbackToken -> errorToken -> placeholderToken.
            val nullTarget = RecordingTarget<String, String>()
            val nullRequest =
                CoreSingleRequest(
                    registry = CoreRegistry(),
                    engine = engine,
                    model = null,
                    transcodeClass = String::class,
                    requestConfig =
                        requestConfig {
                            fallback("fallback-token")
                            error("error-token")
                            placeholder("ph-token")
                        },
                    target = nullTarget,
                    scope = this,
                )
            nullRequest.begin()
            assertEquals(listOf<String?>("fallback-token"), nullTarget.failedPlaceholders)
            assertTrue(nullTarget.startedPlaceholders.isEmpty())
        } finally {
            engine.shutdown()
        }
    }

    @Test
    @Suppress("LongMethod")
    public fun singleRequestEquivalenceHonors2663AndCoreModel() = runTest {
        val engine = CoreEngine(LruCoreMemoryCache(1024L * 1024L))
        try {
            val target = RecordingTarget<String, String>()
            fun makeListener(): CoreRequestListener<String> =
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
                    ): Boolean = false
                }

            val reqA =
                CoreSingleRequest(
                    registry = CoreRegistry(),
                    engine = engine,
                    model = CustomModel("id1", "serverA"),
                    transcodeClass = String::class,
                    requestConfig =
                        requestConfig {
                            override(50, 50)
                            addListener(makeListener())
                        },
                    target = target,
                    scope = this,
                )
            val reqB =
                CoreSingleRequest(
                    registry = CoreRegistry(),
                    engine = engine,
                    model = CustomModel("id1", "serverA"),
                    transcodeClass = String::class,
                    requestConfig =
                        requestConfig {
                            override(50, 50)
                            addListener(makeListener())
                        },
                    target = target,
                    scope = this,
                )
            val reqDifferentServer =
                CoreSingleRequest(
                    registry = CoreRegistry(),
                    engine = engine,
                    model = CustomModel("id1", "serverB"),
                    transcodeClass = String::class,
                    requestConfig =
                        requestConfig {
                            override(50, 50)
                            addListener(makeListener())
                        },
                    target = target,
                    scope = this,
                )
            val reqDifferentListenerCount =
                CoreSingleRequest(
                    registry = CoreRegistry(),
                    engine = engine,
                    model = CustomModel("id1", "serverA"),
                    transcodeClass = String::class,
                    requestConfig = requestConfig { override(50, 50) },
                    target = target,
                    scope = this,
                )

            assertTrue(reqA.isEquivalentTo(reqB))
            assertFalse(reqA.isEquivalentTo(reqDifferentServer))
            assertFalse(reqA.isEquivalentTo(reqDifferentListenerCount))

            val reqDefaultSize =
                CoreSingleRequest(
                    registry = CoreRegistry(),
                    engine = engine,
                    model = "same-model",
                    transcodeClass = String::class,
                    requestConfig = RequestConfig.DEFAULT,
                    target = target,
                    scope = this,
                )
            val reqExplicitOriginal =
                CoreSingleRequest(
                    registry = CoreRegistry(),
                    engine = engine,
                    model = "same-model",
                    transcodeClass = String::class,
                    requestConfig =
                        requestConfig {
                            override(CoreTarget.SIZE_ORIGINAL, CoreTarget.SIZE_ORIGINAL)
                        },
                    target = target,
                    scope = this,
                )
            assertFalse(reqDefaultSize.isEquivalentTo(reqExplicitOriginal))
            assertFalse(reqExplicitOriginal.isEquivalentTo(reqDefaultSize))
        } finally {
            engine.shutdown()
        }
    }

    @Test
    public fun thumbnailPauseThenClearDeliversDeferredOnLoadCleared() = runTest {
        val lock = ReentrantLock()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val engine = CoreEngine(LruCoreMemoryCache(1024L * 1024L), dispatchers = dispatchers)
        try {
            val target = RecordingTarget<String, String>(immediateSize = false)
            val coordinator = CoreThumbnailRequestCoordinator(lock)
            val full =
                CoreSingleRequest(
                    registry = createStringRegistry(),
                    engine = engine,
                    requestLock = lock,
                    model = "full",
                    transcodeClass = String::class,
                    requestConfig = requestConfig { placeholder("ph") },
                    target = target,
                    scope = this,
                    requestCoordinator = coordinator,
                )
            val thumb =
                CoreSingleRequest(
                    registry = createStringRegistry(),
                    engine = engine,
                    requestLock = lock,
                    model = "thumb",
                    transcodeClass = String::class,
                    target = target,
                    scope = this,
                    requestCoordinator = coordinator,
                )
            coordinator.setRequests(full, thumb)

            coordinator.begin()
            // Pause puts full into CLEARED_WITHOUT_NOTIFICATION (canNotifyCleared is false while
            // PAUSED).
            coordinator.pause()
            assertTrue(target.clearedPlaceholders.isEmpty())
            assertTrue(full.isCleared)

            // Subsequent clear unblocks canNotifyCleared and delivers deferred onLoadCleared.
            coordinator.clear()
            assertEquals(listOf<String?>("ph"), target.clearedPlaceholders)
            assertNull(target.pendingSizeCallback)
        } finally {
            engine.shutdown()
        }
    }
}
