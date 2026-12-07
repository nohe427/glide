package com.bumptech.glide.compose

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.Vertices
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.JvmPlatformImage
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.GifFrameBuffer
import com.bumptech.glide.core.withJvmDefaults
import java.awt.Color as AwtColor
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Base64
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest

class JvmPlatformImagePainterTest {
    @Test
    fun jvmPlatformImage_convertsArgbAndRgbBufferedImagesToBitmapPainter() {
        val argb = BufferedImage(24, 16, BufferedImage.TYPE_INT_ARGB)
        argb.setRGB(0, 0, AwtColor(0x11, 0x22, 0x33, 0xFF).rgb)
        val argbPainter = JvmPlatformImage(argb).toPainter()
        assertIs<BitmapPainter>(argbPainter)
        assertEquals(Size(24f, 16f), argbPainter.intrinsicSize)

        val rgb = BufferedImage(12, 8, BufferedImage.TYPE_INT_RGB)
        rgb.setRGB(0, 0, AwtColor(0xAA, 0xBB, 0xCC).rgb)
        val rgbPainter = JvmPlatformImage(rgb).toPainter()
        assertIs<BitmapPainter>(rgbPainter)
        assertEquals(Size(12f, 8f), rgbPainter.intrinsicSize)
    }

    @Test
    fun jvmPlatformImage_propagatesFilterQualityAndDoesNotFlushCachedImageOnForgotten() {
        val buffered = BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB)
        buffered.setRGB(0, 0, AwtColor.CYAN.rgb)
        val platformImage = JvmPlatformImage(buffered)

        for (quality in
            listOf(
                FilterQuality.None,
                FilterQuality.Low,
                FilterQuality.Medium,
                FilterQuality.High,
            )) {
            val painter = platformImage.toPainter(quality)
            assertIs<BitmapPainter>(painter)
            val canvas = RecordingCanvas()
            CanvasDrawScope().draw(
                density = Density(1f),
                layoutDirection = LayoutDirection.Ltr,
                canvas = canvas,
                size = Size(16f, 16f),
            ) {
                with(painter) { draw(size = size) }
            }
            assertEquals(1, canvas.drawImageRectCount)
            assertEquals(quality, canvas.lastFilterQuality)
            forgetIfRememberObserver(painter)
        }

        // Default 0-arg overload uses DrawScope.DefaultFilterQuality (Low).
        val defaultPainter = platformImage.toPainter()
        val defaultCanvas = RecordingCanvas()
        CanvasDrawScope().draw(
            density = Density(1f),
            layoutDirection = LayoutDirection.Ltr,
            canvas = defaultCanvas,
            size = Size(8f, 8f),
        ) {
            with(defaultPainter) { draw(size = size) }
        }
        assertEquals(FilterQuality.Low, defaultCanvas.lastFilterQuality)
        // Cached BufferedImage remains intact after painter lifecycle callbacks.
        assertEquals(AwtColor.CYAN.rgb, buffered.getRGB(0, 0))
    }

    private fun forgetIfRememberObserver(painter: Painter) {
        (painter as? RememberObserver)?.onForgotten()
    }

    @Test
    fun jvmGifFrameBufferToImageBitmap_convertsPixelsAccurately() {
        val pixels =
            intArrayOf(
                0xFFFF0000.toInt(),
                0xFF00FF00.toInt(),
                0xFF0000FF.toInt(),
                0x80FFFFFF.toInt(),
            )
        val bitmap =
            assertNotNull(
                gifFrameBufferToImageBitmap(
                    GifFrameBuffer(width = 2, height = 2, pixels = pixels, hasAlpha = true)
                )
            )
        assertEquals(2, bitmap.width)
        assertEquals(2, bitmap.height)
        val readBack = IntArray(4)
        bitmap.readPixels(readBack)
        assertEquals(pixels[0], readBack[0])
        assertEquals(pixels[1], readBack[1])
        assertEquals(pixels[2], readBack[2])
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun animatedImagePainter_jvmCompositionStaysAtOneAcrossFrameAdvances() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = JvmTestFrameClock()
        val scope = CoroutineScope(dispatcher + SupervisorJob() + clock)
        val recomposer = Recomposer(scope.coroutineContext)
        val composition = Composition(JvmUnitApplier(), recomposer)
        val recomposerJob = scope.launch { recomposer.runRecomposeAndApplyChanges() }
        testScheduler.runCurrent()
        try {
            val painter =
                AnimatedImagePainter(
                    frameSource = createTwoColorFrameSource(),
                    scope = scope,
                    filterQuality = FilterQuality.High,
                )
            var compositionCount = 0
            composition.setContent {
                compositionCount++
                val remembered = remember { painter }
                assertEquals(Size(4f, 4f), remembered.intrinsicSize)
            }
            testScheduler.runCurrent()
            assertEquals(1, compositionCount)

            clock.sendFrame()
            testScheduler.runCurrent()
            repeat(4) {
                clock.advanceByMillis(50L)
                Snapshot.sendApplyNotifications()
                testScheduler.runCurrent()
            }
            assertEquals(1, compositionCount)

            val canvas = RecordingCanvas()
            CanvasDrawScope().draw(
                density = Density(1f),
                layoutDirection = LayoutDirection.Ltr,
                canvas = canvas,
                size = Size(8f, 8f),
            ) {
                with(painter) { draw(size = size) }
            }
            assertEquals(1, canvas.drawImageRectCount)
            assertEquals(FilterQuality.High, canvas.lastFilterQuality)
        } finally {
            composition.dispose()
            recomposer.cancel()
            recomposerJob.cancel()
            scope.coroutineContext[Job]?.cancel()
        }
    }

    private fun createTwoColorFrameSource(): AnimatedImageFrameSource {
        val frame0 =
            assertNotNull(
                gifFrameBufferToImageBitmap(
                    GifFrameBuffer(4, 4, IntArray(16) { 0xFFFF0000.toInt() }, hasAlpha = false)
                )
            )
        val frame1 =
            assertNotNull(
                gifFrameBufferToImageBitmap(
                    GifFrameBuffer(4, 4, IntArray(16) { 0xFF00FF00.toInt() }, hasAlpha = false)
                )
            )
        return object : AnimatedImageFrameSource {
            private var idx = -1
            override val intrinsicWidth: Int = 4
            override val intrinsicHeight: Int = 4
            override val frameCount: Int = 2
            override val totalIterationCount: Int = 0
            override val currentFrameIndex: Int
                get() = idx

            override fun advance() {
                idx = (idx + 1) % 2
            }

            override fun nextDelayMillis(): Long = 50L

            override fun decodeCurrentFrameBitmap(): ImageBitmap = if (idx == 0) frame0 else frame1

            override fun reset() {
                idx = -1
            }

            override fun dispose() = Unit
        }
    }

    private class JvmTestFrameClock : MonotonicFrameClock {
        private var timeNanos: Long = 0L
        private val waiters = mutableListOf<Pair<CancellableContinuation<Any?>, (Long) -> Any?>>()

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

    private class JvmUnitApplier : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit

        override fun insertBottomUp(index: Int, instance: Unit) = Unit

        override fun remove(index: Int, count: Int) = Unit

        override fun move(from: Int, to: Int, count: Int) = Unit

        override fun onClear() = Unit
    }

    @Suppress("TooManyFunctions")
    private class RecordingCanvas : Canvas {
        var drawImageRectCount: Int = 0
        var lastFilterQuality: FilterQuality? = null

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
        ) {
            drawImageRectCount++
            lastFilterQuality = paint.filterQuality
        }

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

    @Test
    fun glideRequestManager_endToEndDataUriLoadsIntoBitmapPainter() = runTest {
        val source = BufferedImage(10, 6, BufferedImage.TYPE_INT_ARGB)
        source.setRGB(0, 0, AwtColor.MAGENTA.rgb)
        val pngBytes =
            ByteArrayOutputStream().use { out ->
                ImageIO.write(source, "png", out)
                out.toByteArray()
            }
        val dataUrl = "data:image/png;base64," + Base64.getEncoder().encodeToString(pngBytes)

        val core = GlideCore.builder().withJvmDefaults().build()
        try {
            val request = GlideRequestManager(core).load(dataUrl).buildImageRequest()
            val result = core.execute(request)
            val success = assertIs<GlideResult.Success<PlatformImage>>(result)
            success.use {
                val painter = it.value.toPainter()
                assertIs<BitmapPainter>(painter)
                assertEquals(Size(10f, 6f), painter.intrinsicSize)
            }
        } finally {
            core.shutdown()
        }
    }
}
