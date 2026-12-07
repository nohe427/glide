package com.bumptech.glide.compose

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
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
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
