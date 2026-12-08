@file:OptIn(ExperimentalCoroutinesApi::class)
@file:Suppress("MagicNumber")

package com.bumptech.glide.compose

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.Vertices
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.JvmPlatformImage
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.withJvmDefaults
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toPath

class JvmAnimatedGifPainterTest {
    @Test
    fun jvmGifPlatformImage_convertsToManagedAnimatedImagePainterAndRendersFrameZero() = runTest {
        val cacheDir =
            "${FileSystem.SYSTEM_TEMPORARY_DIRECTORY}/glide_jvm_anim_${System.nanoTime()}".toPath()
        val core = GlideCore.Builder().withJvmDefaults(cacheDirectory = cacheDir).build()
        try {
            val gifBytes = createRedBlueTwoFrameGifBytes()
            val result =
                core.execute(ImageRequest(model = gifBytes, transcodeClass = PlatformImage::class))
            val success = assertIs<GlideResult.Success<PlatformImage>>(result)
            try {
                val jvmImage = assertIs<JvmPlatformImage>(success.value)
                assertTrue(jvmImage.isAnimated)

                val painter =
                    assertIs<ManagedAnimatedImagePainter>(jvmImage.toPainter(FilterQuality.Medium))
                assertEquals(Size(2f, 2f), painter.intrinsicSize)

                val targetBitmap = ImageBitmap(2, 2)
                CanvasDrawScope().draw(
                    density = Density(1f),
                    layoutDirection = LayoutDirection.Ltr,
                    canvas = Canvas(targetBitmap),
                    size = Size(2f, 2f),
                ) {
                    with(painter) { draw(size = size) }
                }
                val pixels = IntArray(4)
                targetBitmap.readPixels(pixels)
                assertEquals(0xFFFF0000.toInt(), pixels[0])

                painter.onRemembered()
                assertTrue(painter.isAnimationRunning)
                painter.stopAnimation()
                assertFalse(painter.isAnimationRunning)
                painter.startAnimation()
                assertTrue(painter.isAnimationRunning)
                painter.onForgotten()
                assertTrue(painter.isDisposed)
            } finally {
                success.release()
            }
        } finally {
            core.clearDiskCache()
            core.shutdown()
            FileSystem.SYSTEM.deleteRecursively(cacheDir)
        }
    }

    @Test
    fun jvmGifWithDisableAnimationOption_producesStaticBitmapPainter() = runTest {
        val cacheDir =
            "${FileSystem.SYSTEM_TEMPORARY_DIRECTORY}/glide_jvm_static_${System.nanoTime()}"
                .toPath()
        val core = GlideCore.Builder().withJvmDefaults(cacheDirectory = cacheDir).build()
        try {
            val gifBytes = createRedBlueTwoFrameGifBytes()
            val config =
                RequestConfig.builder()
                    .option(CoreGifDecoder.DISABLE_ANIMATION_OPTION, true)
                    .build()
            val result =
                core.execute(
                    ImageRequest(
                        model = gifBytes,
                        transcodeClass = PlatformImage::class,
                        config = config,
                    )
                )
            val success = assertIs<GlideResult.Success<PlatformImage>>(result)
            try {
                assertFalse(success.value.isAnimated)
                assertIs<BitmapPainter>(success.value.toPainter())
            } finally {
                success.release()
            }
        } finally {
            core.clearDiskCache()
            core.shutdown()
            FileSystem.SYSTEM.deleteRecursively(cacheDir)
        }
    }

    @Test
    fun jvmAnimatedGifPainter_closesSkiaBitmapsAcrossFramesAndOnDisposal() = runTest {
        withJvmGifCore { core ->
            val gifBytes =
                createSolidMultiFrameGifBytes(
                    frameRgbs = intArrayOf(0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00),
                    delayCentiseconds = 5,
                )
            val success =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(
                        ImageRequest(model = gifBytes, transcodeClass = PlatformImage::class)
                    )
                )
            try {
                verifyJvmFrameClosureAndPostDisposal(
                    jvmImage = assertIs<JvmPlatformImage>(success.value),
                    scheduler = testScheduler,
                )
            } finally {
                success.release()
            }
        }
    }

    @Test
    fun jvmAnimatedGifPainter_concurrentOffThreadDecodeAndDisposalNeverRacesOrLeaks() =
        runBlocking {
            withJvmGifCore { core ->
                val gifBytes =
                    createSolidMultiFrameGifBytes(
                        frameRgbs = intArrayOf(0xFF0000, 0x00FF00, 0x0000FF, 0xFFFFFF),
                        delayCentiseconds = 2,
                    )
                val success =
                    assertIs<GlideResult.Success<PlatformImage>>(
                        core.execute(
                            ImageRequest(model = gifBytes, transcodeClass = PlatformImage::class)
                        )
                    )
                try {
                    verifyConcurrentOffThreadDecodeAndStoppedLifecycle(
                        assertIs<JvmPlatformImage>(success.value)
                    )
                } finally {
                    success.release()
                }
            }
        }

    private suspend fun withJvmGifCore(block: suspend (GlideCore) -> Unit) {
        val cacheDir =
            "${FileSystem.SYSTEM_TEMPORARY_DIRECTORY}/glide_jvm_anim_${System.nanoTime()}".toPath()
        val core = GlideCore.Builder().withJvmDefaults(cacheDirectory = cacheDir).build()
        try {
            block(core)
        } finally {
            core.clearDiskCache()
            core.shutdown()
            FileSystem.SYSTEM.deleteRecursively(cacheDir)
        }
    }

    private fun verifyJvmFrameClosureAndPostDisposal(
        jvmImage: JvmPlatformImage,
        scheduler: kotlinx.coroutines.test.TestCoroutineScheduler,
    ) {
        val clock = JvmGifManualClock()
        val scope = CoroutineScope(StandardTestDispatcher(scheduler) + SupervisorJob() + clock)
        val lifecycle = GlideLifecycleState(GlideLifecycleStatus.STOPPED)
        val painter =
            assertIs<ManagedAnimatedImagePainter>(
                jvmImage.toPainter(
                    scope = scope,
                    lifecycleState = lifecycle,
                    filterQuality = FilterQuality.Medium,
                )
            )
        val canvas = JvmGifCapturingCanvas()
        drawJvmAnimatedPainter(painter, canvas, Size(2f, 2f))
        val previewBitmap = canvas.distinctBitmaps.single()
        assertFalse(previewBitmap.asSkiaBitmap().isClosed)

        painter.onRemembered()
        scheduler.runCurrent()
        assertTrue(previewBitmap.asSkiaBitmap().isClosed)
        assertFalse(painter.isAnimationRunning)
        assertEquals(0, clock.waiterCount)
        drawJvmAnimatedPainter(painter, canvas, Size.Unspecified)

        lifecycle.start()
        scheduler.runCurrent()
        assertTrue(painter.isAnimationRunning)
        clock.sendFrame()
        scheduler.runCurrent()

        repeat(4) {
            drawJvmAnimatedPainter(painter, canvas, Size(2f, 2f))
            clock.advanceByMillis(50L)
            scheduler.runCurrent()
        }
        drawJvmAnimatedPainter(painter, canvas, Size(2f, 2f))
        val animatedBitmaps = canvas.distinctBitmaps.drop(1)
        assertTrue(animatedBitmaps.size >= 4)
        assertTrue(animatedBitmaps.first().asSkiaBitmap().isClosed)

        painter.onForgotten()
        scheduler.runCurrent()
        assertTrue(painter.isDisposed)
        assertTrue(canvas.distinctBitmaps.all { it.asSkiaBitmap().isClosed })

        val drawCountBefore = canvas.drawCount
        drawJvmAnimatedPainter(painter, canvas, Size(2f, 2f))
        drawJvmAnimatedPainter(painter, canvas, Size.Unspecified)
        assertEquals(drawCountBefore, canvas.drawCount)
        scope.coroutineContext[Job]?.cancel()
    }

    private suspend fun verifyConcurrentOffThreadDecodeAndStoppedLifecycle(
        jvmImage: JvmPlatformImage
    ) {
        val dummyState = androidx.compose.runtime.mutableIntStateOf(0)
        Snapshot.withMutableSnapshot { dummyState.intValue++ }
        val defaultNotifs = AtomicInteger(0)
        val observer =
            Snapshot.registerApplyObserver { _, _ ->
                if (Thread.currentThread().name.contains("DefaultDispatcher")) {
                    defaultNotifs.incrementAndGet()
                }
            }
        try {
            repeat(6) { iteration ->
                val canvas = JvmGifCapturingCanvas()
                val painter = assertIs<ManagedAnimatedImagePainter>(jvmImage.toPainter())
                painter.onRemembered()
                val bgScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
                val runner =
                    bgScope.launch {
                        repeat(10) {
                            drawJvmAnimatedPainter(painter, canvas, Size(2f, 2f))
                            delay(3)
                        }
                    }
                delay(25)
                if (iteration % 2 == 0) painter.onForgotten() else painter.onAbandoned()
                runner.join()
                bgScope.coroutineContext[Job]?.cancel()
                assertTrue(painter.isDisposed)
                assertFalse(painter.isAnimationRunning)
                assertTrue(canvas.distinctBitmaps.all { it.asSkiaBitmap().isClosed })
            }

            val countBeforeStopped = defaultNotifs.get()
            val clock = JvmGifManualClock()
            val composeScope = CoroutineScope(SupervisorJob() + clock)
            val stoppedLifecycle = GlideLifecycleState(GlideLifecycleStatus.STOPPED)
            val scopedPainter =
                assertIs<ManagedAnimatedImagePainter>(
                    jvmImage.toPainter(scope = composeScope, lifecycleState = stoppedLifecycle)
                )
            scopedPainter.onRemembered()
            delay(60)
            assertEquals(countBeforeStopped, defaultNotifs.get())
            assertFalse(scopedPainter.isAnimationRunning)
            assertEquals(0, clock.waiterCount)
            scopedPainter.onForgotten()
            composeScope.coroutineContext[Job]?.cancel()
        } finally {
            observer.dispose()
        }
    }
}

private fun drawJvmAnimatedPainter(
    painter: ManagedAnimatedImagePainter,
    canvas: Canvas,
    targetSize: Size,
) {
    CanvasDrawScope().draw(
        density = Density(1f),
        layoutDirection = LayoutDirection.Ltr,
        canvas = canvas,
        size = Size(2f, 2f),
    ) {
        if (targetSize.width.isFinite() && targetSize.height.isFinite()) {
            with(painter) { draw(size = targetSize) }
        } else {
            val overrideScope =
                object : DrawScope by this {
                    override val size: Size = targetSize
                }
            painter.drawForTest(overrideScope)
        }
    }
}

private class JvmGifManualClock : MonotonicFrameClock {
    private var timeNanos: Long = 0L
    private val waiters = mutableListOf<Pair<CancellableContinuation<Any?>, (Long) -> Any?>>()

    val waiterCount: Int
        get() = waiters.size

    @Suppress("UNCHECKED_CAST")
    override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R =
        suspendCancellableCoroutine { cont ->
            val entry = (cont as CancellableContinuation<Any?>) to (onFrame as (Long) -> Any?)
            waiters.add(entry)
            cont.invokeOnCancellation { waiters.remove(entry) }
        }

    fun sendFrame(nanos: Long = timeNanos) {
        timeNanos = nanos
        val current = waiters.toList()
        waiters.clear()
        for ((cont, cb) in current) {
            if (cont.isActive) {
                cont.resumeWith(runCatching { cb(nanos) })
            }
        }
    }

    fun advanceByMillis(millis: Long) {
        sendFrame(timeNanos + millis * 1_000_000L)
    }
}

@Suppress("TooManyFunctions")
private class JvmGifCapturingCanvas : Canvas {
    val distinctBitmaps = LinkedHashSet<ImageBitmap>()
    var drawCount: Int = 0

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
    ) {
        drawCount++
        distinctBitmaps.add(image)
    }

    override fun drawPoints(pointMode: PointMode, points: List<Offset>, paint: Paint) = Unit

    override fun drawRawPoints(pointMode: PointMode, points: FloatArray, paint: Paint) = Unit

    override fun drawVertices(vertices: Vertices, blendMode: BlendMode, paint: Paint) = Unit

    override fun enableZ() = Unit

    override fun disableZ() = Unit
}
