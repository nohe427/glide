package com.bumptech.glide.compose

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.Constraints
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.registry.MutableTypeHierarchy
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class GlideSubcompositionTest {
    @Test
    fun subcompositionScope_transitionsLoadingToSuccessWithLocalAndRemoteDataSource() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val tracker = FakeTracker()
        val core = createTestGlideCore(dispatcher, tracker)
        try {
            val manager = GlideRequestManager(core)
            val painter =
                GlidePainter(
                    requestBuilder =
                        manager
                            .load(
                                FakeModel(
                                    id = "remote-hero",
                                    width = 64,
                                    height = 32,
                                    dataSource = CoreDataSource.REMOTE,
                                )
                            )
                            .diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                            .skipMemoryCache(true),
                    size = ImmediateGlideSize(GlideSize(64, 32)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                )
            val subScope: GlideSubcompositionScope = GlideSubcompositionScopeImpl(painter)

            assertIs<RequestState.Loading>(subScope.state)

            painter.onRemembered()
            advanceUntilIdle()

            val success = assertIs<RequestState.Success>(subScope.state)
            assertEquals(CoreDataSource.REMOTE, success.dataSource)
            assertEquals(Size(64f, 32f), success.painter.intrinsicSize)
            assertEquals(Size(64f, 32f), subScope.painter.intrinsicSize)

            painter.onForgotten()
            advanceUntilIdle()

            assertIs<RequestState.Loading>(subScope.state)
            assertEquals(Size.Unspecified, subScope.painter.intrinsicSize)
            assertEquals(1, tracker.recycledCount)
        } finally {
            scope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun subcompositionScope_reportsMemoryCacheHitOnSubsequentLoad() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val tracker = FakeTracker()
        val core = createTestGlideCore(dispatcher, tracker)
        try {
            val manager = GlideRequestManager(core)
            val model = FakeModel(id = "cached-item", width = 48, height = 48)
            val firstPainter =
                GlidePainter(
                    requestBuilder = manager.load(model),
                    size = ImmediateGlideSize(GlideSize(48, 48)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                )
            val firstScope = GlideSubcompositionScopeImpl(firstPainter)

            firstPainter.onRemembered()
            advanceUntilIdle()

            val firstSuccess = assertIs<RequestState.Success>(firstScope.state)
            assertEquals(CoreDataSource.LOCAL, firstSuccess.dataSource)
            assertEquals(1, tracker.decodeCount)

            // Release first painter so the resource moves into memoryCache.
            firstPainter.onForgotten()
            advanceUntilIdle()

            val secondPainter =
                GlidePainter(
                    requestBuilder = manager.load(model),
                    size = ImmediateGlideSize(GlideSize(48, 48)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                )
            val secondScope = GlideSubcompositionScopeImpl(secondPainter)

            secondPainter.onRemembered()
            advanceUntilIdle()

            val secondSuccess = assertIs<RequestState.Success>(secondScope.state)
            assertEquals(CoreDataSource.MEMORY_CACHE, secondSuccess.dataSource)
            assertEquals(1, tracker.decodeCount)

            secondPainter.onForgotten()
            advanceUntilIdle()
        } finally {
            scope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun subcompositionScope_transitionsLoadingToFailureWithThrowable() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val tracker = FakeTracker()
        val core = createTestGlideCore(dispatcher, tracker)
        try {
            val manager = GlideRequestManager(core)
            val painter =
                GlidePainter(
                    requestBuilder = manager.load(FakeModel(id = "broken", shouldFail = true)),
                    size = ImmediateGlideSize(GlideSize(32, 32)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                )
            val subScope = GlideSubcompositionScopeImpl(painter)

            assertIs<RequestState.Loading>(subScope.state)

            painter.onRemembered()
            advanceUntilIdle()

            val failure = assertIs<RequestState.Failure>(subScope.state)
            val throwable = assertNotNull(failure.throwable)
            assertIs<CoreGlideException>(throwable)

            painter.onAbandoned()
            assertIs<RequestState.Loading>(subScope.state)
        } finally {
            scope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun subcompositionScope_waitsForValidLayoutConstraintsAndIgnoresZeroConstraints() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val tracker = FakeTracker()
        val core = createTestGlideCore(dispatcher, tracker)
        try {
            val sizeObserver = SizeObserver()
            assertNull(Constraints(maxWidth = 0, maxHeight = 120).inferredGlideSize())
            assertNull(Constraints(maxWidth = 120, maxHeight = 0).inferredGlideSize())

            val painter =
                GlidePainter(
                    requestBuilder = GlideRequestManager(core).load(FakeModel("layout", 20, 10)),
                    size = AsyncGlideSize(sizeObserver::getSize),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                )
            val subScope = GlideSubcompositionScopeImpl(painter)

            painter.onRemembered()
            advanceUntilIdle()

            assertIs<RequestState.Loading>(subScope.state)
            assertEquals(0, tracker.decodeCount)

            val resolved =
                assertNotNull(Constraints(maxWidth = 180, maxHeight = 90).inferredGlideSize())
            sizeObserver.setSize(resolved)
            advanceUntilIdle()

            val success = assertIs<RequestState.Success>(subScope.state)
            assertEquals(CoreDataSource.LOCAL, success.dataSource)
            assertEquals(180 to 90, tracker.lastRequestedSize)

            painter.onForgotten()
            advanceUntilIdle()
        } finally {
            scope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun subcompositionScope_honorsClearOnStopLifecycle() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val tracker = FakeTracker()
        val core = createTestGlideCore(dispatcher, tracker)
        try {
            val lifecycle = GlideLifecycleState(GlideLifecycleStatus.STARTED)
            val painter =
                GlidePainter(
                    requestBuilder =
                        GlideRequestManager(core)
                            .load(FakeModel("lifecycle", 40, 40))
                            .skipMemoryCache(true)
                            .clearOnStop(true),
                    size = ImmediateGlideSize(GlideSize(40, 40)),
                    scope = scope,
                    lifecycleState = lifecycle,
                )
            val subScope = GlideSubcompositionScopeImpl(painter)

            painter.onRemembered()
            advanceUntilIdle()
            assertIs<RequestState.Success>(subScope.state)
            assertEquals(0, tracker.recycledCount)

            lifecycle.stop()
            advanceUntilIdle()
            assertIs<RequestState.Loading>(subScope.state)
            assertEquals(1, tracker.recycledCount)

            lifecycle.start()
            advanceUntilIdle()
            assertIs<RequestState.Success>(subScope.state)
            assertTrue(tracker.decodeCount >= 2)

            painter.onForgotten()
            advanceUntilIdle()
            assertEquals(2, tracker.recycledCount)
        } finally {
            scope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun previewSubcompositionScope_exposesLoadingStateAndEmptyUnspecifiedPainter() {
        val previewScope: GlideSubcompositionScope = PreviewGlideSubcompositionScope()
        assertEquals(RequestState.Loading, previewScope.state)
        assertFalse(previewScope.painter is GlidePainter)
        assertIs<EmptyPlatformImagePainter>(previewScope.painter)
        assertEquals(Size.Unspecified, previewScope.painter.intrinsicSize)
    }

    @Test
    fun coreDefaultConfig_resolvesTokensAndConfigForSubcompositionScope() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val tracker = FakeTracker()
        val loadingPainter = ColorPainter(Color.Gray)
        val errorPainter = ColorPainter(Color.Red)
        val fallbackPainter = ColorPainter(Color.Yellow)
        val failGate = CompletableDeferred<Unit>()
        val defaultConfig =
            RequestConfig.builder()
                .override(DEFAULT_CFG_W, DEFAULT_CFG_H)
                .priority(CorePriority.HIGH)
                .diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                .skipMemoryCache(true)
                .placeholder(loadingPainter)
                .error(errorPainter)
                .fallback(fallbackPainter)
                .build()
        val core = createTestGlideCore(dispatcher, tracker, defaultConfig)
        try {
            val manager = GlideRequestManager(core)
            assertSubcompositionCoreDefaults(
                manager = manager,
                scope = scope,
                tracker = tracker,
                loadingPainter = loadingPainter,
                errorPainter = errorPainter,
                fallbackPainter = fallbackPainter,
                failGate = failGate,
            )
            advanceUntilIdle()
        } finally {
            failGate.complete(Unit)
            scope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Suppress("LongParameterList")
    private fun kotlinx.coroutines.test.TestScope.assertSubcompositionCoreDefaults(
        manager: GlideRequestManager,
        scope: CoroutineScope,
        tracker: FakeTracker,
        loadingPainter: Painter,
        errorPainter: Painter,
        fallbackPainter: Painter,
        failGate: CompletableDeferred<Unit>,
    ) {
        val failBuilder = manager.load(FakeModel("sub-fail", shouldFail = true, gate = failGate))
        val nullBuilder = manager.load(null)
        assertEquals(GlideSize(DEFAULT_CFG_W, DEFAULT_CFG_H), failBuilder.overrideSize())
        assertSame(loadingPainter, resolveEffectiveConfig(failBuilder).placeholderToken)
        assertEquals(
            errorPainter to true,
            resolveBuilderFailurePainter(false, null, failBuilder, loadingPainter),
        )
        assertEquals(
            fallbackPainter to true,
            resolveBuilderFailurePainter(false, null, nullBuilder, loadingPainter),
        )

        val failPainter = createSubcompositionTokenPainter(failBuilder, scope)
        val nullPainter = createSubcompositionTokenPainter(nullBuilder, scope)
        val failScope = GlideSubcompositionScopeImpl(failPainter)
        val nullScope = GlideSubcompositionScopeImpl(nullPainter)

        failPainter.onRemembered()
        nullPainter.onRemembered()
        testScheduler.runCurrent()
        assertSame(loadingPainter, failPainter.activeDelegatePainter)

        failGate.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertIs<RequestState.Failure>(failScope.state)
        assertIs<RequestState.Failure>(nullScope.state)
        assertSame(errorPainter, failPainter.activeDelegatePainter)
        assertSame(fallbackPainter, nullPainter.activeDelegatePainter)

        val okBuilder = manager.load(FakeModel("sub-ok", width = 16, height = 16))
        val okPainter = createSubcompositionTokenPainter(okBuilder, scope)
        okPainter.onRemembered()
        testScheduler.advanceUntilIdle()
        assertIs<RequestState.Success>(okPainter.requestState)
        assertEquals(DEFAULT_CFG_W to DEFAULT_CFG_H, tracker.lastRequestedSize)

        failPainter.onForgotten()
        nullPainter.onForgotten()
        okPainter.onForgotten()
    }

    private fun createSubcompositionTokenPainter(
        builder: GlideRequestBuilder,
        scope: CoroutineScope,
    ): GlidePainter {
        val effectiveConfig = resolveEffectiveConfig(builder)
        val loadingPainter = effectiveConfig.placeholderToken as? Painter
        val (failurePainter, hasExplicitFailure) =
            resolveBuilderFailurePainter(
                explicitFailureProvided = false,
                explicitFailurePainter = null,
                requestBuilder = builder,
                fallbackLoadingPainter = loadingPainter,
            )
        return GlidePainter(
            requestBuilder = builder,
            size = ImmediateGlideSize(checkNotNull(builder.overrideSize())),
            scope = scope,
            lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
            loadingPainter = loadingPainter,
            failurePainter = failurePainter,
            hasExplicitFailurePlaceholder = hasExplicitFailure,
        )
    }

    private companion object {
        const val DEFAULT_CFG_W = 72
        const val DEFAULT_CFG_H = 48
    }

    private data class FakeModel(
        val id: String,
        val width: Int = 16,
        val height: Int = 16,
        val dataSource: CoreDataSource = CoreDataSource.LOCAL,
        val shouldFail: Boolean = false,
        val gate: CompletableDeferred<Unit>? = null,
    )

    private data class FakePlatformImage(
        override val width: Int,
        override val height: Int,
        override val byteSize: Int = width * height * 4,
    ) : PlatformImage

    private class FakeTracker {
        var decodeCount: Int = 0
        var recycledCount: Int = 0
        var lastRequestedSize: Pair<Int, Int>? = null
    }

    private fun createTestGlideCore(
        dispatcher: TestDispatcher,
        tracker: FakeTracker,
        defaultConfig: RequestConfig = RequestConfig.DEFAULT,
    ): GlideCore =
        GlideCore.builder()
            .defaultRequestConfig(defaultConfig)
            .dispatchers(
                GlideDispatchers(
                    diskDispatcher = dispatcher,
                    sourceDispatcher = dispatcher,
                    sourceUnlimitedDispatcher = dispatcher,
                    animationDispatcher = dispatcher,
                )
            )
            .mainFrameScheduler { action -> action() }
            .components {
                (typeHierarchy as? MutableTypeHierarchy)?.registerSubtype(
                    FakePlatformImage::class,
                    PlatformImage::class,
                )
                append(
                    FakeModel::class,
                    FakeModel::class,
                    object : CoreModelLoaderFactory<FakeModel, FakeModel> {
                        override fun build(
                            multiFactory: CoreMultiModelLoaderFactory
                        ): CoreModelLoader<FakeModel, FakeModel> =
                            object : CoreModelLoader<FakeModel, FakeModel> {
                                override fun handles(model: FakeModel): Boolean = true

                                override fun buildLoadData(
                                    model: FakeModel,
                                    width: Int,
                                    height: Int,
                                    options: CoreOptions,
                                ): CoreModelLoader.LoadData<FakeModel> =
                                    CoreModelLoader.LoadData(
                                        sourceKey = CoreObjectKey(model.id),
                                        fetcher =
                                            object : CoreDataFetcher<FakeModel> {
                                                override val dataClass: KClass<FakeModel> =
                                                    FakeModel::class
                                                override val dataSource: CoreDataSource =
                                                    model.dataSource

                                                override fun loadData(
                                                    priority: CorePriority,
                                                    callback:
                                                        CoreDataFetcher.DataCallback<in FakeModel>,
                                                ) {
                                                    if (
                                                        model.gate != null &&
                                                            !model.gate.isCompleted
                                                    ) {
                                                        model.gate.invokeOnCompletion {
                                                            if (model.shouldFail) {
                                                                callback.onLoadFailed(
                                                                    IllegalStateException(
                                                                        "Failed: ${model.id}"
                                                                    )
                                                                )
                                                            } else {
                                                                callback.onDataReady(model)
                                                            }
                                                        }
                                                    } else if (model.shouldFail) {
                                                        callback.onLoadFailed(
                                                            IllegalStateException(
                                                                "Failed: ${model.id}"
                                                            )
                                                        )
                                                    } else {
                                                        callback.onDataReady(model)
                                                    }
                                                }

                                                override fun cleanup() = Unit

                                                override fun cancel() = Unit
                                            },
                                    )
                            }

                        override fun teardown() = Unit
                    },
                )
                append(
                    FakeModel::class,
                    FakePlatformImage::class,
                    object : CoreResourceDecoder<FakeModel, FakePlatformImage> {
                        override fun handles(source: FakeModel, options: CoreOptions): Boolean =
                            true

                        override fun decode(
                            source: FakeModel,
                            width: Int,
                            height: Int,
                            options: CoreOptions,
                        ): CoreResource<FakePlatformImage> {
                            tracker.decodeCount++
                            tracker.lastRequestedSize = width to height
                            val image = FakePlatformImage(source.width, source.height)
                            return object : CoreResource<FakePlatformImage> {
                                override val resourceClass: KClass<FakePlatformImage> =
                                    FakePlatformImage::class
                                override val size: Int = image.byteSize

                                override fun get(): FakePlatformImage = image

                                override fun recycle() {
                                    tracker.recycledCount++
                                }
                            }
                        }
                    },
                )
            }
            .build()
}
