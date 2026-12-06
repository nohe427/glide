package com.bumptech.glide.core.coroutines

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.LoadState
import com.bumptech.glide.core.concurrent.AtomicInt
import com.bumptech.glide.core.glideCore
import com.bumptech.glide.core.imageRequest
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreEncoder
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.coroutines.CoroutineContext
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okio.BufferedSink

@OptIn(ExperimentalCoroutinesApi::class)
public class GlideFlowsTest {
    private class TrackedStringResource(private val value: String, override val size: Int = 64) :
        CoreResource<String> {
        var recycleCount: Int = 0
            private set

        override val resourceClass: KClass<String> = String::class

        override fun get(): String = value

        override fun recycle() {
            recycleCount++
        }
    }

    private class FailingDispatcher : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            throw AssertionError("Synchronous memory hit must perform ZERO dispatcher hops")
        }
    }

    private fun registerStringPipeline(
        registry: CoreRegistry,
        fetchCount: AtomicInt = AtomicInt(0),
        cancelCount: AtomicInt = AtomicInt(0),
        pendingCallbacks: MutableList<CoreDataFetcher.DataCallback<in ByteArray>>? = null,
        failFetch: Boolean = false,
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
                                        fetchCount.incrementAndGet()
                                        when {
                                            failFetch ->
                                                callback.onLoadFailed(
                                                    IllegalStateException("network failure")
                                                )
                                            pendingCallbacks != null ->
                                                pendingCallbacks.add(callback)
                                            else ->
                                                callback.onDataReady(
                                                    "img:$model".encodeToByteArray()
                                                )
                                        }
                                    }

                                    override fun cleanup() {
                                        // No-op in test fetcher.
                                    }

                                    override fun cancel() {
                                        cancelCount.incrementAndGet()
                                    }

                                    override val dataClass: KClass<ByteArray> = ByteArray::class
                                    override val dataSource: CoreDataSource = CoreDataSource.REMOTE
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
                ): CoreResource<String> = TrackedStringResource(source.decodeToString())
            },
        )
    }

    @Test
    public fun imageRequestFlowEmitsLoadingThenSuccessAndReleasesOnCancellation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val memoryCache = LruCoreMemoryCache(size = 1024L * 1024L)
        val core = glideCore {
            memoryCache(memoryCache)
            dispatchers(dispatchers)
            components { registerStringPipeline(this) }
        }
        try {
            val request =
                imageRequest<String>("flow-ext") {
                    config {
                        override(48, 48)
                        placeholder("ph-ext")
                    }
                    scope(this@runTest)
                }

            val states = request.flow(core).take(2).toList()
            assertEquals(2, states.size)
            assertEquals(LoadState.Loading("ph-ext"), states[0])
            val success = assertIs<LoadState.Success<String>>(states[1])
            assertEquals("img:flow-ext", success.value)
            assertEquals(CoreDataSource.REMOTE, success.dataSource)

            assertEquals(0, core.engine.activeJobCount)
            assertTrue(
                memoryCache.currentSize > 0,
                "Expected resource to be released back into memoryCache when flow cancels",
            )
        } finally {
            core.shutdown()
        }
    }

    @Test
    public fun imageRequestFlowEmitsLoadingThenFailureForNullAndFailingLoads() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val core = glideCore {
            dispatchers(dispatchers)
            components { registerStringPipeline(this, failFetch = true) }
        }
        try {
            val nullStates =
                imageRequest<String>(null) {
                        config {
                            placeholder("ph")
                            fallback("fb")
                        }
                    }
                    .flow(core)
                    .toList()
            assertEquals(2, nullStates.size)
            assertEquals(LoadState.Loading("ph"), nullStates[0])
            val nullFailure = assertIs<LoadState.Failure>(nullStates[1])
            assertEquals("fb", nullFailure.errorToken)

            val errorStates =
                imageRequest<String>("bad-remote") {
                        config {
                            placeholder("ph-err")
                            error("err-token")
                        }
                        scope(this@runTest)
                    }
                    .flow(core)
                    .toList()
            assertEquals(2, errorStates.size)
            assertEquals(LoadState.Loading("ph-err"), errorStates[0])
            val remoteFailure = assertIs<LoadState.Failure>(errorStates[1])
            assertEquals("err-token", remoteFailure.errorToken)
        } finally {
            core.shutdown()
        }
    }

    @Test
    public fun glideCoreFlowOverloadsWorkWithKClassAndReifiedDsl() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val memoryCache = LruCoreMemoryCache(size = 1024L * 1024L)
        val core = glideCore {
            memoryCache(memoryCache)
            dispatchers(dispatchers)
            components { registerStringPipeline(this) }
        }
        try {
            val customConfig =
                RequestConfig.DEFAULT.copy {
                    override(32, 32)
                    placeholder("kclass-ph")
                }
            val kclassStates =
                core.flow("kclass-model", String::class, customConfig).take(2).toList()
            assertEquals(LoadState.Loading("kclass-ph"), kclassStates[0])
            assertEquals(
                "img:kclass-model",
                assertIs<LoadState.Success<String>>(kclassStates[1]).value,
            )

            val reifiedStates =
                core
                    .flow<String>("reified-model") {
                        config {
                            override(32, 32)
                            placeholder("reified-ph")
                        }
                        scope(this@runTest)
                    }
                    .take(2)
                    .toList()
            assertEquals(LoadState.Loading("reified-ph"), reifiedStates[0])
            assertEquals(
                "img:reified-model",
                assertIs<LoadState.Success<String>>(reifiedStates[1]).value,
            )
        } finally {
            core.shutdown()
        }
    }

    @Test
    public fun glideCoreFlowCancelsUnderlyingLoadOnMidFlightCancellation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val pending = mutableListOf<CoreDataFetcher.DataCallback<in ByteArray>>()
        val cancelCount = AtomicInt(0)
        val pendingCore = glideCore {
            dispatchers(dispatchers)
            components {
                registerStringPipeline(
                    registry = this,
                    cancelCount = cancelCount,
                    pendingCallbacks = pending,
                )
            }
        }
        try {
            val first =
                pendingCore
                    .flow<String>("cancel-flow") {
                        config { placeholder("wait") }
                        scope(this@runTest)
                    }
                    .first()
            assertEquals(LoadState.Loading("wait"), first)
            advanceUntilIdle()
            assertEquals(0, pendingCore.engine.activeJobCount)
        } finally {
            pendingCore.shutdown()
        }
    }

    @Test
    public fun awaitReturnsSuccessWithReleaseHandleAndThrowsOnFailure() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val memoryCache = LruCoreMemoryCache(size = 1024L * 1024L)
        val core = glideCore {
            memoryCache(memoryCache)
            dispatchers(dispatchers)
            components { registerStringPipeline(this) }
        }
        try {
            val request =
                imageRequest<String>("await-item") {
                    config { override(64, 64) }
                    scope(this@runTest)
                }

            val success = request.await(core)
            assertEquals("img:await-item", success.value)
            assertEquals(CoreDataSource.REMOTE, success.dataSource)
            val handle = assertNotNull(success.releaseHandle)
            assertFalse(handle.isReleased)

            success.release()
            assertTrue(handle.isReleased)
            assertTrue(memoryCache.currentSize > 0)

            // Subsequent await hits memory cache.
            val cached = request.await(core)
            assertEquals("img:await-item", cached.value)
            assertEquals(CoreDataSource.MEMORY_CACHE, cached.dataSource)
            cached.release()

            // GlideCore KClass and reified await helpers.
            val kclassSuccess = core.await("await-kclass", String::class)
            assertEquals("img:await-kclass", kclassSuccess.value)
            kclassSuccess.release()

            val reifiedSuccess =
                core.await<String>("await-reified") {
                    config { override(16, 16) }
                    scope(this@runTest)
                }
            assertEquals("img:await-reified", reifiedSuccess.value)
            reifiedSuccess.release()

            // Null model throws CoreGlideException.
            assertFailsWith<CoreGlideException> { imageRequest<String>(null).await(core) }
        } finally {
            core.shutdown()
        }

        // Failing loader throws CoreGlideException.
        val failingCore = glideCore {
            dispatchers(dispatchers)
            components { registerStringPipeline(this, failFetch = true) }
        }
        try {
            assertFailsWith<CoreGlideException> {
                imageRequest<String>("will-fail") { scope(this@runTest) }.await(failingCore)
            }
        } finally {
            failingCore.shutdown()
        }
    }

    @Test
    public fun awaitCancellationCancelsInFlightLoadWithoutLeaking() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val pendingCallbacks = mutableListOf<CoreDataFetcher.DataCallback<in ByteArray>>()
        val cancelCount = AtomicInt(0)
        val core = glideCore {
            dispatchers(dispatchers)
            components {
                registerStringPipeline(
                    registry = this,
                    cancelCount = cancelCount,
                    pendingCallbacks = pendingCallbacks,
                )
            }
        }
        try {
            var caughtCancellation = false
            val job =
                launch(dispatcher) {
                    try {
                        imageRequest<String>("await-cancel") {
                                config { override(32, 32) }
                                scope(this@runTest)
                            }
                            .await(core)
                    } catch (e: CancellationException) {
                        caughtCancellation = true
                        throw e
                    }
                }
            advanceUntilIdle()
            assertEquals(1, pendingCallbacks.size)
            assertEquals(1, core.engine.activeJobCount)

            job.cancel()
            advanceUntilIdle()

            assertTrue(caughtCancellation)
            assertTrue(cancelCount.value >= 1)
            assertEquals(0, core.engine.activeJobCount)

            // Late callback delivery after cancellation must not leak or throw.
            pendingCallbacks[0].onDataReady("late-data".encodeToByteArray())
            advanceUntilIdle()
            assertEquals(0, core.engine.activeJobCount)
        } finally {
            core.shutdown()
        }
    }

    @Test
    public fun useReturnsBlockValueAndReleasesResourceOnNormalExit() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val memoryCache = LruCoreMemoryCache(size = 1024L * 1024L)
        val core = glideCore {
            memoryCache(memoryCache)
            dispatchers(dispatchers)
            components { registerStringPipeline(this) }
        }
        try {
            val request =
                imageRequest<String>("use-ok") {
                    config { override(64, 64) }
                    scope(this@runTest)
                }

            val length = request.use(core) { value -> value.length }
            assertEquals("img:use-ok".length, length)
            assertEquals(0, core.engine.activeJobCount)
            assertTrue(
                memoryCache.currentSize > 0,
                "Expected use() to release resource into memoryCache on normal exit",
            )

            // GlideCore KClass and reified use helpers.
            val kclassUpper = core.use("use-kclass", String::class) { it.uppercase() }
            assertEquals("IMG:USE-KCLASS", kclassUpper)

            val reifiedLen = core.use<String, Int>("use-reified") { it.length }
            assertEquals("img:use-reified".length, reifiedLen)
        } finally {
            core.shutdown()
        }
    }

    @Test
    public fun useReleasesResourceWhenBlockThrowsException() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val memoryCache = LruCoreMemoryCache(size = 1024L * 1024L)
        val core = glideCore {
            memoryCache(memoryCache)
            dispatchers(dispatchers)
            components { registerStringPipeline(this) }
        }
        try {
            val request =
                imageRequest<String>("use-throw") {
                    config { override(64, 64) }
                    scope(this@runTest)
                }

            val thrown =
                assertFailsWith<IllegalStateException> {
                    request.use(core) { value ->
                        assertEquals("img:use-throw", value)
                        throw IllegalStateException("block failed")
                    }
                }
            assertEquals("block failed", thrown.message)
            assertEquals(0, core.engine.activeJobCount)
            assertTrue(
                memoryCache.currentSize > 0,
                "Expected use() to release resource into memoryCache when block throws",
            )

            // Confirm cached resource can be retrieved synchronously from memory cache.
            val hit = request.await(core)
            assertEquals(CoreDataSource.MEMORY_CACHE, hit.dataSource)
            hit.release()
        } finally {
            core.shutdown()
        }
    }

    @Test
    public fun useReleasesResourceWhenCancelledInsideBlock() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val memoryCache = LruCoreMemoryCache(size = 1024L * 1024L)
        val core = glideCore {
            memoryCache(memoryCache)
            dispatchers(dispatchers)
            components { registerStringPipeline(this) }
        }
        try {
            val request =
                imageRequest<String>("use-cancel-block") {
                    config { override(64, 64) }
                    scope(this@runTest)
                }
            val enteredBlock = CompletableDeferred<Unit>()
            val neverCompletes = CompletableDeferred<Unit>()
            var caughtCancellation = false

            val job =
                launch(dispatcher) {
                    try {
                        request.use(core) { value ->
                            assertEquals("img:use-cancel-block", value)
                            enteredBlock.complete(Unit)
                            neverCompletes.await()
                        }
                    } catch (e: CancellationException) {
                        caughtCancellation = true
                        throw e
                    }
                }

            enteredBlock.await()
            assertEquals(0L, memoryCache.currentSize)

            job.cancel()
            advanceUntilIdle()

            assertTrue(caughtCancellation)
            assertEquals(0, core.engine.activeJobCount)
            assertTrue(
                memoryCache.currentSize > 0,
                "Expected use() to release resource into memoryCache when cancelled inside block",
            )
        } finally {
            core.shutdown()
        }
    }

    @Test
    public fun useThrowsCoreGlideExceptionWithoutInvokingBlockOnFailure() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val core = glideCore {
            dispatchers(dispatchers)
            components { registerStringPipeline(this, failFetch = true) }
        }
        try {
            var blockInvoked = false
            assertFailsWith<CoreGlideException> {
                imageRequest<String>(null).use(core) {
                    blockInvoked = true
                    it
                }
            }
            assertFalse(blockInvoked)

            assertFailsWith<CoreGlideException> {
                imageRequest<String>("fail-use") { scope(this@runTest) }
                    .use(core) {
                        blockInvoked = true
                        it
                    }
            }
            assertFalse(blockInvoked)
        } finally {
            core.shutdown()
        }
    }

    @Test
    public fun preloadExtensionWarmsMemoryCacheForSynchronousAwaitHit() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val memoryCache = LruCoreMemoryCache(size = 1024L * 1024L)
        val core = glideCore {
            memoryCache(memoryCache)
            dispatchers(dispatchers)
            components { registerStringPipeline(this) }
        }
        try {
            val request =
                imageRequest<String>("preload-ext") {
                    config { override(64, 64) }
                    scope(this@runTest)
                }

            request.preload(core)
            assertTrue(memoryCache.currentSize > 0)

            val failingDispatcher = FailingDispatcher()
            val syncCore = glideCore {
                memoryCache(memoryCache)
                dispatchers(
                    GlideDispatchers(
                        failingDispatcher,
                        failingDispatcher,
                        failingDispatcher,
                        failingDispatcher,
                    )
                )
            }
            try {
                val hit = request.await(syncCore)
                assertEquals("img:preload-ext", hit.value)
                assertEquals(CoreDataSource.MEMORY_CACHE, hit.dataSource)
                hit.release()
            } finally {
                syncCore.shutdown()
            }
        } finally {
            core.shutdown()
        }
    }
}
