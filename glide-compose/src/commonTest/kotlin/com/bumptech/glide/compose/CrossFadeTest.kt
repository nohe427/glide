package com.bumptech.glide.compose

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.RememberObserver
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.ImageBitmap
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
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.registry.MutableTypeHierarchy
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.math.abs
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class CrossFadeTest {
    @Test
    fun crossFade_memoryCacheSnapsImmediatelyWithZeroFlickerAndNoCoroutine() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameClock = TestMonotonicFrameClock(testScheduler::currentTime)
        val scope = CoroutineScope(dispatcher + SupervisorJob() + frameClock)
        try {
            val placeholder = RecordingPainter(Size(32f, 32f))
            val target = RecordingPainter(Size(64f, 48f))
            val painter =
                assertIs<CrossFadePainter>(
                    CrossFade(durationMillis = 300)
                        .build()
                        .createPainter(
                            placeholder = placeholder,
                            target = target,
                            dataSource = CoreDataSource.MEMORY_CACHE,
                            scope = scope,
                        )
                )

            assertEquals(1f, painter.progress)
            assertFalse(painter.isRunning)

            painter.onRemembered()

            // Zero animation coroutine spawned, zero flicker, placeholder never remembered or
            // drawn.
            assertEquals(1f, painter.progress)
            assertFalse(painter.isRunning)
            assertTrue(scope.coroutineContext.job.children.toList().isEmpty())
            assertEquals(0, placeholder.rememberedCount)
            assertEquals(1, target.rememberedCount)

            val tint = ColorFilter.tint(Color.Blue)
            drawPainter(painter, Size(64f, 48f), alpha = 0.75f, colorFilter = tint)

            assertEquals(0, placeholder.drawCount)
            assertEquals(1, target.drawCount)
            assertEquals(0.75f, target.lastAlpha)
            assertSame(tint, target.lastColorFilter)

            painter.onForgotten()
            assertEquals(0, placeholder.forgottenCount)
            assertEquals(1, target.forgottenCount)
        } finally {
            scope.coroutineContext[Job]?.cancel()
        }
    }

    @Test
    fun crossFade_animatesSmoothlyForAllNonMemoryCacheDataSources() = runTest {
        val nonMemorySources =
            listOf(
                CoreDataSource.REMOTE,
                CoreDataSource.LOCAL,
                CoreDataSource.DATA_DISK_CACHE,
                CoreDataSource.RESOURCE_DISK_CACHE,
            )
        for (source in nonMemorySources) {
            verifySmoothAnimationForDataSource(source)
        }
    }

    private fun kotlinx.coroutines.test.TestScope.verifySmoothAnimationForDataSource(
        source: CoreDataSource
    ) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope =
            CoroutineScope(
                dispatcher + SupervisorJob() + TestMonotonicFrameClock(testScheduler::currentTime)
            )
        try {
            val placeholder = RecordingPainter(Size(16f, 16f))
            val target = RecordingPainter(Size(80f, 60f))
            val spec = tween<Float>(durationMillis = 200, easing = LinearEasing)
            val painter =
                assertIs<CrossFadePainter>(
                    CrossFade(durationMillis = 200, animationSpec = spec)
                        .build()
                        .createPainter(placeholder, target, source, scope)
                )

            assertEquals(0f, painter.progress, "Expected initial progress 0f for $source")
            assertFalse(painter.isRunning)

            painter.onRemembered()
            assertTrue(painter.isRunning, "Expected running animation for $source")
            assertEquals(1, placeholder.rememberedCount)
            assertEquals(1, target.rememberedCount)

            drawPainter(painter, Size(80f, 60f), alpha = 1f)
            assertEquals(1, placeholder.drawCount)
            assertEquals(1f, placeholder.lastAlpha)
            assertEquals(0, target.drawCount)

            advanceTimeBy(116L)
            testScheduler.runCurrent()
            assertMidFadeDraw(painter, placeholder, target, source)

            advanceTimeBy(300L)
            testScheduler.runCurrent()
            assertEquals(1f, painter.progress, "Expected completed progress 1f for $source")
            assertFalse(painter.isRunning, "Expected completed animation for $source")
            assertEquals(1, placeholder.forgottenCount)

            val placeholderDrawsBefore = placeholder.drawCount
            drawPainter(painter, Size(80f, 60f), alpha = 0.8f)
            assertEquals(placeholderDrawsBefore, placeholder.drawCount)
            assertEquals(2, target.drawCount)
            assertEquals(0.8f, target.lastAlpha)

            painter.onForgotten()
            assertEquals(1, target.forgottenCount)
        } finally {
            scope.coroutineContext[Job]?.cancel()
        }
    }

    private fun assertMidFadeDraw(
        painter: CrossFadePainter,
        placeholder: RecordingPainter,
        target: RecordingPainter,
        source: CoreDataSource,
    ) {
        assertTrue(painter.isRunning, "Expected animation still running midway for $source")
        val midProgress = painter.progress
        assertTrue(
            midProgress > 0.1f && midProgress < 0.9f,
            "Expected intermediate progress in (0.1, 0.9) for $source, got $midProgress",
        )
        val tint = ColorFilter.tint(Color.Green)
        drawPainter(painter, Size(80f, 60f), alpha = 0.8f, colorFilter = tint)
        assertEquals(2, placeholder.drawCount)
        assertEquals(1, target.drawCount)
        assertTrue(abs(placeholder.lastAlpha - (1f - midProgress) * 0.8f) < 1e-4f)
        assertTrue(abs(target.lastAlpha - midProgress * 0.8f) < 1e-4f)
        assertSame(tint, placeholder.lastColorFilter)
        assertSame(tint, target.lastColorFilter)
    }

    @Test
    fun crossFade_preservesIntrinsicSizeAndDelegatesAnimatableControl() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        try {
            val targetWithSize = RecordingPainter(Size(100f, 50f))
            val placeholderUnspecified = RecordingPainter(Size.Unspecified)
            val painterA =
                CrossFadePainter(
                    placeholder = placeholderUnspecified,
                    target = targetWithSize,
                    dataSource = CoreDataSource.MEMORY_CACHE,
                    scope = scope,
                )
            assertEquals(Size(100f, 50f), painterA.intrinsicSize)

            val targetUnspecified = RecordingPainter(Size.Unspecified)
            val placeholderWithSize = RecordingPainter(Size(24f, 24f))
            val painterB =
                CrossFadePainter(
                    placeholder = placeholderWithSize,
                    target = targetUnspecified,
                    dataSource = CoreDataSource.MEMORY_CACHE,
                    scope = scope,
                )
            assertEquals(Size(24f, 24f), painterB.intrinsicSize)

            assertFalse(painterA.isAnimationRunning)
            painterA.startAnimation()
            assertTrue(painterA.isAnimationRunning)
            assertTrue(targetWithSize.isAnimationRunning)
            painterA.stopAnimation()
            assertFalse(painterA.isAnimationRunning)
            assertFalse(targetWithSize.isAnimationRunning)
        } finally {
            scope.coroutineContext[Job]?.cancel()
        }
    }

    @Test
    fun crossFade_cancelsAnimationCleanlyOnForgottenAndAbandoned() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameClock = TestMonotonicFrameClock(testScheduler::currentTime)
        val scope = CoroutineScope(dispatcher + SupervisorJob() + frameClock)
        try {
            val placeholder = RecordingPainter(Size(20f, 20f))
            val target = RecordingPainter(Size(20f, 20f))
            val painter =
                CrossFadePainter(
                    placeholder = placeholder,
                    target = target,
                    dataSource = CoreDataSource.REMOTE,
                    scope = scope,
                    animationSpec = tween(durationMillis = 400, easing = LinearEasing),
                )

            painter.onRemembered()
            advanceTimeBy(100L)
            testScheduler.runCurrent()
            assertTrue(painter.isRunning)
            val progressAtCancel = painter.progress

            painter.onForgotten()
            advanceTimeBy(500L)
            testScheduler.runCurrent()

            assertFalse(painter.isRunning)
            assertEquals(progressAtCancel, painter.progress)
            assertEquals(1, placeholder.forgottenCount)
            assertEquals(1, target.forgottenCount)
            assertTrue(scope.coroutineContext.job.children.toList().isEmpty())

            // Verify onAbandoned also notifies observers cleanly.
            val placeholder2 = RecordingPainter(Size(10f, 10f))
            val target2 = RecordingPainter(Size(10f, 10f))
            val painter2 =
                CrossFadePainter(
                    placeholder = placeholder2,
                    target = target2,
                    dataSource = CoreDataSource.REMOTE,
                    scope = scope,
                    animationSpec = tween(durationMillis = 400, easing = LinearEasing),
                )
            painter2.onRemembered()
            assertTrue(painter2.isRunning)
            painter2.onAbandoned()
            assertFalse(painter2.isRunning)
            assertEquals(1, placeholder2.abandonedCount)
            assertEquals(1, target2.abandonedCount)
        } finally {
            scope.coroutineContext[Job]?.cancel()
        }
    }

    @Test
    fun crossFade_validationEqualityAndDoNotTransition() = runTest {
        assertFailsWith<IllegalArgumentException> { CrossFade(durationMillis = -1) }
        assertEquals(CrossFade(250), CrossFade())
        assertEquals(CrossFade(250).hashCode(), CrossFade().hashCode())
        assertNotEquals(CrossFade(250), CrossFade(400))

        val target = RecordingPainter(Size(12f, 12f))
        val placeholder = RecordingPainter(Size(12f, 12f))
        for (source in CoreDataSource.entries) {
            val result =
                DoNotTransition.build()
                    .createPainter(
                        placeholder = placeholder,
                        target = target,
                        dataSource = source,
                        scope = backgroundScope,
                    )
            assertSame(target, result)
        }
    }

    @Test
    fun glidePainter_integratesCrossFade_animatesOnRemoteAndSnapsOnMemoryCache() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameClock = TestMonotonicFrameClock(testScheduler::currentTime)
        val scope = CoroutineScope(dispatcher + SupervisorJob() + frameClock)
        val core = createRemoteTestGlideCore(dispatcher)
        try {
            val manager = GlideRequestManager(core)
            val transition =
                CrossFade(
                    durationMillis = 200,
                    animationSpec = tween(durationMillis = 200, easing = LinearEasing),
                )
            val model = FakeRemoteModel("photo-1", 40, 40)

            val firstPainter =
                GlidePainter(
                    requestBuilder =
                        manager.load(model).diskCacheStrategy(CoreDiskCacheStrategy.NONE),
                    size = ImmediateGlideSize(GlideSize(40, 40)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                    loadingPainter = RecordingPainter(Size(40f, 40f)),
                    transitionFactory = transition,
                )

            firstPainter.onRemembered()
            // Advance just enough for load to complete (frame clock advances on 16ms delays).
            advanceTimeBy(80L)
            testScheduler.runCurrent()

            val firstDelegate = assertIs<CrossFadePainter>(firstPainter.activeDelegatePainter)
            assertEquals(CoreDataSource.REMOTE, firstDelegate.dataSource)
            assertTrue(firstDelegate.isRunning)
            assertTrue(firstDelegate.progress in 0.05f..0.95f)

            advanceUntilIdle()
            assertEquals(1f, firstDelegate.progress)
            assertFalse(firstDelegate.isRunning)

            // Release so resource returns to memoryCache.
            firstPainter.onForgotten()
            advanceUntilIdle()

            // Second load for same model & size must hit MEMORY_CACHE and snap to 1f immediately.
            val secondPainter =
                GlidePainter(
                    requestBuilder =
                        manager.load(model).diskCacheStrategy(CoreDiskCacheStrategy.NONE),
                    size = ImmediateGlideSize(GlideSize(40, 40)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                    loadingPainter = RecordingPainter(Size(40f, 40f)),
                    transitionFactory = transition,
                )

            secondPainter.onRemembered()
            testScheduler.runCurrent()

            val secondDelegate = assertIs<CrossFadePainter>(secondPainter.activeDelegatePainter)
            assertEquals(CoreDataSource.MEMORY_CACHE, secondDelegate.dataSource)
            assertEquals(1f, secondDelegate.progress)
            assertFalse(secondDelegate.isRunning)

            secondPainter.onForgotten()
            advanceUntilIdle()
        } finally {
            scope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun glidePainter_crossFadeFromDisposableLoadingObserver_drawsFrameZeroBeforeDisposing() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val frameClock = TestMonotonicFrameClock(testScheduler::currentTime)
            val scope = CoroutineScope(dispatcher + SupervisorJob() + frameClock)
            val core = createRemoteTestGlideCore(dispatcher)
            try {
                val manager = GlideRequestManager(core)
                val loadingObserver = DisposableLoadingObserverPainter(Size(40f, 40f))
                val transition =
                    CrossFade(
                        durationMillis = 200,
                        animationSpec = tween(durationMillis = 200, easing = LinearEasing),
                    )
                val painter =
                    GlidePainter(
                        requestBuilder =
                            manager
                                .load(FakeRemoteModel("disposable-loading", 40, 40))
                                .diskCacheStrategy(CoreDiskCacheStrategy.NONE),
                        size = ImmediateGlideSize(GlideSize(40, 40)),
                        scope = scope,
                        lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                        loadingPainter = loadingObserver,
                        transitionFactory = transition,
                        imageToPainter = { DisposableLoadingObserverPainter(Size(40f, 40f)) },
                    )

                painter.onRemembered()
                testScheduler.runCurrent()
                assertEquals(1, loadingObserver.rememberedCount)
                assertFalse(loadingObserver.isDisposed)

                drawPainter(painter, Size(40f, 40f), alpha = 1f)
                assertEquals(1, loadingObserver.drawCount)
                assertEquals(1f, loadingObserver.lastAlpha)

                // Run the remote load without advancing the frame clock past fade duration so
                // frame 0 of the cross-fade draws with progress == 0f.
                testScheduler.runCurrent()
                assertDisposableLoadingCrossFade(painter, loadingObserver, testScheduler)
            } finally {
                scope.coroutineContext[Job]?.cancel()
                core.shutdown()
            }
        }

    private fun assertDisposableLoadingCrossFade(
        painter: GlidePainter,
        loadingObserver: DisposableLoadingObserverPainter,
        scheduler: kotlinx.coroutines.test.TestCoroutineScheduler,
    ) {
        val crossFade = assertIs<CrossFadePainter>(painter.activeDelegatePainter)
        assertEquals(0f, crossFade.progress)
        assertTrue(crossFade.isRunning)
        assertFalse(loadingObserver.isDisposed)
        assertEquals(0, loadingObserver.forgottenCount)

        drawPainter(painter, Size(40f, 40f), alpha = 1f)
        assertEquals(2, loadingObserver.drawCount)
        assertEquals(1f, loadingObserver.lastAlpha)

        scheduler.advanceTimeBy(116L)
        scheduler.runCurrent()
        assertTrue(crossFade.progress > 0.1f && crossFade.progress < 0.9f)
        assertFalse(loadingObserver.isDisposed)
        drawPainter(painter, Size(40f, 40f), alpha = 1f)
        assertEquals(3, loadingObserver.drawCount)
        assertTrue(abs(loadingObserver.lastAlpha - (1f - crossFade.progress)) < 1e-4f)

        scheduler.advanceTimeBy(300L)
        scheduler.advanceUntilIdle()
        assertEquals(1f, crossFade.progress)
        assertFalse(crossFade.isRunning)
        assertTrue(loadingObserver.isDisposed)
        assertEquals(1, loadingObserver.forgottenCount)

        val drawsAtEnd = loadingObserver.drawCount
        drawPainter(painter, Size(40f, 40f), alpha = 1f)
        assertEquals(drawsAtEnd, loadingObserver.drawCount)

        painter.onForgotten()
        scheduler.advanceUntilIdle()
        assertEquals(1, loadingObserver.forgottenCount)
    }

    private fun drawPainter(
        painter: Painter,
        size: Size,
        alpha: Float = DefaultAlpha,
        colorFilter: ColorFilter? = null,
    ) {
        CanvasDrawScope().draw(
            density = Density(1f),
            layoutDirection = LayoutDirection.Ltr,
            canvas = NoOpCanvas,
            size = size,
        ) {
            with(painter) { draw(size = size, alpha = alpha, colorFilter = colorFilter) }
        }
    }

    private class TestMonotonicFrameClock(
        private val currentTimeMillis: () -> Long,
        private val frameDelayMillis: Long = 16L,
    ) : MonotonicFrameClock {
        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
            delay(frameDelayMillis)
            return onFrame(currentTimeMillis() * 1_000_000L)
        }
    }

    private class RecordingPainter(override val intrinsicSize: Size) :
        Painter(), RememberObserver, GlideAnimatablePainter {
        var drawCount: Int = 0
        var lastAlpha: Float = DefaultAlpha
        var lastColorFilter: ColorFilter? = null
        var rememberedCount: Int = 0
        var forgottenCount: Int = 0
        var abandonedCount: Int = 0

        private var alpha: Float = DefaultAlpha
        private var colorFilter: ColorFilter? = null
        private var animRunning: Boolean = false

        override val isAnimationRunning: Boolean
            get() = animRunning

        override fun DrawScope.onDraw() {
            drawCount++
            lastAlpha = alpha
            lastColorFilter = colorFilter
        }

        override fun applyAlpha(alpha: Float): Boolean {
            this.alpha = alpha
            return true
        }

        override fun applyColorFilter(colorFilter: ColorFilter?): Boolean {
            this.colorFilter = colorFilter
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

        override fun startAnimation() {
            animRunning = true
        }

        override fun stopAnimation() {
            animRunning = false
        }
    }

    private class DisposableLoadingObserverPainter(override val intrinsicSize: Size) :
        Painter(), RememberObserver, GlideAnimatablePainter {
        var drawCount: Int = 0
        var lastAlpha: Float = DefaultAlpha
        var rememberedCount: Int = 0
        var forgottenCount: Int = 0
        var abandonedCount: Int = 0
        var isDisposed: Boolean = false
        override var isAnimationRunning: Boolean = false
            private set

        private var currentAlpha: Float = DefaultAlpha

        override fun DrawScope.onDraw() {
            assertFalse(isDisposed, "Disposed loading painter must not be drawn")
            drawCount++
            lastAlpha = currentAlpha
        }

        override fun applyAlpha(alpha: Float): Boolean {
            currentAlpha = alpha
            return true
        }

        override fun applyColorFilter(colorFilter: ColorFilter?): Boolean = true

        override fun applyLayoutDirection(layoutDirection: LayoutDirection): Boolean = true

        override fun onRemembered() {
            assertFalse(isDisposed, "Disposed loading painter must not be re-remembered")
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
            assertFalse(isDisposed, "Disposed loading painter must not startAnimation()")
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

        override fun concat(matrix: androidx.compose.ui.graphics.Matrix) = Unit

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

        override fun drawVertices(
            vertices: Vertices,
            blendMode: androidx.compose.ui.graphics.BlendMode,
            paint: Paint,
        ) = Unit

        override fun enableZ() = Unit

        override fun disableZ() = Unit
    }

    private data class FakeRemoteModel(val id: String, val width: Int, val height: Int)

    private data class FakePlatformImage(
        override val width: Int,
        override val height: Int,
        override val byteSize: Int = width * height * 4,
    ) : PlatformImage

    private fun createRemoteTestGlideCore(dispatcher: TestDispatcher): GlideCore =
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
                    FakeRemoteModel::class,
                    FakeRemoteModel::class,
                    object : CoreModelLoaderFactory<FakeRemoteModel, FakeRemoteModel> {
                        override fun build(
                            multiFactory: CoreMultiModelLoaderFactory
                        ): CoreModelLoader<FakeRemoteModel, FakeRemoteModel> =
                            object : CoreModelLoader<FakeRemoteModel, FakeRemoteModel> {
                                override fun handles(model: FakeRemoteModel): Boolean = true

                                override fun buildLoadData(
                                    model: FakeRemoteModel,
                                    width: Int,
                                    height: Int,
                                    options: CoreOptions,
                                ): CoreModelLoader.LoadData<FakeRemoteModel> =
                                    CoreModelLoader.LoadData(
                                        sourceKey = CoreObjectKey(model.id),
                                        fetcher =
                                            object : CoreDataFetcher<FakeRemoteModel> {
                                                override val dataClass: KClass<FakeRemoteModel> =
                                                    FakeRemoteModel::class
                                                override val dataSource: CoreDataSource =
                                                    CoreDataSource.REMOTE

                                                override fun loadData(
                                                    priority: CorePriority,
                                                    callback:
                                                        CoreDataFetcher.DataCallback<
                                                            in FakeRemoteModel
                                                        >,
                                                ) {
                                                    callback.onDataReady(model)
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
                    FakeRemoteModel::class,
                    FakePlatformImage::class,
                    object : CoreResourceDecoder<FakeRemoteModel, FakePlatformImage> {
                        override fun handles(
                            source: FakeRemoteModel,
                            options: CoreOptions,
                        ): Boolean = true

                        override fun decode(
                            source: FakeRemoteModel,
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
}
