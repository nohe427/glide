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
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.WasmPlatformImage
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.withWasmDefaults
import kotlin.reflect.KClass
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

class WasmAnimatedGifPainterTest {
    @Test
    fun wasmGifPlatformImageConvertsToManagedAnimatedPainterAndSupportsDisableAnimation() =
        runTest {
            val core = createWasmTestCore()
            try {
                val gifBytes = createRedBlueTwoFrameGifBytes()
                verifyAnimatedWasmPainter(core, gifBytes)
                verifyDisabledAnimationFallback(core, gifBytes)
            } finally {
                core.shutdown()
            }
        }

    @Test
    fun wasmGifToPainterClosesFrameBitmapsHonorsClockLifecycleAndGuardsPostDisposal() = runTest {
        val core = createWasmTestCore()
        try {
            val gifBytes =
                createSolidMultiFrameGifBytes(
                    frameRgbs = intArrayOf(0xFF0000, 0x00FF00, 0x0000FF),
                    delayCentiseconds = 5,
                )
            val success =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(
                        ImageRequest(model = gifBytes, transcodeClass = PlatformImage::class)
                    )
                )
            try {
                verifyWasmTrackedLifecycleAndDisposal(
                    wasmImage = assertIs<WasmPlatformImage>(success.value),
                    scheduler = testScheduler,
                )
            } finally {
                success.release()
            }
        } finally {
            core.shutdown()
        }
    }

    private fun verifyWasmTrackedLifecycleAndDisposal(
        wasmImage: WasmPlatformImage,
        scheduler: kotlinx.coroutines.test.TestCoroutineScheduler,
    ) {
        val clock = WasmGifManualClock()
        val scope = CoroutineScope(StandardTestDispatcher(scheduler) + SupervisorJob() + clock)
        val lifecycle = GlideLifecycleState(GlideLifecycleStatus.STOPPED)
        val painter =
            assertIs<ManagedAnimatedImagePainter>(
                wasmImage.toPainter(
                    scope = scope,
                    lifecycleState = lifecycle,
                    filterQuality = FilterQuality.Medium,
                )
            )
        val canvas = WasmGifCapturingCanvas()
        drawWasmAnimatedPainter(painter, canvas, Size(2f, 2f))
        val previewBitmap = canvas.distinctBitmaps.single()
        assertFalse(isComposeImageBitmapClosed(previewBitmap))

        painter.onRemembered()
        scheduler.runCurrent()
        assertTrue(isComposeImageBitmapClosed(previewBitmap))
        assertFalse(painter.isAnimationRunning)
        assertEquals(0, clock.waiterCount)
        drawWasmAnimatedPainter(painter, canvas, Size.Unspecified)

        lifecycle.start()
        scheduler.runCurrent()
        assertTrue(painter.isAnimationRunning)
        clock.sendFrame()
        scheduler.runCurrent()
        drawWasmAnimatedPainter(painter, canvas, Size(2f, 2f))
        val frame0 = canvas.lastImage!!
        assertFalse(isComposeImageBitmapClosed(frame0))

        clock.advanceByMillis(50L)
        scheduler.runCurrent()
        drawWasmAnimatedPainter(painter, canvas, Size(2f, 2f))
        val frame1 = canvas.lastImage!!
        assertTrue(isComposeImageBitmapClosed(frame0))
        assertFalse(isComposeImageBitmapClosed(frame1))

        painter.onForgotten()
        scheduler.runCurrent()
        assertTrue(painter.isDisposed)
        assertTrue(isComposeImageBitmapClosed(frame1))

        val drawCountBefore = canvas.drawCount
        drawWasmAnimatedPainter(painter, canvas, Size(2f, 2f))
        drawWasmAnimatedPainter(painter, canvas, Size.Unspecified)
        assertEquals(drawCountBefore, canvas.drawCount)
        scope.coroutineContext[Job]?.cancel()
    }

    private suspend fun verifyAnimatedWasmPainter(core: GlideCore, gifBytes: ByteArray) {
        val result =
            core.execute(ImageRequest(model = gifBytes, transcodeClass = PlatformImage::class))
        val success = assertIs<GlideResult.Success<PlatformImage>>(result)
        try {
            val wasmImage = assertIs<WasmPlatformImage>(success.value)
            assertTrue(wasmImage.isAnimated)
            val painter =
                assertIs<ManagedAnimatedImagePainter>(wasmImage.toPainter(FilterQuality.Low))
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
            painter.onForgotten()
            assertTrue(painter.isDisposed)
        } finally {
            success.release()
        }
    }

    private suspend fun verifyDisabledAnimationFallback(core: GlideCore, gifBytes: ByteArray) {
        val staticConfig =
            RequestConfig.builder().option(CoreGifDecoder.DISABLE_ANIMATION_OPTION, true).build()
        val result =
            core.execute(
                ImageRequest(
                    model = gifBytes,
                    transcodeClass = PlatformImage::class,
                    config = staticConfig,
                )
            )
        val success = assertIs<GlideResult.Success<PlatformImage>>(result)
        try {
            assertFalse(success.value.isAnimated)
            assertIs<WasmSkiaBitmapPainter>(success.value.toPainter())
        } finally {
            success.release()
        }
    }

    private fun createWasmTestCore(): GlideCore =
        GlideCore.Builder()
            .withWasmDefaults()
            .components {
                append(
                    ByteArray::class,
                    WasmPlatformImage::class,
                    object : CoreResourceDecoder<ByteArray, WasmPlatformImage> {
                        override fun handles(source: ByteArray, options: CoreOptions): Boolean =
                            options.get(CoreGifDecoder.DISABLE_ANIMATION_OPTION) == true

                        override fun decode(
                            source: ByteArray,
                            width: Int,
                            height: Int,
                            options: CoreOptions,
                        ): CoreResource<WasmPlatformImage> {
                            val staticImage =
                                WasmPlatformImage.fromPixels(
                                    width = 2,
                                    height = 2,
                                    pixels = IntArray(4) { 0xFFFF0000.toInt() },
                                    hasAlpha = false,
                                )
                            return object : CoreResource<WasmPlatformImage> {
                                override val resourceClass: KClass<WasmPlatformImage> =
                                    WasmPlatformImage::class
                                override val size: Int = staticImage.byteSize

                                override fun get(): WasmPlatformImage = staticImage

                                override fun recycle() = staticImage.recycle()
                            }
                        }
                    },
                )
            }
            .build()
}

private fun drawWasmAnimatedPainter(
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

private class WasmGifManualClock : MonotonicFrameClock {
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
private class WasmGifCapturingCanvas : Canvas {
    val distinctBitmaps = LinkedHashSet<ImageBitmap>()
    var drawCount: Int = 0
    var lastImage: ImageBitmap? = null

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
        lastImage = image
        distinctBitmaps.add(image)
    }

    override fun drawPoints(pointMode: PointMode, points: List<Offset>, paint: Paint) = Unit

    override fun drawRawPoints(pointMode: PointMode, points: FloatArray, paint: Paint) = Unit

    override fun drawVertices(vertices: Vertices, blendMode: BlendMode, paint: Paint) = Unit

    override fun enableZ() = Unit

    override fun disableZ() = Unit
}
