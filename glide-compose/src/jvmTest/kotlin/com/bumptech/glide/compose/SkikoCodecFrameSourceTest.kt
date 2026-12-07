package com.bumptech.glide.compose

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.LayoutDirection
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.jetbrains.skia.AnimationDisposalMode
import org.jetbrains.skia.AnimationFrameInfo
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas as SkiaCanvas
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.ImageInfo

class SkikoCodecFrameSourceTest {
    @Test
    fun preservesRequiredFrameAcrossRestorePreviousAndLoopWraparound() {
        val gifBytes = buildRestorePreviousFourFrameGifBytes()
        verifySkiaMetadata(gifBytes) { infos ->
            assertEquals(AnimationDisposalMode.RESTORE_PREVIOUS, infos[1].disposalMethod)
            assertEquals(0, infos[2].requiredFrame)
            assertEquals(2, infos[3].requiredFrame)
        }

        val expectedFrames =
            listOf(
                quadrantCanvas(COLOR_RED, COLOR_RED, COLOR_RED, COLOR_RED),
                quadrantCanvas(COLOR_GREEN, COLOR_RED, COLOR_RED, COLOR_RED),
                quadrantCanvas(COLOR_RED, COLOR_RED, COLOR_RED, COLOR_BLUE),
                quadrantCanvas(COLOR_RED, COLOR_GREEN, COLOR_RED, COLOR_BLUE),
            )

        val source = assertNotNull(SkikoCodecFrameSource.fromBytes(gifBytes))
        try {
            assertEquals(4, source.frameCount)
            repeat(2) { assertFrameSequence(source, expectedFrames) }
            source.reset()
            assertFrameSequence(source, expectedFrames)
        } finally {
            source.dispose()
        }
    }

    @Test
    fun preservesSnapshotIsolationAcrossSequentialFrames() {
        val gifBytes = buildRestorePreviousFourFrameGifBytes()
        val source = assertNotNull(SkikoCodecFrameSource.fromBytes(gifBytes))
        try {
            source.advance()
            val f0 = assertNotNull(source.decodeCurrentFrameBitmap())
            source.advance()
            val f1 = assertNotNull(source.decodeCurrentFrameBitmap())
            val expected0 = quadrantCanvas(COLOR_RED, COLOR_RED, COLOR_RED, COLOR_RED)
            val expected1 = quadrantCanvas(COLOR_GREEN, COLOR_RED, COLOR_RED, COLOR_RED)
            val expected2 = quadrantCanvas(COLOR_RED, COLOR_RED, COLOR_RED, COLOR_BLUE)
            assertExactReadPixels(f0, expected0)
            assertExactReadPixels(f1, expected1)

            source.advance()
            val f2 = assertNotNull(source.decodeCurrentFrameBitmap())
            assertExactReadPixels(f1, expected1)
            assertExactReadPixels(f2, expected2)
        } finally {
            source.dispose()
        }
    }

    @Test
    fun handlesDisposeToBackgroundSkippingRequiredFrameInWebp() {
        val skipWebpBytes = buildSkipRequiredFrameWebpBytes()
        verifySkiaMetadata(skipWebpBytes) { infos ->
            assertEquals(AnimationDisposalMode.RESTORE_BG_COLOR, infos[1].disposalMethod)
            assertEquals(0, infos[2].requiredFrame)
            assertEquals(2, infos[3].requiredFrame)
        }
        val expected =
            listOf(
                quadrantCanvas(COLOR_RED, COLOR_RED, COLOR_RED, COLOR_RED),
                quadrantCanvas(COLOR_GREEN, COLOR_RED, COLOR_RED, COLOR_RED),
                quadrantCanvas(COLOR_BLUE, COLOR_RED, COLOR_RED, COLOR_RED),
                quadrantCanvas(COLOR_BLUE, COLOR_RED, COLOR_RED, COLOR_GREEN),
            )
        val source = assertNotNull(SkikoCodecFrameSource.fromBytes(skipWebpBytes))
        try {
            assertFrameSequence(source, expected)
        } finally {
            source.dispose()
        }
    }

    @Test
    fun handlesDisposeToBackgroundIntroducingAlphaInOpaqueWebp() {
        val alphaIntroWebpBytes = buildAlphaIntroWebpBytes()
        val expected =
            listOf(
                quadrantCanvas(COLOR_RED, COLOR_RED, COLOR_RED, COLOR_RED),
                quadrantCanvas(COLOR_GREEN, COLOR_RED, COLOR_RED, COLOR_RED),
                quadrantCanvas(COLOR_TRANSPARENT, COLOR_RED, COLOR_RED, COLOR_BLUE),
            )
        val source = assertNotNull(SkikoCodecFrameSource.fromBytes(alphaIntroWebpBytes))
        try {
            assertFrameSequence(source, expected)
        } finally {
            source.dispose()
        }
    }

    @Test
    fun replaysFullFrameRestorePreviousSequentiallyAndIdempotently() {
        val gifBytes = buildFullFrameRestorePrevGifBytes()
        verifySkiaMetadata(gifBytes) { infos ->
            assertEquals(-1, infos[2].requiredFrame)
            assertEquals(AnimationDisposalMode.RESTORE_PREVIOUS, infos[2].disposalMethod)
            assertEquals(1, infos[3].requiredFrame)
        }
        val expectedFrame3 = quadrantCanvas(COLOR_GREEN, COLOR_RED, COLOR_RED, COLOR_GREEN)
        val expected =
            listOf(
                quadrantCanvas(COLOR_RED, COLOR_RED, COLOR_RED, COLOR_RED),
                quadrantCanvas(COLOR_GREEN, COLOR_RED, COLOR_RED, COLOR_RED),
                quadrantCanvas(COLOR_BLUE, COLOR_BLUE, COLOR_BLUE, COLOR_BLUE),
                expectedFrame3,
            )

        val source = assertNotNull(SkikoCodecFrameSource.fromBytes(gifBytes))
        try {
            assertFrameSequence(source, expected)
            assertExactReadPixels(assertNotNull(source.decodeCurrentFrameBitmap()), expectedFrame3)
        } finally {
            source.dispose()
        }
    }

    @Test
    fun replaysDependencyChainOnOutOfOrderAdvance() {
        val gifBytes = buildFullFrameRestorePrevGifBytes()
        val expectedFrame3 = quadrantCanvas(COLOR_GREEN, COLOR_RED, COLOR_RED, COLOR_GREEN)
        val source = assertNotNull(SkikoCodecFrameSource.fromBytes(gifBytes))
        try {
            repeat(4) { source.advance() }
            assertEquals(3, source.currentFrameIndex)
            assertExactReadPixels(assertNotNull(source.decodeCurrentFrameBitmap()), expectedFrame3)
        } finally {
            source.dispose()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun animatedImagePainter_rendersWebpDisposeToBackgroundFramesAccurately() = runTest {
        val source =
            assertNotNull(SkikoCodecFrameSource.fromBytes(buildSkipRequiredFrameWebpBytes()))
        val clock = TestManualFrameClock()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob() + clock)
        val painter = AnimatedImagePainter(frameSource = source, scope = scope)
        try {
            painter.onRemembered()
            testScheduler.runCurrent()
            clock.sendFrame()
            testScheduler.runCurrent()
            assertPixelArraysEqual(
                quadrantCanvas(COLOR_RED, COLOR_RED, COLOR_RED, COLOR_RED),
                readRenderedPainterPixels(painter),
            )
            clock.advanceByMillis(50L)
            testScheduler.runCurrent()
            assertEquals(1, painter.currentFrameIndex)
            assertPixelArraysEqual(
                quadrantCanvas(COLOR_GREEN, COLOR_RED, COLOR_RED, COLOR_RED),
                readRenderedPainterPixels(painter),
            )
            clock.advanceByMillis(50L)
            testScheduler.runCurrent()
            assertEquals(2, painter.currentFrameIndex)
            assertPixelArraysEqual(
                quadrantCanvas(COLOR_BLUE, COLOR_RED, COLOR_RED, COLOR_RED),
                readRenderedPainterPixels(painter),
            )
        } finally {
            painter.onForgotten()
            scope.coroutineContext[Job]?.cancel()
        }
    }

    private class TestManualFrameClock : MonotonicFrameClock {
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

    private fun readRenderedPainterPixels(painter: AnimatedImagePainter): IntArray {
        val target = Bitmap()
        target.allocPixels(ImageInfo.makeN32Premul(4, 4))
        return try {
            SkiaCanvas(target).use { skiaCanvas ->
                val composeCanvas: Canvas = skiaCanvas.asComposeCanvas()
                CanvasDrawScope().draw(
                    density = Density(1f),
                    layoutDirection = LayoutDirection.Ltr,
                    canvas = composeCanvas,
                    size = Size(4f, 4f),
                ) {
                    with(painter) { draw(size = size) }
                }
            }
            target.setImmutable()
            IntArray(16).also { target.asComposeImageBitmap().readPixels(it) }
        } finally {
            closeSkiaManagedSafely(target)
        }
    }

    private fun assertFrameSequence(
        source: AnimatedImageFrameSource,
        expectedFrames: List<IntArray>,
    ) {
        for (expected in expectedFrames) {
            source.advance()
            val bmp = assertNotNull(source.decodeCurrentFrameBitmap())
            assertExactReadPixels(bmp, expected)
        }
    }

    private fun verifySkiaMetadata(bytes: ByteArray, block: (Array<AnimationFrameInfo>) -> Unit) {
        Data.makeFromBytes(bytes).use { data ->
            Codec.makeFromData(data).use { codec -> block(codec.framesInfo) }
        }
    }

    private fun buildRestorePreviousFourFrameGifBytes(): ByteArray =
        SkikoTestAnimationBuilder.buildGif4x4(
            listOf(
                SkikoTestAnimationBuilder.gifFrame(RECT_FULL, disposal = 1, colorIndex = 1),
                SkikoTestAnimationBuilder.gifFrame(RECT_TOP_LEFT, disposal = 3, colorIndex = 2),
                SkikoTestAnimationBuilder.gifFrame(RECT_BOTTOM_RIGHT, disposal = 1, colorIndex = 3),
                SkikoTestAnimationBuilder.gifFrame(RECT_TOP_RIGHT, disposal = 1, colorIndex = 2),
            )
        )

    private fun buildFullFrameRestorePrevGifBytes(): ByteArray =
        SkikoTestAnimationBuilder.buildGif4x4(
            listOf(
                SkikoTestAnimationBuilder.gifFrame(RECT_FULL, disposal = 1, colorIndex = 1),
                SkikoTestAnimationBuilder.gifFrame(RECT_TOP_LEFT, disposal = 1, colorIndex = 2),
                SkikoTestAnimationBuilder.gifFrame(RECT_FULL, disposal = 3, colorIndex = 3),
                SkikoTestAnimationBuilder.gifFrame(RECT_BOTTOM_RIGHT, disposal = 1, colorIndex = 2),
            )
        )

    private fun buildSkipRequiredFrameWebpBytes(): ByteArray =
        SkikoTestAnimationBuilder.buildWebp4x4(
            listOf(
                SkikoTestAnimationBuilder.WebpFrameSpec(
                    RECT_FULL,
                    blendNone = true,
                    disposeBg = false,
                    color = SkikoTestAnimationBuilder.WebpColor.RED,
                ),
                SkikoTestAnimationBuilder.WebpFrameSpec(
                    RECT_TOP_LEFT,
                    blendNone = true,
                    disposeBg = true,
                    color = SkikoTestAnimationBuilder.WebpColor.GREEN,
                ),
                SkikoTestAnimationBuilder.WebpFrameSpec(
                    RECT_TOP_LEFT,
                    blendNone = true,
                    disposeBg = false,
                    color = SkikoTestAnimationBuilder.WebpColor.BLUE,
                ),
                SkikoTestAnimationBuilder.WebpFrameSpec(
                    RECT_BOTTOM_RIGHT,
                    blendNone = false,
                    disposeBg = false,
                    color = SkikoTestAnimationBuilder.WebpColor.GREEN,
                ),
            )
        )

    private fun buildAlphaIntroWebpBytes(): ByteArray =
        SkikoTestAnimationBuilder.buildWebp4x4(
            listOf(
                SkikoTestAnimationBuilder.WebpFrameSpec(
                    RECT_FULL,
                    blendNone = true,
                    disposeBg = false,
                    color = SkikoTestAnimationBuilder.WebpColor.RED,
                ),
                SkikoTestAnimationBuilder.WebpFrameSpec(
                    RECT_TOP_LEFT,
                    blendNone = true,
                    disposeBg = true,
                    color = SkikoTestAnimationBuilder.WebpColor.GREEN,
                ),
                SkikoTestAnimationBuilder.WebpFrameSpec(
                    RECT_BOTTOM_RIGHT,
                    blendNone = false,
                    disposeBg = false,
                    color = SkikoTestAnimationBuilder.WebpColor.BLUE,
                ),
            )
        )

    private fun quadrantCanvas(
        topLeft: Int,
        topRight: Int,
        bottomLeft: Int,
        bottomRight: Int,
    ): IntArray =
        IntArray(16) { idx ->
            val x = idx % 4
            val y = idx / 4
            when {
                x < 2 && y < 2 -> topLeft
                x >= 2 && y < 2 -> topRight
                x < 2 && y >= 2 -> bottomLeft
                else -> bottomRight
            }
        }

    private fun assertExactReadPixels(bitmap: ImageBitmap, expectedArgb: IntArray) {
        val actual = IntArray(bitmap.width * bitmap.height)
        bitmap.readPixels(actual)
        assertPixelArraysEqual(expectedArgb, actual)
    }

    private fun assertPixelArraysEqual(expectedArgb: IntArray, actual: IntArray) {
        assertEquals(expectedArgb.size, actual.size)
        for (i in expectedArgb.indices) {
            assertEquals(
                expectedArgb[i],
                actual[i],
                "Pixel $i mismatch: expected 0x${expectedArgb[i].toUInt().toString(16)} " +
                    "but got 0x${actual[i].toUInt().toString(16)}",
            )
        }
    }

    private companion object {
        private const val COLOR_RED = 0xFFFF0000.toInt()
        private const val COLOR_GREEN = 0xFF00FF00.toInt()
        private const val COLOR_BLUE = 0xFF0000FF.toInt()
        private const val COLOR_TRANSPARENT = 0x00000000

        private val RECT_FULL = IntRect(0, 0, 4, 4)
        private val RECT_TOP_LEFT = IntRect(0, 0, 2, 2)
        private val RECT_TOP_RIGHT = IntRect(2, 0, 4, 2)
        private val RECT_BOTTOM_RIGHT = IntRect(2, 2, 4, 4)
    }
}

private object SkikoTestAnimationBuilder {
    enum class WebpColor(val vp8lColorHex: String) {
        RED("0710fd8ffe0722a2ff0100"),
        GREEN("07d0ff88fe0722a2ff0100"),
        BLUE("0710d1fffe0722a2ff0100"),
    }

    class WebpFrameSpec(
        val rect: IntRect,
        val blendNone: Boolean,
        val disposeBg: Boolean,
        val color: WebpColor,
    )

    class GifFrameSpec(val rect: IntRect, val disposal: Int, val pixels: IntArray)

    fun gifFrame(rect: IntRect, disposal: Int, colorIndex: Int): GifFrameSpec =
        GifFrameSpec(rect, disposal, IntArray(rect.width * rect.height) { colorIndex })

    fun buildWebp4x4(frames: List<WebpFrameSpec>): ByteArray {
        val body = ByteArrayOutputStream()
        body.write("VP8X".encodeToByteArray())
        writeInt32Le(body, 10)
        writeInt32Le(body, 0x12)
        writeInt24Le(body, 3)
        writeInt24Le(body, 3)

        body.write("ANIM".encodeToByteArray())
        writeInt32Le(body, 6)
        writeInt32Le(body, 0)
        writeInt16Le(body, 0)

        for (frame in frames) {
            val vp8lPayload =
                buildSolidVp8lPayload(frame.rect.width, frame.rect.height, frame.color)
            val anmfSize = 16 + 8 + vp8lPayload.size
            body.write("ANMF".encodeToByteArray())
            writeInt32Le(body, anmfSize)
            writeInt24Le(body, frame.rect.left / 2)
            writeInt24Le(body, frame.rect.top / 2)
            writeInt24Le(body, frame.rect.width - 1)
            writeInt24Le(body, frame.rect.height - 1)
            writeInt24Le(body, 50)
            val flags = (if (frame.disposeBg) 1 else 0) or (if (frame.blendNone) 2 else 0)
            body.write(flags)
            body.write("VP8L".encodeToByteArray())
            writeInt32Le(body, vp8lPayload.size)
            body.write(vp8lPayload)
            if ((anmfSize and 1) != 0) {
                body.write(0)
            }
        }

        val bodyBytes = body.toByteArray()
        val out = ByteArrayOutputStream(12 + bodyBytes.size)
        out.write("RIFF".encodeToByteArray())
        writeInt32Le(out, 4 + bodyBytes.size)
        out.write("WEBP".encodeToByteArray())
        out.write(bodyBytes)
        return out.toByteArray()
    }

    fun buildGif4x4(frames: List<GifFrameSpec>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("GIF89a".encodeToByteArray())
        writeInt16Le(out, 4)
        writeInt16Le(out, 4)
        out.write(0x91)
        out.write(0)
        out.write(0)
        out.write(
            byteArrayOf(0, 0, 0, 0xFF.toByte(), 0, 0, 0, 0xFF.toByte(), 0, 0, 0, 0xFF.toByte())
        )
        out.write(0x21)
        out.write(0xFF)
        out.write(11)
        out.write("NETSCAPE2.0".encodeToByteArray())
        out.write(byteArrayOf(3, 1, 0, 0, 0))

        for (frame in frames) {
            out.write(byteArrayOf(0x21, 0xF9.toByte(), 4))
            out.write(frame.disposal shl 2)
            writeInt16Le(out, 5)
            out.write(0)
            out.write(0)
            out.write(0x2C)
            writeInt16Le(out, frame.rect.left)
            writeInt16Le(out, frame.rect.top)
            writeInt16Le(out, frame.rect.width)
            writeInt16Le(out, frame.rect.height)
            out.write(0)
            writeGifLzwMin2(out, frame.pixels)
        }
        out.write(0x3B)
        return out.toByteArray()
    }

    private fun buildSolidVp8lPayload(width: Int, height: Int, color: WebpColor): ByteArray {
        val header =
            0x2FL or
                (((width - 1).toLong() and 0x3FFFL) shl 8) or
                (((height - 1).toLong() and 0x3FFFL) shl 22)
        val colorBytes = color.vp8lColorHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val payload = ByteArray(5 + colorBytes.size)
        for (i in 0 until 5) {
            payload[i] = ((header ushr (i * 8)) and 0xFFL).toByte()
        }
        colorBytes.copyInto(payload, destinationOffset = 5)
        return payload
    }

    private fun writeGifLzwMin2(out: ByteArrayOutputStream, pixels: IntArray) {
        val bits = ArrayList<Int>(pixels.size * 6)
        fun emit3Bits(value: Int) {
            for (bit in 0 until 3) {
                bits.add((value ushr bit) and 1)
            }
        }
        emit3Bits(4)
        var emittedSinceClear = 0
        for (px in pixels) {
            emit3Bits(px and 0x3)
            emittedSinceClear++
            if (emittedSinceClear == 2) {
                emit3Bits(4)
                emittedSinceClear = 0
            }
        }
        emit3Bits(5)

        val bytes = ByteArray((bits.size + 7) / 8)
        for (i in bits.indices) {
            if (bits[i] != 0) {
                bytes[i / 8] = (bytes[i / 8].toInt() or (1 shl (i % 8))).toByte()
            }
        }
        out.write(2)
        out.write(bytes.size)
        out.write(bytes)
        out.write(0)
    }

    private fun writeInt16Le(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
    }

    private fun writeInt24Le(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
    }

    private fun writeInt32Le(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }
}
