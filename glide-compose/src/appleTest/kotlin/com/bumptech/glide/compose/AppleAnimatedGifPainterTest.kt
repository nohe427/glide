@file:OptIn(ExperimentalCoroutinesApi::class)
@file:Suppress("MagicNumber")

package com.bumptech.glide.compose

import androidx.compose.runtime.MonotonicFrameClock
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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.bumptech.glide.core.ApplePlatformImage
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.withAppleDefaults
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toPath

class AppleAnimatedGifPainterTest {
    @Test
    fun appleGifPlatformImageConvertsToManagedAnimatedPainterAndSupportsDisableAnimation() =
        runTest {
            val cacheDir =
                "${FileSystem.SYSTEM_TEMPORARY_DIRECTORY}/glide_apple_anim_${cacheDirSuffix()}"
                    .toPath()
            val core = GlideCore.Builder().withAppleDefaults(cacheDirectory = cacheDir).build()
            try {
                val gifBytes = createRedBlueTwoFrameGifBytes()
                val animatedResult =
                    core.execute(
                        ImageRequest(model = gifBytes, transcodeClass = PlatformImage::class)
                    )
                val animatedSuccess = assertIs<GlideResult.Success<PlatformImage>>(animatedResult)
                try {
                    val appleImage = assertIs<ApplePlatformImage>(animatedSuccess.value)
                    assertTrue(appleImage.isAnimated)
                    val painter =
                        assertIs<ManagedAnimatedImagePainter>(
                            appleImage.toPainter(FilterQuality.Low)
                        )
                    assertEquals(Size(2f, 2f), painter.intrinsicSize)
                    painter.onRemembered()
                    assertTrue(painter.isAnimationRunning)
                    painter.stopAnimation()
                    assertFalse(painter.isAnimationRunning)
                    painter.onForgotten()
                    assertTrue(painter.isDisposed)
                } finally {
                    animatedSuccess.release()
                }

                val staticConfig =
                    RequestConfig.builder()
                        .option(CoreGifDecoder.DISABLE_ANIMATION_OPTION, true)
                        .build()
                val staticResult =
                    core.execute(
                        ImageRequest(
                            model = gifBytes,
                            transcodeClass = PlatformImage::class,
                            config = staticConfig,
                        )
                    )
                val staticSuccess = assertIs<GlideResult.Success<PlatformImage>>(staticResult)
                try {
                    assertFalse(staticSuccess.value.isAnimated)
                    assertIs<AppleBitmapPainter>(staticSuccess.value.toPainter())
                } finally {
                    staticSuccess.release()
                }
            } finally {
                core.clearDiskCache()
                core.shutdown()
                FileSystem.SYSTEM.deleteRecursively(cacheDir)
            }
        }

    @Test
    fun appleGifToPainterClosesSkiaBitmapsHonorsClockLifecycleAndGuardsPostDisposal() = runTest {
        val cacheDir =
            "${FileSystem.SYSTEM_TEMPORARY_DIRECTORY}/glide_apple_close_${cacheDirSuffix()}"
                .toPath()
        val core = GlideCore.Builder().withAppleDefaults(cacheDirectory = cacheDir).build()
        try {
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
                verifyAppleTrackedLifecycleAndDisposal(
                    appleImage = assertIs<ApplePlatformImage>(success.value),
                    scheduler = testScheduler,
                )
            } finally {
                success.release()
            }
        } finally {
            core.clearDiskCache()
            core.shutdown()
            FileSystem.SYSTEM.deleteRecursively(cacheDir)
        }
    }

    private fun verifyAppleTrackedLifecycleAndDisposal(
        appleImage: ApplePlatformImage,
        scheduler: kotlinx.coroutines.test.TestCoroutineScheduler,
    ) {
        val clock = AppleGifManualClock()
        val scope = CoroutineScope(StandardTestDispatcher(scheduler) + SupervisorJob() + clock)
        val lifecycle = GlideLifecycleState(GlideLifecycleStatus.STOPPED)
        val painter =
            assertIs<ManagedAnimatedImagePainter>(
                appleImage.toPainter(
                    scope = scope,
                    lifecycleState = lifecycle,
                    filterQuality = FilterQuality.Medium,
                )
            )
        val canvas = AppleGifCapturingCanvas()
        drawAppleAnimatedPainter(painter, canvas, Size(2f, 2f))
        val previewBitmap = canvas.distinctBitmaps.single()
        assertFalse(previewBitmap.asSkiaBitmap().isClosed)

        painter.onRemembered()
        scheduler.runCurrent()
        assertTrue(previewBitmap.asSkiaBitmap().isClosed)
        assertFalse(painter.isAnimationRunning)
        assertEquals(0, clock.waiterCount)
        drawAppleAnimatedPainter(painter, canvas, Size.Unspecified)

        lifecycle.start()
        scheduler.runCurrent()
        assertTrue(painter.isAnimationRunning)
        clock.sendFrame()
        scheduler.runCurrent()

        repeat(4) {
            drawAppleAnimatedPainter(painter, canvas, Size(2f, 2f))
            clock.advanceByMillis(50L)
            scheduler.runCurrent()
        }
        drawAppleAnimatedPainter(painter, canvas, Size(2f, 2f))
        val animatedBitmaps = canvas.distinctBitmaps.drop(1)
        assertTrue(animatedBitmaps.size >= 4)
        assertTrue(animatedBitmaps.first().asSkiaBitmap().isClosed)

        painter.onForgotten()
        scheduler.runCurrent()
        assertTrue(painter.isDisposed)
        assertTrue(canvas.distinctBitmaps.all { it.asSkiaBitmap().isClosed })

        val drawCountBefore = canvas.drawCount
        drawAppleAnimatedPainter(painter, canvas, Size(2f, 2f))
        drawAppleAnimatedPainter(painter, canvas, Size.Unspecified)
        assertEquals(drawCountBefore, canvas.drawCount)
        scope.coroutineContext[Job]?.cancel()
    }

    private fun cacheDirSuffix(): String = kotlin.random.Random.nextLong().toString().trimStart('-')
}

private fun drawAppleAnimatedPainter(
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

private class AppleGifManualClock : MonotonicFrameClock {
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
private class AppleGifCapturingCanvas : Canvas {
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
