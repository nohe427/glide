package com.bumptech.glide.compose

import androidx.compose.runtime.RememberObserver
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
import com.bumptech.glide.core.WasmPlatformImage
import com.bumptech.glide.core.gifdecoder.GifFrameBuffer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull

class WasmPlatformImagePainterTest {
    @Test
    fun argbPixelsToRgbaBytesUnpacksChannelsAccurately() {
        val pixels = intArrayOf(0x80112233.toInt(), 0xFFAABBCC.toInt())
        val rgba = assertNotNull(argbPixelsToRgbaBytes(pixels, width = 2, height = 1))
        assertContentEquals(
            byteArrayOf(
                0x11.toByte(),
                0x22.toByte(),
                0x33.toByte(),
                0x80.toByte(),
                0xAA.toByte(),
                0xBB.toByte(),
                0xCC.toByte(),
                0xFF.toByte(),
            ),
            rgba,
        )
    }

    @Test
    fun wasmPlatformImageConvertsPixelsAndHandlesRecycledSafely() {
        val pixels = IntArray(TEST_WIDTH * TEST_HEIGHT) { 0xFF336699.toInt() }
        val image =
            WasmPlatformImage.fromPixels(width = TEST_WIDTH, height = TEST_HEIGHT, pixels = pixels)

        val painter = image.toPainter()
        assertIs<BitmapPainter>(painter)
        assertEquals(Size(TEST_WIDTH.toFloat(), TEST_HEIGHT.toFloat()), painter.intrinsicSize)

        image.recycle()
        val recycledPainter = image.toPainter()
        assertFalse(recycledPainter is BitmapPainter)
        assertEquals(
            Size(TEST_WIDTH.toFloat(), TEST_HEIGHT.toFloat()),
            recycledPainter.intrinsicSize,
        )
    }

    @Test
    fun wasmPlatformImagePropagatesFilterQualityAndPreservesOwnership() {
        val pixels = IntArray(TEST_WIDTH * TEST_HEIGHT) { 0xFF115599.toInt() }
        val image =
            WasmPlatformImage.fromPixels(width = TEST_WIDTH, height = TEST_HEIGHT, pixels = pixels)

        for (quality in
            listOf(
                FilterQuality.None,
                FilterQuality.Low,
                FilterQuality.Medium,
                FilterQuality.High,
            )) {
            val painter = image.toPainter(quality)
            assertIs<BitmapPainter>(painter)
            val canvas = RecordingCanvas()
            CanvasDrawScope().draw(
                density = Density(1f),
                layoutDirection = LayoutDirection.Ltr,
                canvas = canvas,
                size = Size(TEST_WIDTH.toFloat(), TEST_HEIGHT.toFloat()),
            ) {
                with(painter) { draw(size = size) }
            }
            assertEquals(1, canvas.drawImageRectCount)
            assertEquals(quality, canvas.lastFilterQuality)
            forgetIfRememberObserver(painter)
            assertFalse(image.isRecycled)
        }

        val gifBitmap =
            assertNotNull(
                gifFrameBufferToImageBitmap(
                    GifFrameBuffer(
                        width = TEST_WIDTH,
                        height = TEST_HEIGHT,
                        pixels = pixels,
                        hasAlpha = true,
                    )
                )
            )
        assertEquals(TEST_WIDTH, gifBitmap.width)
        assertEquals(TEST_HEIGHT, gifBitmap.height)
    }

    private fun forgetIfRememberObserver(painter: Painter) {
        (painter as? RememberObserver)?.onForgotten()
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

    private companion object {
        private const val TEST_WIDTH = 4
        private const val TEST_HEIGHT = 3
    }
}
