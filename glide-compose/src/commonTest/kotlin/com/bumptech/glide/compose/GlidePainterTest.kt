package com.bumptech.glide.compose

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.RememberObserver
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.Vertices
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.registry.MutableTypeHierarchy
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class GlidePainterTest {
    @Test
    fun applyLayoutDirection_forwardsRtlAndLtrToDelegatePainter() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val core = createGatedGlideCore(dispatcher)
        val gate = CompletableDeferred<Unit>()
        try {
            val loadingPainter = RecordingPainter(Size(LOADING_DIM, LOADING_DIM))
            val loadedPainter = RecordingPainter(Size(LOADED_W, LOADED_H))
            val transition =
                object : Transition.Factory {
                    override fun build(): Transition =
                        object : Transition {
                            override fun createPainter(
                                placeholder: Painter?,
                                target: Painter,
                                dataSource: CoreDataSource,
                                scope: CoroutineScope,
                            ): Painter = loadedPainter
                        }
                }
            val painter =
                GlidePainter(
                    requestBuilder =
                        GlideRequestManager(core)
                            .load(GatedModel("rtl", gate))
                            .skipMemoryCache(true),
                    size = ImmediateGlideSize(GlideSize(LOADED_W.toInt(), LOADED_H.toInt())),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                    loadingPainter = loadingPainter,
                    transitionFactory = transition,
                )

            painter.onRemembered()
            testScheduler.runCurrent()

            drawPainter(painter, Size(DRAW_SIZE, DRAW_SIZE), layoutDirection = LayoutDirection.Rtl)
            assertEquals(LayoutDirection.Rtl, painter.activeLayoutDirection)
            assertEquals(LayoutDirection.Rtl, loadingPainter.lastLayoutDirection)
            assertEquals(1, loadingPainter.applyLayoutDirectionCount)

            drawPainter(painter, Size(DRAW_SIZE, DRAW_SIZE), layoutDirection = LayoutDirection.Ltr)
            assertEquals(LayoutDirection.Ltr, painter.activeLayoutDirection)
            assertEquals(LayoutDirection.Ltr, loadingPainter.lastLayoutDirection)

            // Switch back to RTL before completion and verify newly attached loaded delegate
            // inherits RTL cleanly on first draw.
            drawPainter(painter, Size(DRAW_SIZE, DRAW_SIZE), layoutDirection = LayoutDirection.Rtl)
            gate.complete(Unit)
            advanceUntilIdle()

            drawPainter(painter, Size(DRAW_SIZE, DRAW_SIZE), layoutDirection = LayoutDirection.Rtl)
            assertEquals(LayoutDirection.Rtl, loadedPainter.lastLayoutDirection)
            assertEquals(1, loadedPainter.drawCount)

            painter.onForgotten()
            advanceUntilIdle()
        } finally {
            gate.complete(Unit)
            scope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun drawContextMismatch_temporarilyAppliesAndRestoresLayoutDirection() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val core = createGatedGlideCore(dispatcher)
        val gate = CompletableDeferred<Unit>()
        try {
            val loadingPainter = RecordingPainter(Size(LOADING_DIM, LOADING_DIM))
            val painter =
                GlidePainter(
                    requestBuilder = GlideRequestManager(core).load(GatedModel("mismatch", gate)),
                    size = ImmediateGlideSize(GlideSize(INT_SIZE, INT_SIZE)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                    loadingPainter = loadingPainter,
                )

            painter.onRemembered()
            testScheduler.runCurrent()

            // Set GlidePainter layoutDirection to RTL via standard draw path.
            drawPainter(painter, Size(DRAW_SIZE, DRAW_SIZE), layoutDirection = LayoutDirection.Rtl)
            assertEquals(LayoutDirection.Rtl, painter.activeLayoutDirection)

            // Draw via direct DrawScope with Ltr drawContext without going through
            // configureLayoutDirection, verifying DrawContext is temporarily switched to RTL and
            // restored to Ltr afterwards.
            CanvasDrawScope().draw(
                density = Density(1f),
                layoutDirection = LayoutDirection.Ltr,
                canvas = NoOpCanvas,
                size = Size(DRAW_SIZE, DRAW_SIZE),
            ) {
                // Force loadingPainter back to Ltr first to confirm onDraw forwards RTL.
                with(loadingPainter) { draw(size, DefaultAlpha, null) }
                assertEquals(LayoutDirection.Ltr, loadingPainter.lastLayoutDirection)

                painter.drawForTest(this)
                assertEquals(LayoutDirection.Ltr, drawContext.layoutDirection)
            }
            assertEquals(LayoutDirection.Rtl, loadingPainter.lastLayoutDirection)

            painter.onForgotten()
        } finally {
            gate.complete(Unit)
            scope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun alphaColorFilterAndIntrinsicSize_propagateThroughDelegate() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val core = createGatedGlideCore(dispatcher)
        val gate = CompletableDeferred<Unit>()
        try {
            val loadingPainter = RecordingPainter(Size(LOADING_DIM, LOADING_DIM))
            val painter =
                GlidePainter(
                    requestBuilder =
                        GlideRequestManager(core)
                            .load(GatedModel("props", gate, width = 80, height = 40))
                            .skipMemoryCache(true),
                    size = ImmediateGlideSize(GlideSize(80, 40)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                    loadingPainter = loadingPainter,
                )

            assertEquals(Size.Unspecified, painter.intrinsicSize)

            painter.onRemembered()
            testScheduler.runCurrent()
            assertEquals(Size(LOADING_DIM, LOADING_DIM), painter.intrinsicSize)

            val tint = ColorFilter.tint(Color.Magenta)
            drawPainter(painter, Size(DRAW_SIZE, DRAW_SIZE), alpha = HALF_ALPHA, colorFilter = tint)
            assertEquals(HALF_ALPHA, loadingPainter.lastAlpha)
            assertSame(tint, loadingPainter.lastColorFilter)
            assertEquals(1, loadingPainter.drawCount)

            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(Size(LOADED_W, LOADED_H), painter.intrinsicSize)

            painter.onForgotten()
            advanceUntilIdle()
            assertEquals(Size.Unspecified, painter.intrinsicSize)
        } finally {
            gate.complete(Unit)
            scope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun rememberObserverAndStateHolders_forwardCleanlyOnHeadlessDispatcher() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val core = createGatedGlideCore(dispatcher)
        val gate = CompletableDeferred<Unit>()
        try {
            val loadingPainter = RecordingPainter(Size(LOADING_DIM, LOADING_DIM))
            val failurePainter = RecordingPainter(Size(LOADING_DIM, LOADING_DIM))
            val painter =
                GlidePainter(
                    requestBuilder =
                        GlideRequestManager(core)
                            .load(GatedModel("fail-observer", gate, shouldFail = true)),
                    size = ImmediateGlideSize(GlideSize(INT_SIZE, INT_SIZE)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                    loadingPainter = loadingPainter,
                    failurePainter = failurePainter,
                )

            val imageHolder = painter.currentImageHolder
            val stateHolder = painter.requestStateHolder
            assertNull(imageHolder.value)
            assertIs<RequestState.Loading>(stateHolder.value)

            painter.onRemembered()
            testScheduler.runCurrent()
            assertEquals(1, loadingPainter.rememberedCount)
            assertEquals(0, failurePainter.rememberedCount)

            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(1, loadingPainter.forgottenCount)
            assertEquals(1, failurePainter.rememberedCount)
            assertIs<RequestState.Failure>(stateHolder.value)
            assertNull(imageHolder.value)

            painter.onAbandoned()
            assertEquals(1, failurePainter.abandonedCount)
            assertIs<RequestState.Loading>(stateHolder.value)
            assertSame(imageHolder, painter.currentImageHolder)
            assertSame(stateHolder, painter.requestStateHolder)
        } finally {
            gate.complete(Unit)
            scope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun dualLifecycleSignals_clearOnStopUsesClearScopeAndAnimationUsesAnimationStarted() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val core = createGatedGlideCore(dispatcher)
        val gate = CompletableDeferred<Unit>()
        try {
            val animatable = RecordingAnimatablePainter(Size(LOADED_W, LOADED_H))
            val lifecycle =
                GlideLifecycleState(GlideLifecycleStatus.STARTED).apply {
                    setAnimationStatus(GlideLifecycleStatus.STOPPED)
                }
            val painter = createDualSignalPainter(core, gate, scope, lifecycle, animatable)

            painter.onRemembered()
            gate.complete(Unit)
            advanceUntilIdle()

            // clearScope is STARTED while animation is STOPPED: image loads & stays paused.
            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            assertNotNull(painter.currentImage)
            assertIs<RequestState.Success>(painter.requestState)
            assertFalse(animatable.isAnimationRunning)

            // Flipping animation to STARTED starts playback without reloading.
            lifecycle.setAnimationStatus(GlideLifecycleStatus.STARTED)
            advanceUntilIdle()
            assertTrue(animatable.isAnimationRunning)
            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)

            // Flipping animation back to STOPPED pauses playback while retaining the image.
            lifecycle.setAnimationStatus(GlideLifecycleStatus.STOPPED)
            advanceUntilIdle()
            assertFalse(animatable.isAnimationRunning)
            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            assertNotNull(painter.currentImage)

            // Flipping clearScope to STOPPED clears the image & resets state.
            lifecycle.setClearScopeStatus(GlideLifecycleStatus.STOPPED)
            advanceUntilIdle()
            assertEquals(GlidePainterStatus.CLEARED, painter.status)
            assertNull(painter.currentImage)
            assertNull(painter.activeDelegatePainter)
            assertIs<RequestState.Loading>(painter.requestState)
            assertFalse(animatable.isAnimationRunning)

            // Restarting clearScope reloads while keeping animation paused.
            lifecycle.setClearScopeStatus(GlideLifecycleStatus.STARTED)
            advanceUntilIdle()
            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            assertNotNull(painter.currentImage)
            assertFalse(animatable.isAnimationRunning)

            painter.onForgotten()
            advanceUntilIdle()
        } finally {
            gate.complete(Unit)
            scope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    private fun createDualSignalPainter(
        core: GlideCore,
        gate: CompletableDeferred<Unit>,
        scope: CoroutineScope,
        lifecycle: GlideLifecycleState,
        animatable: RecordingAnimatablePainter,
    ): GlidePainter =
        GlidePainter(
            requestBuilder =
                GlideRequestManager(core)
                    .load(GatedModel("dual-lifecycle", gate))
                    .skipMemoryCache(true)
                    .clearOnStop(true),
            size = ImmediateGlideSize(GlideSize(LOADED_W.toInt(), LOADED_H.toInt())),
            scope = scope,
            lifecycleState = lifecycle,
            transitionFactory =
                object : Transition.Factory {
                    override fun build(): Transition =
                        object : Transition {
                            override fun createPainter(
                                placeholder: Painter?,
                                target: Painter,
                                dataSource: CoreDataSource,
                                scope: CoroutineScope,
                            ): Painter = animatable
                        }
                },
        )

    private fun drawPainter(
        painter: Painter,
        size: Size,
        alpha: Float = DefaultAlpha,
        colorFilter: ColorFilter? = null,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    ) {
        CanvasDrawScope().draw(
            density = Density(1f),
            layoutDirection = layoutDirection,
            canvas = NoOpCanvas,
            size = size,
        ) {
            with(painter) { draw(size = size, alpha = alpha, colorFilter = colorFilter) }
        }
    }

    private class RecordingPainter(override val intrinsicSize: Size) : Painter(), RememberObserver {
        var drawCount: Int = 0
        var lastAlpha: Float = DefaultAlpha
        var lastColorFilter: ColorFilter? = null
        var lastLayoutDirection: LayoutDirection = LayoutDirection.Ltr
        var applyLayoutDirectionCount: Int = 0
        var rememberedCount: Int = 0
        var forgottenCount: Int = 0
        var abandonedCount: Int = 0

        private var currentAlpha: Float = DefaultAlpha
        private var currentColorFilter: ColorFilter? = null

        override fun DrawScope.onDraw() {
            drawCount++
            lastAlpha = currentAlpha
            lastColorFilter = currentColorFilter
        }

        override fun applyAlpha(alpha: Float): Boolean {
            currentAlpha = alpha
            return true
        }

        override fun applyColorFilter(colorFilter: ColorFilter?): Boolean {
            currentColorFilter = colorFilter
            return true
        }

        override fun applyLayoutDirection(layoutDirection: LayoutDirection): Boolean {
            lastLayoutDirection = layoutDirection
            applyLayoutDirectionCount++
            return true
        }

        override fun onRemembered() {
            rememberedCount++
        }

        override fun onForgotten() {
            forgottenCount++
        }

        override fun onAbandoned() {
            abandonedCount++
        }
    }

    private class RecordingAnimatablePainter(override val intrinsicSize: Size) :
        Painter(), RememberObserver, GlideAnimatablePainter {
        override var isAnimationRunning: Boolean = false
            private set

        override fun DrawScope.onDraw() = Unit

        override fun onRemembered() {
            // Simulate delegates like AndroidDrawablePainter that start on remember unless paused.
            startAnimation()
        }

        override fun onForgotten() {
            stopAnimation()
        }

        override fun onAbandoned() {
            stopAnimation()
        }

        override fun startAnimation() {
            isAnimationRunning = true
        }

        override fun stopAnimation() {
            isAnimationRunning = false
        }
    }

    private object NoOpCanvas : Canvas {
        override fun save() = Unit

        override fun restore() = Unit

        override fun saveLayer(bounds: Rect, paint: Paint) = Unit

        override fun translate(dx: Float, dy: Float) = Unit

        override fun scale(sx: Float, sy: Float) = Unit

        override fun rotate(degrees: Float) = Unit

        override fun skew(sx: Float, sy: Float) = Unit

        override fun concat(matrix: Matrix) = Unit

        override fun clipRect(
            left: Float,
            top: Float,
            right: Float,
            bottom: Float,
            clipOp: ClipOp,
        ) = Unit

        override fun clipPath(path: Path, clipOp: ClipOp) = Unit

        override fun drawLine(p1: Offset, p2: Offset, paint: Paint) = Unit

        override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) =
            Unit

        override fun drawRoundRect(
            left: Float,
            top: Float,
            right: Float,
            bottom: Float,
            radiusX: Float,
            radiusY: Float,
            paint: Paint,
        ) = Unit

        override fun drawOval(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) =
            Unit

        override fun drawCircle(center: Offset, radius: Float, paint: Paint) = Unit

        override fun drawArc(
            left: Float,
            top: Float,
            right: Float,
            bottom: Float,
            startAngle: Float,
            sweepAngle: Float,
            useCenter: Boolean,
            paint: Paint,
        ) = Unit

        override fun drawPath(path: Path, paint: Paint) = Unit

        override fun drawImage(image: ImageBitmap, topLeftOffset: Offset, paint: Paint) = Unit

        override fun drawImageRect(
            image: ImageBitmap,
            srcOffset: IntOffset,
            srcSize: IntSize,
            dstOffset: IntOffset,
            dstSize: IntSize,
            paint: Paint,
        ) = Unit

        override fun drawPoints(pointMode: PointMode, points: List<Offset>, paint: Paint) = Unit

        override fun drawRawPoints(pointMode: PointMode, points: FloatArray, paint: Paint) = Unit

        override fun drawVertices(vertices: Vertices, blendMode: BlendMode, paint: Paint) = Unit

        override fun enableZ() = Unit

        override fun disableZ() = Unit
    }

    private data class GatedModel(
        val id: String,
        val gate: CompletableDeferred<Unit>,
        val width: Int = 32,
        val height: Int = 32,
        val shouldFail: Boolean = false,
    )

    private data class FakePlatformImage(
        override val width: Int,
        override val height: Int,
        override val byteSize: Int = width * height * 4,
    ) : PlatformImage

    private fun createGatedGlideCore(dispatcher: TestDispatcher): GlideCore =
        GlideCore.builder()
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
                    GatedModel::class,
                    GatedModel::class,
                    object : CoreModelLoaderFactory<GatedModel, GatedModel> {
                        override fun build(
                            multiFactory: CoreMultiModelLoaderFactory
                        ): CoreModelLoader<GatedModel, GatedModel> =
                            object : CoreModelLoader<GatedModel, GatedModel> {
                                override fun handles(model: GatedModel): Boolean = true

                                override fun buildLoadData(
                                    model: GatedModel,
                                    width: Int,
                                    height: Int,
                                    options: CoreOptions,
                                ): CoreModelLoader.LoadData<GatedModel> =
                                    CoreModelLoader.LoadData(
                                        sourceKey = CoreObjectKey(model.id),
                                        fetcher =
                                            object : CoreDataFetcher<GatedModel> {
                                                override val dataClass: KClass<GatedModel> =
                                                    GatedModel::class
                                                override val dataSource: CoreDataSource =
                                                    CoreDataSource.LOCAL

                                                override fun loadData(
                                                    priority: CorePriority,
                                                    callback:
                                                        CoreDataFetcher.DataCallback<in GatedModel>,
                                                ) {
                                                    model.gate.invokeOnCompletion {
                                                        if (model.shouldFail) {
                                                            callback.onLoadFailed(
                                                                IllegalStateException(
                                                                    "Failed ${model.id}"
                                                                )
                                                            )
                                                        } else {
                                                            callback.onDataReady(model)
                                                        }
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
                    GatedModel::class,
                    FakePlatformImage::class,
                    object : CoreResourceDecoder<GatedModel, FakePlatformImage> {
                        override fun handles(source: GatedModel, options: CoreOptions): Boolean =
                            true

                        override fun decode(
                            source: GatedModel,
                            width: Int,
                            height: Int,
                            options: CoreOptions,
                        ): CoreResource<FakePlatformImage> {
                            val image = FakePlatformImage(source.width, source.height)
                            return object : CoreResource<FakePlatformImage> {
                                override val resourceClass: KClass<FakePlatformImage> =
                                    FakePlatformImage::class
                                override val size: Int = image.byteSize

                                override fun get(): FakePlatformImage = image

                                override fun recycle() = Unit
                            }
                        }
                    },
                )
            }
            .build()

    private companion object {
        private const val LOADING_DIM = 18f
        private const val LOADED_W = 80f
        private const val LOADED_H = 40f
        private const val DRAW_SIZE = 64f
        private const val INT_SIZE = 32
        private const val HALF_ALPHA = 0.5f
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class GlidePainterCrossFadeLoadingTest {
    @Test
    fun crossFade_directFromRememberObserverLoadingPainter_retainsUntilFadeCompletes() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob() + CrossFadeLoadingSteppingClock())
        val core = createCrossFadeLoadingCore(dispatcher)
        val gate = CompletableDeferred<Unit>()
        try {
            val loadingPainter =
                CrossFadeDisposableObserverPainter(Size(XFADE_LOADING_DIM, XFADE_LOADING_DIM))
            val loadedPainter =
                CrossFadeDisposableObserverPainter(Size(XFADE_LOADED_W, XFADE_LOADED_H))
            val painter =
                GlidePainter(
                    requestBuilder =
                        GlideRequestManager(core)
                            .load(CrossFadeLoadingGatedModel("xfade-direct-loading", gate))
                            .skipMemoryCache(true),
                    size =
                        ImmediateGlideSize(
                            GlideSize(XFADE_LOADED_W.toInt(), XFADE_LOADED_H.toInt())
                        ),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                    loadingPainter = loadingPainter,
                    transitionFactory = linearCrossFade(),
                    imageToPainter = { loadedPainter },
                )

            painter.onRemembered()
            testScheduler.runCurrent()
            assertEquals(1, loadingPainter.rememberedCount)
            assertFalse(loadingPainter.isDisposed)
            assertTrue(loadingPainter.isAnimationRunning)
            drawCrossFadePainter(painter, Size(XFADE_DRAW_SIZE, XFADE_DRAW_SIZE))
            assertEquals(1, loadingPainter.drawCount)

            gate.complete(Unit)
            testScheduler.runCurrent()
            assertDirectCrossFadeLifecycle(
                painter = painter,
                loadingPainter = loadingPainter,
                loadedPainter = loadedPainter,
                scheduler = testScheduler,
            )
        } finally {
            gate.complete(Unit)
            scope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun crossFade_loadingToFirstThumbnailToPrimary_retainsEachObserverThroughFade() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob() + CrossFadeLoadingSteppingClock())
        val core = createCrossFadeLoadingCore(dispatcher)
        val thumbGate = CompletableDeferred<Unit>()
        val primaryGate = CompletableDeferred<Unit>()
        try {
            val loadingPainter =
                CrossFadeDisposableObserverPainter(Size(XFADE_LOADING_DIM, XFADE_LOADING_DIM))
            val observers = linkedMapOf<Int, CrossFadeDisposableObserverPainter>()
            val painter =
                createThumbAndPrimaryPainter(
                    core = core,
                    scope = scope,
                    thumbGate = thumbGate,
                    primaryGate = primaryGate,
                    loadingPainter = loadingPainter,
                    observers = observers,
                )

            painter.onRemembered()
            testScheduler.runCurrent()
            assertFalse(loadingPainter.isDisposed)

            thumbGate.complete(Unit)
            testScheduler.runCurrent()
            assertThumbFadeLifecycle(
                painter = painter,
                loadingPainter = loadingPainter,
                thumbObserver = assertNotNull(observers[XFADE_THUMB_W]),
                scheduler = testScheduler,
            )

            primaryGate.complete(Unit)
            testScheduler.runCurrent()
            assertPrimaryFadeLifecycle(
                painter = painter,
                thumbObserver = assertNotNull(observers[XFADE_THUMB_W]),
                fullObserver = assertNotNull(observers[XFADE_LOADED_W.toInt()]),
                scheduler = testScheduler,
            )
        } finally {
            thumbGate.complete(Unit)
            primaryGate.complete(Unit)
            scope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun crossFade_loadingObserver_handlesAbandonFailureReuseAndAsyncMemoryCache() = runTest {
        verifyAbandonedMidCrossFadeFromLoading(testScheduler)
        verifyFailureReusesActiveLoadingObserver(testScheduler)
        verifyAsyncMemoryCacheDisposesLoadingObserverImmediately(testScheduler)
    }

    private fun linearCrossFade(): Transition.Factory =
        CrossFade(
            durationMillis = CROSSFADE_DURATION_MS,
            animationSpec = tween(CROSSFADE_DURATION_MS, easing = LinearEasing),
        )

    private fun assertDirectCrossFadeLifecycle(
        painter: GlidePainter,
        loadingPainter: CrossFadeDisposableObserverPainter,
        loadedPainter: CrossFadeDisposableObserverPainter,
        scheduler: TestCoroutineScheduler,
    ) {
        val crossFade = assertIs<CrossFadePainter>(painter.activeDelegatePainter)
        assertEquals(0f, crossFade.progress)
        assertTrue(crossFade.isRunning)
        assertFalse(loadingPainter.isDisposed)
        assertEquals(0, loadingPainter.forgottenCount)
        assertTrue(loadingPainter.isAnimationRunning)
        drawCrossFadePainter(painter, Size(XFADE_DRAW_SIZE, XFADE_DRAW_SIZE))
        assertEquals(2, loadingPainter.drawCount)

        scheduler.advanceTimeBy(CROSSFADE_MID_MS)
        scheduler.runCurrent()
        assertTrue(crossFade.progress in MID_PROGRESS_MIN..MID_PROGRESS_MAX)
        assertFalse(loadingPainter.isDisposed)
        assertEquals(0, loadingPainter.forgottenCount)
        assertTrue(loadingPainter.isAnimationRunning)
        drawCrossFadePainter(painter, Size(XFADE_DRAW_SIZE, XFADE_DRAW_SIZE))
        assertEquals(3, loadingPainter.drawCount)
        assertEquals(1, loadedPainter.drawCount)

        scheduler.advanceTimeBy(CROSSFADE_SETTLE_MS)
        scheduler.advanceUntilIdle()
        assertEquals(1f, crossFade.progress)
        assertFalse(crossFade.isRunning)
        assertTrue(loadingPainter.isDisposed)
        assertEquals(1, loadingPainter.forgottenCount)
        assertFalse(loadingPainter.isAnimationRunning)
        assertFalse(loadedPainter.isDisposed)

        painter.onForgotten()
        scheduler.advanceUntilIdle()
        assertEquals(1, loadingPainter.forgottenCount)
        assertTrue(loadedPainter.isDisposed)
        assertEquals(1, loadedPainter.forgottenCount)
    }

    @Suppress("LongParameterList")
    private fun createThumbAndPrimaryPainter(
        core: GlideCore,
        scope: CoroutineScope,
        thumbGate: CompletableDeferred<Unit>,
        primaryGate: CompletableDeferred<Unit>,
        loadingPainter: CrossFadeDisposableObserverPainter,
        observers: MutableMap<Int, CrossFadeDisposableObserverPainter>,
    ): GlidePainter {
        val manager = GlideRequestManager(core)
        val primaryModel =
            CrossFadeLoadingGatedModel(
                "xfade-thumb-primary",
                primaryGate,
                width = XFADE_LOADED_W.toInt(),
                height = XFADE_LOADED_H.toInt(),
            )
        val thumbModel =
            CrossFadeLoadingGatedModel(
                "xfade-thumb",
                thumbGate,
                width = XFADE_THUMB_W,
                height = XFADE_THUMB_H,
            )
        return GlidePainter(
            requestBuilder =
                manager
                    .load(primaryModel)
                    .skipMemoryCache(true)
                    .thumbnail(manager.load(thumbModel).skipMemoryCache(true)),
            size = ImmediateGlideSize(GlideSize(XFADE_LOADED_W.toInt(), XFADE_LOADED_H.toInt())),
            scope = scope,
            lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
            loadingPainter = loadingPainter,
            transitionFactory = linearCrossFade(),
            imageToPainter = { img ->
                CrossFadeDisposableObserverPainter(Size(img.width.toFloat(), img.height.toFloat()))
                    .also { observers[img.width] = it }
            },
        )
    }

    private fun assertThumbFadeLifecycle(
        painter: GlidePainter,
        loadingPainter: CrossFadeDisposableObserverPainter,
        thumbObserver: CrossFadeDisposableObserverPainter,
        scheduler: TestCoroutineScheduler,
    ) {
        val thumbFade = assertIs<CrossFadePainter>(painter.activeDelegatePainter)
        assertFalse(loadingPainter.isDisposed)
        assertFalse(thumbObserver.isDisposed)
        drawCrossFadePainter(painter, Size(XFADE_DRAW_SIZE, XFADE_DRAW_SIZE))
        assertEquals(1, loadingPainter.drawCount)

        scheduler.advanceTimeBy(CROSSFADE_MID_MS)
        scheduler.runCurrent()
        assertTrue(thumbFade.progress in MID_PROGRESS_MIN..MID_PROGRESS_MAX)
        assertFalse(loadingPainter.isDisposed)
        drawCrossFadePainter(painter, Size(XFADE_DRAW_SIZE, XFADE_DRAW_SIZE))
        assertEquals(2, loadingPainter.drawCount)

        scheduler.advanceTimeBy(CROSSFADE_SETTLE_MS)
        scheduler.runCurrent()
        assertTrue(loadingPainter.isDisposed)
        assertEquals(1, loadingPainter.forgottenCount)
        assertFalse(thumbObserver.isDisposed)
    }

    private fun assertPrimaryFadeLifecycle(
        painter: GlidePainter,
        thumbObserver: CrossFadeDisposableObserverPainter,
        fullObserver: CrossFadeDisposableObserverPainter,
        scheduler: TestCoroutineScheduler,
    ) {
        val primaryFade = assertIs<CrossFadePainter>(painter.activeDelegatePainter)
        assertFalse(thumbObserver.isDisposed)
        assertFalse(fullObserver.isDisposed)
        assertTrue(primaryFade.isRunning)

        scheduler.advanceTimeBy(CROSSFADE_SETTLE_MS)
        scheduler.advanceUntilIdle()
        assertTrue(thumbObserver.isDisposed)
        assertEquals(1, thumbObserver.forgottenCount)
        assertFalse(fullObserver.isDisposed)

        painter.onForgotten()
        scheduler.advanceUntilIdle()
        assertTrue(fullObserver.isDisposed)
        assertEquals(1, fullObserver.forgottenCount)
    }

    private fun verifyAbandonedMidCrossFadeFromLoading(scheduler: TestCoroutineScheduler) {
        val dispatcher = StandardTestDispatcher(scheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob() + CrossFadeLoadingSteppingClock())
        val core = createCrossFadeLoadingCore(dispatcher)
        val gate = CompletableDeferred<Unit>()
        try {
            val loadingPainter =
                CrossFadeDisposableObserverPainter(Size(XFADE_LOADING_DIM, XFADE_LOADING_DIM))
            val loadedPainter =
                CrossFadeDisposableObserverPainter(Size(XFADE_LOADED_W, XFADE_LOADED_H))
            val painter =
                GlidePainter(
                    requestBuilder =
                        GlideRequestManager(core)
                            .load(CrossFadeLoadingGatedModel("xfade-abandon", gate))
                            .skipMemoryCache(true),
                    size =
                        ImmediateGlideSize(
                            GlideSize(XFADE_LOADED_W.toInt(), XFADE_LOADED_H.toInt())
                        ),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                    loadingPainter = loadingPainter,
                    transitionFactory = CrossFade(durationMillis = CROSSFADE_DURATION_MS),
                    imageToPainter = { loadedPainter },
                )

            painter.onRemembered()
            scheduler.runCurrent()
            gate.complete(Unit)
            scheduler.runCurrent()
            assertFalse(loadingPainter.isDisposed)

            painter.onAbandoned()
            scheduler.advanceUntilIdle()
            assertTrue(loadingPainter.isDisposed)
            assertEquals(1, loadingPainter.abandonedCount)
            assertEquals(0, loadingPainter.forgottenCount)
            assertTrue(loadedPainter.isDisposed)
            assertEquals(1, loadedPainter.abandonedCount)
        } finally {
            gate.complete(Unit)
            scope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    private fun verifyFailureReusesActiveLoadingObserver(scheduler: TestCoroutineScheduler) {
        val dispatcher = StandardTestDispatcher(scheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val core = createCrossFadeLoadingCore(dispatcher)
        val gate = CompletableDeferred<Unit>()
        try {
            val loadingPainter =
                CrossFadeDisposableObserverPainter(Size(XFADE_LOADING_DIM, XFADE_LOADING_DIM))
            val painter =
                GlidePainter(
                    requestBuilder =
                        GlideRequestManager(core)
                            .load(
                                CrossFadeLoadingGatedModel(
                                    "xfade-fail-reuse",
                                    gate,
                                    shouldFail = true,
                                )
                            )
                            .skipMemoryCache(true),
                    size = ImmediateGlideSize(GlideSize(XFADE_INT_SIZE, XFADE_INT_SIZE)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                    loadingPainter = loadingPainter,
                    failurePainter = loadingPainter,
                    transitionFactory = CrossFade(durationMillis = CROSSFADE_DURATION_MS),
                    hasExplicitFailurePlaceholder = false,
                )

            painter.onRemembered()
            scheduler.runCurrent()
            assertEquals(1, loadingPainter.rememberedCount)
            assertFalse(loadingPainter.isDisposed)

            gate.complete(Unit)
            scheduler.advanceUntilIdle()
            assertEquals(GlidePainterStatus.FAILED, painter.status)
            assertFalse(loadingPainter.isDisposed)
            assertEquals(0, loadingPainter.forgottenCount)
            assertEquals(1, loadingPainter.rememberedCount)
            drawCrossFadePainter(painter, Size(XFADE_DRAW_SIZE, XFADE_DRAW_SIZE))
            assertEquals(1, loadingPainter.drawCount)

            painter.onForgotten()
            scheduler.advanceUntilIdle()
            assertTrue(loadingPainter.isDisposed)
            assertEquals(1, loadingPainter.forgottenCount)
        } finally {
            gate.complete(Unit)
            scope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    private fun verifyAsyncMemoryCacheDisposesLoadingObserverImmediately(
        scheduler: TestCoroutineScheduler
    ) {
        val dispatcher = StandardTestDispatcher(scheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob() + CrossFadeLoadingSteppingClock())
        val core = createCrossFadeLoadingCore(dispatcher)
        val seedGate = CompletableDeferred<Unit>()
        val sizeDeferred = CompletableDeferred<GlideSize>()
        try {
            val manager = GlideRequestManager(core)
            val model =
                CrossFadeLoadingGatedModel(
                    "xfade-async-mem",
                    seedGate,
                    width = XFADE_INT_SIZE,
                    height = XFADE_INT_SIZE,
                )
            seedMemoryCacheForModel(manager, model, seedGate, scope, scheduler)

            val loadingPainter =
                CrossFadeDisposableObserverPainter(Size(XFADE_LOADING_DIM, XFADE_LOADING_DIM))
            val loadedPainter =
                CrossFadeDisposableObserverPainter(Size(XFADE_LOADED_W, XFADE_LOADED_H))
            val painter =
                GlidePainter(
                    requestBuilder = manager.load(model),
                    size = AsyncGlideSize { sizeDeferred.await() },
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                    loadingPainter = loadingPainter,
                    transitionFactory = CrossFade(durationMillis = CROSSFADE_DURATION_MS),
                    imageToPainter = { loadedPainter },
                )

            painter.onRemembered()
            scheduler.runCurrent()
            assertEquals(1, loadingPainter.rememberedCount)
            assertFalse(loadingPainter.isDisposed)

            sizeDeferred.complete(GlideSize(XFADE_INT_SIZE, XFADE_INT_SIZE))
            scheduler.advanceUntilIdle()

            val delegate = assertIs<CrossFadePainter>(painter.activeDelegatePainter)
            assertEquals(CoreDataSource.MEMORY_CACHE, delegate.dataSource)
            assertEquals(1f, delegate.progress)
            assertTrue(loadingPainter.isDisposed)
            assertEquals(1, loadingPainter.forgottenCount)
            assertFalse(loadedPainter.isDisposed)

            painter.onForgotten()
            scheduler.advanceUntilIdle()
            assertTrue(loadedPainter.isDisposed)
        } finally {
            seedGate.complete(Unit)
            scope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    private fun seedMemoryCacheForModel(
        manager: GlideRequestManager,
        model: CrossFadeLoadingGatedModel,
        seedGate: CompletableDeferred<Unit>,
        scope: CoroutineScope,
        scheduler: TestCoroutineScheduler,
    ) {
        val seedPainter =
            GlidePainter(
                requestBuilder = manager.load(model),
                size = ImmediateGlideSize(GlideSize(XFADE_INT_SIZE, XFADE_INT_SIZE)),
                scope = scope,
                lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
            )
        seedPainter.onRemembered()
        seedGate.complete(Unit)
        scheduler.advanceUntilIdle()
        seedPainter.onForgotten()
        scheduler.advanceUntilIdle()
    }
}

private fun drawCrossFadePainter(
    painter: Painter,
    size: Size,
    alpha: Float = DefaultAlpha,
    colorFilter: ColorFilter? = null,
    layoutDirection: LayoutDirection = LayoutDirection.Ltr,
) {
    CanvasDrawScope().draw(
        density = Density(1f),
        layoutDirection = layoutDirection,
        canvas = CrossFadeLoadingNoOpCanvas,
        size = size,
    ) {
        with(painter) { draw(size = size, alpha = alpha, colorFilter = colorFilter) }
    }
}

private class CrossFadeDisposableObserverPainter(override val intrinsicSize: Size) :
    Painter(), RememberObserver, GlideAnimatablePainter {
    var rememberedCount: Int = 0
    var forgottenCount: Int = 0
    var abandonedCount: Int = 0
    var drawCount: Int = 0
    var isDisposed: Boolean = false
    override var isAnimationRunning: Boolean = false
        private set

    override fun DrawScope.onDraw() {
        assertFalse(isDisposed, "Disposed loading painter must not be drawn")
        drawCount++
    }

    override fun applyAlpha(alpha: Float): Boolean = true

    override fun applyColorFilter(colorFilter: ColorFilter?): Boolean = true

    override fun applyLayoutDirection(layoutDirection: LayoutDirection): Boolean = true

    override fun onRemembered() {
        assertFalse(isDisposed, "Disposed painter must not be re-remembered")
        rememberedCount++
        startAnimation()
    }

    override fun onForgotten() {
        isDisposed = true
        forgottenCount++
        stopAnimation()
    }

    override fun onAbandoned() {
        isDisposed = true
        abandonedCount++
        stopAnimation()
    }

    override fun startAnimation() {
        assertFalse(isDisposed, "Disposed painter must not startAnimation()")
        isAnimationRunning = true
    }

    override fun stopAnimation() {
        isAnimationRunning = false
    }
}

private class CrossFadeLoadingSteppingClock : MonotonicFrameClock {
    private var nowNanos: Long = 0L

    override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
        delay(FRAME_STEP_MS)
        nowNanos += FRAME_STEP_MS * NANOS_PER_MILLI
        return onFrame(nowNanos)
    }
}

private object CrossFadeLoadingNoOpCanvas : Canvas {
    override fun save() = Unit

    override fun restore() = Unit

    override fun saveLayer(bounds: Rect, paint: Paint) = Unit

    override fun translate(dx: Float, dy: Float) = Unit

    override fun scale(sx: Float, sy: Float) = Unit

    override fun rotate(degrees: Float) = Unit

    override fun skew(sx: Float, sy: Float) = Unit

    override fun concat(matrix: Matrix) = Unit

    override fun clipRect(left: Float, top: Float, right: Float, bottom: Float, clipOp: ClipOp) =
        Unit

    override fun clipPath(path: Path, clipOp: ClipOp) = Unit

    override fun drawLine(p1: Offset, p2: Offset, paint: Paint) = Unit

    override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) = Unit

    override fun drawRoundRect(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radiusX: Float,
        radiusY: Float,
        paint: Paint,
    ) = Unit

    override fun drawOval(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) = Unit

    override fun drawCircle(center: Offset, radius: Float, paint: Paint) = Unit

    override fun drawArc(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        startAngle: Float,
        sweepAngle: Float,
        useCenter: Boolean,
        paint: Paint,
    ) = Unit

    override fun drawPath(path: Path, paint: Paint) = Unit

    override fun drawImage(image: ImageBitmap, topLeftOffset: Offset, paint: Paint) = Unit

    override fun drawImageRect(
        image: ImageBitmap,
        srcOffset: IntOffset,
        srcSize: IntSize,
        dstOffset: IntOffset,
        dstSize: IntSize,
        paint: Paint,
    ) = Unit

    override fun drawPoints(pointMode: PointMode, points: List<Offset>, paint: Paint) = Unit

    override fun drawRawPoints(pointMode: PointMode, points: FloatArray, paint: Paint) = Unit

    override fun drawVertices(vertices: Vertices, blendMode: BlendMode, paint: Paint) = Unit

    override fun enableZ() = Unit

    override fun disableZ() = Unit
}

private data class CrossFadeLoadingGatedModel(
    val id: String,
    val gate: CompletableDeferred<Unit>,
    val width: Int = 32,
    val height: Int = 32,
    val shouldFail: Boolean = false,
)

private data class CrossFadeLoadingPlatformImage(
    override val width: Int,
    override val height: Int,
    override val byteSize: Int = width * height * 4,
) : PlatformImage

@OptIn(ExperimentalCoroutinesApi::class)
private fun createCrossFadeLoadingCore(dispatcher: TestDispatcher): GlideCore =
    GlideCore.builder()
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
                CrossFadeLoadingPlatformImage::class,
                PlatformImage::class,
            )
            append(
                CrossFadeLoadingGatedModel::class,
                CrossFadeLoadingGatedModel::class,
                object :
                    CoreModelLoaderFactory<CrossFadeLoadingGatedModel, CrossFadeLoadingGatedModel> {
                    override fun build(
                        multiFactory: CoreMultiModelLoaderFactory
                    ): CoreModelLoader<CrossFadeLoadingGatedModel, CrossFadeLoadingGatedModel> =
                        object :
                            CoreModelLoader<
                                CrossFadeLoadingGatedModel,
                                CrossFadeLoadingGatedModel,
                            > {
                            override fun handles(model: CrossFadeLoadingGatedModel): Boolean = true

                            override fun buildLoadData(
                                model: CrossFadeLoadingGatedModel,
                                width: Int,
                                height: Int,
                                options: CoreOptions,
                            ): CoreModelLoader.LoadData<CrossFadeLoadingGatedModel> =
                                CoreModelLoader.LoadData(
                                    sourceKey = CoreObjectKey(model.id),
                                    fetcher =
                                        object : CoreDataFetcher<CrossFadeLoadingGatedModel> {
                                            override val dataClass:
                                                KClass<CrossFadeLoadingGatedModel> =
                                                CrossFadeLoadingGatedModel::class
                                            override val dataSource: CoreDataSource =
                                                CoreDataSource.LOCAL

                                            override fun loadData(
                                                priority: CorePriority,
                                                callback:
                                                    CoreDataFetcher.DataCallback<
                                                        in CrossFadeLoadingGatedModel
                                                    >,
                                            ) {
                                                model.gate.invokeOnCompletion {
                                                    if (model.shouldFail) {
                                                        callback.onLoadFailed(
                                                            IllegalStateException(
                                                                "Failed ${model.id}"
                                                            )
                                                        )
                                                    } else {
                                                        callback.onDataReady(model)
                                                    }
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
                CrossFadeLoadingGatedModel::class,
                CrossFadeLoadingPlatformImage::class,
                object :
                    CoreResourceDecoder<CrossFadeLoadingGatedModel, CrossFadeLoadingPlatformImage> {
                    override fun handles(
                        source: CrossFadeLoadingGatedModel,
                        options: CoreOptions,
                    ): Boolean = true

                    override fun decode(
                        source: CrossFadeLoadingGatedModel,
                        width: Int,
                        height: Int,
                        options: CoreOptions,
                    ): CoreResource<CrossFadeLoadingPlatformImage> {
                        val image = CrossFadeLoadingPlatformImage(source.width, source.height)
                        return object : CoreResource<CrossFadeLoadingPlatformImage> {
                            override val resourceClass: KClass<CrossFadeLoadingPlatformImage> =
                                CrossFadeLoadingPlatformImage::class
                            override val size: Int = image.byteSize

                            override fun get(): CrossFadeLoadingPlatformImage = image

                            override fun recycle() = Unit
                        }
                    }
                },
            )
        }
        .build()

private const val XFADE_LOADING_DIM = 18f
private const val XFADE_LOADED_W = 80f
private const val XFADE_LOADED_H = 40f
private const val XFADE_THUMB_W = 24
private const val XFADE_THUMB_H = 16
private const val XFADE_DRAW_SIZE = 64f
private const val XFADE_INT_SIZE = 32
private const val CROSSFADE_DURATION_MS = 200
private const val CROSSFADE_MID_MS = 120L
private const val CROSSFADE_SETTLE_MS = 350L
private const val FRAME_STEP_MS = 16L
private const val NANOS_PER_MILLI = 1_000_000L
private const val MID_PROGRESS_MIN = 0.1f
private const val MID_PROGRESS_MAX = 0.9f
