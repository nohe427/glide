@file:OptIn(ExperimentalForeignApi::class)

package com.bumptech.glide.core.load.resource.bitmap

import com.bumptech.glide.core.ApplePlatformImage
import com.bumptech.glide.core.ApplePlatformImageResource
import com.bumptech.glide.core.gifdecoder.AppleGifImageAdapter
import com.bumptech.glide.core.gifdecoder.GifFrameBuffer
import com.bumptech.glide.core.load.CoreEncodeStrategy
import com.bumptech.glide.core.load.CoreImageType
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.request.target.CoreTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import okio.Buffer
import okio.Sink
import okio.Timeout
import okio.buffer

class ApplePlatformImageEncoderTest {
    private val encoder = ApplePlatformImageEncoder()
    private val headerParser = CoreDefaultImageHeaderParser()

    @Test
    fun encodeStrategyIsTransformed() {
        assertEquals(CoreEncodeStrategy.TRANSFORMED, encoder.getEncodeStrategy(CoreOptions()))
    }

    @Test
    fun encodesAlphaAsPngAndRoundTripsThroughImageIoDecoder() {
        val alphaFrame =
            GifFrameBuffer(
                width = DIM,
                height = DIM,
                pixels = IntArray(DIM * DIM) { ALPHA_RED },
                hasAlpha = true,
            )
        val alphaRes = AppleGifImageAdapter.toResource(alphaFrame)
        val alphaTracker = TrackingBufferSink()
        val alphaBufferedSink = alphaTracker.buffer()
        assertTrue(encoder.encode(alphaRes, alphaBufferedSink, CoreOptions()))
        alphaBufferedSink.flush()
        assertFalse(alphaTracker.closed)
        val alphaBytes = alphaTracker.buffer.readByteArray()
        assertEquals(CoreImageType.PNG_A, headerParser.getType(alphaBytes))
        val decodedAlpha =
            assertNotNull(
                AppleImageIoDecoder.decodeBytes(
                    alphaBytes,
                    CoreTarget.SIZE_ORIGINAL,
                    CoreTarget.SIZE_ORIGINAL,
                )
            )
        assertEquals(DIM, decodedAlpha.get().width)
        assertEquals(DIM, decodedAlpha.get().height)
        decodedAlpha.recycle()
        alphaRes.recycle()
    }

    @Test
    fun encodesOpaqueAsJpegAndHonorsFormatAndQualityOptions() {
        val opaqueFrame =
            GifFrameBuffer(
                width = GRADIENT_DIM,
                height = GRADIENT_DIM,
                pixels = gradientPixels(GRADIENT_DIM),
                hasAlpha = false,
            )
        val opaqueRes = AppleGifImageAdapter.toResource(opaqueFrame)
        val jpegBuffer = Buffer()
        assertTrue(encoder.encode(opaqueRes, jpegBuffer, CoreOptions()))
        assertEquals(CoreImageType.JPEG, headerParser.getType(jpegBuffer.readByteArray()))

        val highOpts =
            CoreOptions()
                .set(ApplePlatformImageEncoder.COMPRESSION_FORMAT, "jpeg")
                .set(ApplePlatformImageEncoder.COMPRESSION_QUALITY, HIGH_QUALITY)
        val highBuf = Buffer()
        assertTrue(encoder.encode(opaqueRes, highBuf, highOpts))

        val lowOpts =
            CoreOptions()
                .set(ApplePlatformImageEncoder.COMPRESSION_FORMAT, "jpeg")
                .set(ApplePlatformImageEncoder.COMPRESSION_QUALITY, LOW_QUALITY)
        val lowBuf = Buffer()
        assertTrue(encoder.encode(opaqueRes, lowBuf, lowOpts))
        assertTrue(lowBuf.size < highBuf.size)

        val pngOpts = CoreOptions().set(ApplePlatformImageEncoder.COMPRESSION_FORMAT, "png")
        val forcedPngBuf = Buffer()
        assertTrue(encoder.encode(opaqueRes, forcedPngBuf, pngOpts))
        val forcedType = headerParser.getType(forcedPngBuf.readByteArray())
        assertTrue(forcedType == CoreImageType.PNG || forcedType == CoreImageType.PNG_A)

        val unknownOpts =
            CoreOptions().set(ApplePlatformImageEncoder.COMPRESSION_FORMAT, "nonexistent-format")
        val unknownTracker = TrackingBufferSink()
        val unknownBufferedSink = unknownTracker.buffer()
        assertFalse(encoder.encode(opaqueRes, unknownBufferedSink, unknownOpts))
        unknownBufferedSink.flush()
        assertFalse(unknownTracker.closed)
        assertEquals(0L, unknownTracker.buffer.size)
        opaqueRes.recycle()
    }

    @Test
    fun rejectsRecycledImagesSafelyWithoutClosingSink() {
        val frame =
            GifFrameBuffer(
                width = DIM,
                height = DIM,
                pixels = IntArray(DIM * DIM) { OPAQUE_BLUE },
                hasAlpha = false,
            )
        val cgImage = AppleGifImageAdapter.toCGImage(frame)
        val image = ApplePlatformImage(cgImage)
        image.recycle()

        val tracker = TrackingBufferSink()
        val bufferedSink = tracker.buffer()
        assertFalse(encoder.encode(ApplePlatformImageResource(image), bufferedSink, CoreOptions()))
        bufferedSink.flush()
        assertFalse(tracker.closed)
        assertEquals(0L, tracker.buffer.size)
    }

    private class TrackingBufferSink : Sink {
        val buffer = Buffer()
        var closed = false

        override fun write(source: Buffer, byteCount: Long) {
            buffer.write(source, byteCount)
        }

        override fun flush() {
            buffer.flush()
        }

        override fun timeout(): Timeout = buffer.timeout()

        override fun close() {
            closed = true
            buffer.close()
        }
    }

    private fun gradientPixels(dim: Int): IntArray =
        IntArray(dim * dim) { index ->
            val x = index % dim
            val y = index / dim
            (OPAQUE_ALPHA shl SHIFT_24) or ((x * STEP) shl SHIFT_16) or (y * STEP)
        }

    private companion object {
        private const val DIM = 8
        private const val GRADIENT_DIM = 32
        private const val ALPHA_RED = 0x80FF0000.toInt()
        private const val OPAQUE_BLUE = 0xFF0044EE.toInt()
        private const val OPAQUE_ALPHA = 0xFF
        private const val SHIFT_24 = 24
        private const val SHIFT_16 = 16
        private const val STEP = 7
        private const val HIGH_QUALITY = 95
        private const val LOW_QUALITY = 10
    }
}
