package com.bumptech.glide.core.gifdecoder

import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.loadGifFixture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okio.Buffer
import okio.BufferedSource
import okio.IOException
import okio.Source
import okio.Timeout
import okio.buffer

@Suppress("TooManyFunctions")
public class CoreGifDecoderTest {
    @Test
    public fun correctPixelsDecodedFromWhiteBlackRow() {
        val data = loadGifFixture("white_black_row.gif")
        val header = CoreGifHeaderParser().setData(data).parseHeader()
        val decoder = CoreGifDecoder(header, data)
        decoder.advance()
        val frame = decoder.getNextFrame()
        assertNotNull(frame)
        assertEquals(CoreGifDecoder.STATUS_OK, decoder.status)
        assertEquals(frame.getPixel(0, 0), frame.getPixel(2, 0))
        assertEquals(frame.getPixel(1, 0), frame.getPixel(3, 0))
    }

    @Test
    public fun canDecodeFramesFromPartialGifDecodeFixture() {
        val data = loadGifFixture("partial_gif_decode.gif")
        val header = CoreGifHeaderParser().setData(data).parseHeader()
        val decoder = CoreGifDecoder()
        decoder.setData(header, data)
        decoder.advance()
        val frame = decoder.getNextFrame()
        assertNotNull(frame)
        assertEquals(CoreGifDecoder.STATUS_OK, decoder.status)
    }

    @Test
    public fun allElevenRealGifFixturesParseAndDecodeFirstFrame() {
        val fixtures =
            listOf(
                "gif_netscape_iteration_0.gif",
                "gif_netscape_iteration_1.gif",
                "gif_netscape_iteration_255.gif",
                "gif_netscape_iteration_256.gif",
                "gif_netscape_iteration_65535.gif",
                "gif_without_graphical_control_extension.gif",
                "gif_without_netscape_iteration.gif",
                "partial_gif_decode.gif",
                "transparent_disposal_background.gif",
                "transparent_disposal_none.gif",
                "white_black_row.gif",
            )
        val pool = CoreLruArrayPool()
        for (fixture in fixtures) {
            val data = loadGifFixture(fixture)
            val decoder = CoreGifDecoder(pool)
            assertEquals(CoreGifDecoder.STATUS_OK, decoder.read(data), "read() failed for $fixture")
            assertTrue(decoder.frameCount >= 1, "Expected >=1 frame for $fixture")
            assertTrue(decoder.width > 0 && decoder.height > 0, "Invalid dims for $fixture")
            decoder.advance()
            val frame = decoder.getNextFrame()
            assertNotNull(frame, "Expected non-null first frame for $fixture")
            assertEquals(decoder.width, frame.width)
            assertEquals(decoder.height, frame.height)
            assertEquals(decoder.width * decoder.height, frame.pixels.size)
            assertTrue(decoder.getByteSize() > 0)
            decoder.clear()
        }
    }

    @Test
    public fun frameIndexAndIterationCountSemanticsMatchStandardGifDecoder() {
        val gifHeader = CoreGifHeader().apply { frameCount = 4 }
        val decoder = CoreGifDecoder()
        decoder.setData(gifHeader, ByteArray(0))
        assertEquals(-1, decoder.currentFrameIndex)
        assertEquals(0, decoder.getNextDelay())
        assertEquals(-1, decoder.getDelay(-1))
        assertEquals(-1, decoder.getDelay(4))

        decoder.advance()
        assertEquals(0, decoder.currentFrameIndex)
        decoder.advance()
        assertEquals(1, decoder.currentFrameIndex)

        decoder.resetFrameIndex()
        assertEquals(-1, decoder.currentFrameIndex)

        // Setting data resets frame pointer.
        decoder.advance()
        decoder.advance()
        decoder.setData(gifHeader, ByteArray(0))
        assertEquals(-1, decoder.currentFrameIndex)

        // Wraps back to zero.
        val twoFrameHeader = CoreGifHeader().apply { frameCount = 2 }
        decoder.setData(twoFrameHeader, ByteArray(0))
        decoder.advance()
        decoder.advance()
        decoder.advance()
        assertEquals(0, decoder.currentFrameIndex)

        // Iteration count cases.
        val noNetscape =
            CoreGifHeader().apply { loopCount = CoreGifHeader.NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST }
        decoder.setData(noNetscape, ByteArray(0))
        assertEquals(1, decoder.getTotalIterationCount())
        assertEquals(
            CoreGifHeader.NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST,
            decoder.getNetscapeLoopCount(),
        )

        val forever =
            CoreGifHeader().apply { loopCount = CoreGifHeader.NETSCAPE_LOOP_COUNT_FOREVER }
        decoder.setData(forever, ByteArray(0))
        assertEquals(CoreGifDecoder.TOTAL_ITERATION_COUNT_FOREVER, decoder.getTotalIterationCount())
        assertEquals(CoreGifHeader.NETSCAPE_LOOP_COUNT_FOREVER, decoder.getNetscapeLoopCount())

        val once = CoreGifHeader().apply { loopCount = 1 }
        decoder.setData(once, ByteArray(0))
        assertEquals(2, decoder.getTotalIterationCount())
        assertEquals(1, decoder.getNetscapeLoopCount())
    }

    @Test
    public fun firstFrameClearsBeforeDrawingWhenLastFrameIsDisposalBackground() {
        val data = loadGifFixture("transparent_disposal_background.gif")
        val header = CoreGifHeaderParser().setData(data).parseHeader()
        val decoder = CoreGifDecoder(header, data)

        decoder.advance()
        val firstFrame = decoder.getNextFrame()
        assertNotNull(firstFrame)
        assertTrue(firstFrame.hasAlpha)

        decoder.advance()
        assertNotNull(decoder.getNextFrame())

        decoder.advance()
        val firstFrameTwice = decoder.getNextFrame()
        assertNotNull(firstFrameTwice)
        assertEquals(firstFrame, firstFrameTwice)
    }

    @Test
    public fun firstFrameClearsBeforeDrawingWhenLastFrameIsDisposalNone() {
        val data = loadGifFixture("transparent_disposal_none.gif")
        val header = CoreGifHeaderParser().setData(data).parseHeader()
        val decoder = CoreGifDecoder(header, data)

        decoder.advance()
        val firstFrame = decoder.getNextFrame()
        assertNotNull(firstFrame)

        decoder.advance()
        assertNotNull(decoder.getNextFrame())

        decoder.advance()
        val firstFrameTwice = decoder.getNextFrame()
        assertNotNull(firstFrameTwice)
        assertEquals(firstFrame, firstFrameTwice)
    }

    @Test
    public fun disposalPreviousRestoresPreviousCanvasPixelsUsingIntArrayScratch() {
        val red = 0xFFFF0000.toInt()
        val green = 0xFF00FF00.toInt()
        val blue = 0xFF0000FF.toInt()
        val black = 0xFF000000.toInt()

        val buf = Buffer()
        // 4x4 canvas with 4-color GCT: 0=red, 1=green, 2=blue, 3=black.
        GifBytesTestUtil.writeHeaderAndLsd(buf, 4, 4, hasGct = true, gctSizeExponent = 1)
        GifBytesTestUtil.writeRgbColorTable(buf, intArrayOf(red, green, blue, black))

        // Frame 0: full 4x4 RED, DISPOSAL_NONE (snapshot saved for future DISPOSAL_PREVIOUS).
        GifBytesTestUtil.writeGraphicsControlExtension(
            buf,
            delayTime = 10,
            disposalMethod = CoreGifFrame.DISPOSAL_NONE,
        )
        GifBytesTestUtil.writeImageDescriptor(buf, 0, 0, 4, 4, hasLct = false, numColors = 0)
        GifBytesTestUtil.writeLzwImageData(buf, minCodeSize = 2, ByteArray(16) { 0 })

        // Frame 1: 2x2 center (1,1..2,2) BLUE, DISPOSAL_PREVIOUS.
        GifBytesTestUtil.writeGraphicsControlExtension(
            buf,
            delayTime = 10,
            disposalMethod = CoreGifFrame.DISPOSAL_PREVIOUS,
        )
        GifBytesTestUtil.writeImageDescriptor(buf, 1, 1, 2, 2, hasLct = false, numColors = 0)
        GifBytesTestUtil.writeLzwImageData(buf, minCodeSize = 2, ByteArray(4) { 2 })

        // Frame 2: 1x1 top-left (0,0) GREEN, DISPOSAL_NONE.
        // Center (1,1..2,2) must have reverted from BLUE back to RED!
        GifBytesTestUtil.writeGraphicsControlExtension(
            buf,
            delayTime = 10,
            disposalMethod = CoreGifFrame.DISPOSAL_NONE,
        )
        GifBytesTestUtil.writeImageDescriptor(buf, 0, 0, 1, 1, hasLct = false, numColors = 0)
        GifBytesTestUtil.writeLzwImageData(buf, minCodeSize = 2, byteArrayOf(1))

        GifBytesTestUtil.writeTrailer(buf)
        val gifBytes = buf.readByteArray()

        val decoder = CoreGifDecoder()
        assertEquals(CoreGifDecoder.STATUS_OK, decoder.read(gifBytes))
        assertEquals(3, decoder.frameCount)

        // Frame 0: all red
        decoder.advance()
        val f0 = assertNotNull(decoder.getNextFrame())
        for (y in 0 until 4) {
            for (x in 0 until 4) {
                assertEquals(red, f0.getPixel(x, y))
            }
        }

        // Frame 1: red border, blue center
        decoder.advance()
        val f1 = assertNotNull(decoder.getNextFrame())
        assertEquals(red, f1.getPixel(0, 0))
        assertEquals(blue, f1.getPixel(1, 1))
        assertEquals(blue, f1.getPixel(2, 2))
        assertEquals(red, f1.getPixel(3, 3))

        // Frame 2: green at (0,0), restored red everywhere else (including center!)
        decoder.advance()
        val f2 = assertNotNull(decoder.getNextFrame())
        assertEquals(green, f2.getPixel(0, 0))
        assertEquals(red, f2.getPixel(1, 1))
        assertEquals(red, f2.getPixel(2, 2))
        assertEquals(red, f2.getPixel(3, 3))

        // Verify earlier snapshots were not mutated by subsequent frames.
        assertEquals(blue, f1.getPixel(1, 1))
        assertEquals(red, f0.getPixel(0, 0))
    }

    @Test
    public fun decodesInterlacedAndDownsampledGifFrames() {
        val red = 0xFFFF0000.toInt()
        val green = 0xFF00FF00.toInt()
        val blue = 0xFF0000FF.toInt()
        val white = 0xFFFFFFFF.toInt()

        // Build an 8x8 interlaced GIF where rows 0..7 have deterministic colors.
        // GIF interlace pass order for height=8: row 0 (pass 1), row 4 (pass 2),
        // rows 2, 6 (pass 3), rows 1, 3, 5, 7 (pass 4).
        val passRows = intArrayOf(0, 4, 2, 6, 1, 3, 5, 7)
        val expectedColorByRow = intArrayOf(0, 1, 2, 3, 1, 2, 3, 0)
        val interlacedPixels = ByteArray(8 * 8)
        for (passIndex in passRows.indices) {
            val colorIdx = expectedColorByRow[passRows[passIndex]].toByte()
            for (x in 0 until 8) {
                interlacedPixels[passIndex * 8 + x] = colorIdx
            }
        }

        val palette = intArrayOf(red, green, blue, white)
        val buf = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(buf, 8, 8, hasGct = true, gctSizeExponent = 1)
        GifBytesTestUtil.writeRgbColorTable(buf, palette)
        GifBytesTestUtil.writeImageDescriptor(
            buf,
            0,
            0,
            8,
            8,
            hasLct = false,
            numColors = 0,
            interlace = true,
        )
        GifBytesTestUtil.writeLzwImageData(buf, minCodeSize = 2, interlacedPixels)
        GifBytesTestUtil.writeTrailer(buf)
        val bytes = buf.readByteArray()

        val header = CoreGifHeaderParser().setData(bytes).parseHeader()
        assertTrue(header.frames[0].interlace)

        val decoder = CoreGifDecoder(header, bytes, sampleSize = 1)
        decoder.advance()
        val fullFrame = assertNotNull(decoder.getNextFrame())
        assertEquals(8, fullFrame.width)
        assertEquals(8, fullFrame.height)
        for (y in 0 until 8) {
            val expected = palette[expectedColorByRow[y]]
            for (x in 0 until 8) {
                assertEquals(expected, fullFrame.getPixel(x, y), "Mismatch at ($x, $y)")
            }
        }

        // Downsample by sampleSize=3 -> highestOneBit(3)=2 -> 4x4 output.
        val downsampledDecoder = CoreGifDecoder(header, bytes, sampleSize = 3)
        downsampledDecoder.advance()
        val halfFrame = assertNotNull(downsampledDecoder.getNextFrame())
        assertEquals(4, halfFrame.width)
        assertEquals(4, halfFrame.height)

        assertFailsWith<IllegalArgumentException> { CoreGifDecoder(header, bytes, sampleSize = 0) }
    }

    @Test
    public fun readBufferedSourceAndErrorHandlingWork() {
        val data = loadGifFixture("white_black_row.gif")
        val decoder = CoreGifDecoder()
        assertEquals(CoreGifDecoder.STATUS_OK, decoder.read(Buffer().write(data), data.size))
        decoder.advance()
        assertNotNull(decoder.getNextFrame())

        assertEquals(CoreGifDecoder.STATUS_OPEN_ERROR, decoder.read(null as ByteArray?))
        assertEquals(CoreGifDecoder.STATUS_OPEN_ERROR, decoder.read(null as Buffer?))
        assertNull(decoder.getNextFrame())
        assertEquals(CoreGifDecoder.STATUS_OPEN_ERROR, decoder.status)

        val invalidDecoder = CoreGifDecoder()
        assertEquals(
            CoreGifDecoder.STATUS_FORMAT_ERROR,
            invalidDecoder.read("not a gif".encodeToByteArray()),
        )
        assertNull(invalidDecoder.getNextFrame())
    }

    @Test
    public fun readPreservesFormatErrorForOverBudgetGif() {
        val overBudgetGif = buildMinimalTestGif(width = 4096, height = 4096)
        assertEquals(
            CoreGifDecoder.STATUS_OK,
            CoreGifHeaderParser().setData(overBudgetGif).parseHeader().status,
        )

        val pool = CoreLruArrayPool()
        val byteDecoder = CoreGifDecoder(pool)
        assertEquals(CoreGifDecoder.STATUS_FORMAT_ERROR, byteDecoder.read(overBudgetGif))
        assertEquals(CoreGifDecoder.STATUS_FORMAT_ERROR, byteDecoder.status)
        assertEquals(0, pool.currentSize)
        byteDecoder.advance()
        assertNull(byteDecoder.getNextFrame())
        assertEquals(CoreGifDecoder.STATUS_FORMAT_ERROR, byteDecoder.status)

        val overBudgetPreviousGif =
            buildMinimalTestGif(
                width = 3500,
                height = 3500,
                disposalMethod = CoreGifFrame.DISPOSAL_PREVIOUS,
            )
        assertEquals(
            CoreGifDecoder.STATUS_OK,
            CoreGifHeaderParser().setData(overBudgetPreviousGif).parseHeader().status,
        )
        val sourceDecoder = CoreGifDecoder(pool)
        assertEquals(
            CoreGifDecoder.STATUS_FORMAT_ERROR,
            sourceDecoder.read(Buffer().write(overBudgetPreviousGif), overBudgetPreviousGif.size),
        )
        assertEquals(CoreGifDecoder.STATUS_FORMAT_ERROR, sourceDecoder.status)
        sourceDecoder.advance()
        assertNull(sourceDecoder.getNextFrame())
        assertEquals(CoreGifDecoder.STATUS_FORMAT_ERROR, sourceDecoder.status)
    }

    @Test
    public fun failedReadReleasesPriorScratchBuffersOnReuse() {
        val validGif = buildTwoFramePreviousDisposalTestGif()
        val overBudgetGif = buildMinimalTestGif(width = 4096, height = 4096)
        val pool = CoreLruArrayPool()
        val decoder = CoreGifDecoder(pool)

        // Decode frame 0 so mainPixels, mainScratch, and previousScratch are all active.
        assertEquals(CoreGifDecoder.STATUS_OK, decoder.read(validGif))
        decoder.advance()
        assertNotNull(decoder.getNextFrame())
        assertEquals(0, pool.currentSize)

        // Over-budget read() releases prior scratch buffers and preserves STATUS_FORMAT_ERROR.
        assertEquals(CoreGifDecoder.STATUS_FORMAT_ERROR, decoder.read(overBudgetGif))
        assertEquals(CoreGifDecoder.STATUS_FORMAT_ERROR, decoder.status)
        assertEquals(16 + 16 * 4 + 16 * 4, pool.currentSize)
        assertEquals(overBudgetGif.size, decoder.getByteSize())
        assertEquals(-1, decoder.currentFrameIndex)

        // Corrupt read() releases prior scratch buffers and clears stale rawData.
        assertEquals(CoreGifDecoder.STATUS_OK, decoder.read(validGif))
        decoder.advance()
        assertNotNull(decoder.getNextFrame())
        pool.clearMemory()
        assertEquals(CoreGifDecoder.STATUS_FORMAT_ERROR, decoder.read("bad".encodeToByteArray()))
        assertEquals(CoreGifDecoder.STATUS_FORMAT_ERROR, decoder.status)
        assertEquals(16 + 16 * 4 + 16 * 4, pool.currentSize)
        assertEquals(0, decoder.getByteSize())
        assertEquals(-1, decoder.currentFrameIndex)

        // Null byte[] and failing BufferedSource read() release prior buffers and clear state.
        assertEquals(CoreGifDecoder.STATUS_OK, decoder.read(validGif))
        decoder.advance()
        assertNotNull(decoder.getNextFrame())
        pool.clearMemory()
        assertEquals(CoreGifDecoder.STATUS_OPEN_ERROR, decoder.read(null as ByteArray?))
        assertEquals(16 + 16 * 4 + 16 * 4, pool.currentSize)
        assertEquals(0, decoder.getByteSize())
        assertEquals(0, decoder.width)
        assertEquals(0, decoder.height)
        assertEquals(0, decoder.frameCount)

        assertEquals(CoreGifDecoder.STATUS_OK, decoder.read(validGif))
        decoder.advance()
        assertNotNull(decoder.getNextFrame())
        pool.clearMemory()
        assertEquals(CoreGifDecoder.STATUS_OPEN_ERROR, decoder.read(failingBufferedSource(), 0))
        assertEquals(CoreGifDecoder.STATUS_OPEN_ERROR, decoder.status)
        assertEquals(16 + 16 * 4 + 16 * 4, pool.currentSize)
        assertEquals(0, decoder.getByteSize())
        assertNull(decoder.getNextFrame())
        assertEquals(CoreGifDecoder.STATUS_OPEN_ERROR, decoder.status)

        // Decoder remains reusable after failures.
        assertEquals(CoreGifDecoder.STATUS_OK, decoder.read(validGif))
        decoder.advance()
        assertNotNull(decoder.getNextFrame())
        assertEquals(CoreGifDecoder.STATUS_OK, decoder.status)
    }

    @Test
    public fun getNextFramePreservesStatusOpenError() {
        val nullByteDecoder = CoreGifDecoder()
        assertEquals(CoreGifDecoder.STATUS_OPEN_ERROR, nullByteDecoder.read(null as ByteArray?))
        nullByteDecoder.advance()
        assertNull(nullByteDecoder.getNextFrame())
        assertEquals(CoreGifDecoder.STATUS_OPEN_ERROR, nullByteDecoder.status)
        assertNull(nullByteDecoder.getNextFrame())
        assertEquals(CoreGifDecoder.STATUS_OPEN_ERROR, nullByteDecoder.status)

        val nullSourceDecoder = CoreGifDecoder()
        assertEquals(
            CoreGifDecoder.STATUS_OPEN_ERROR,
            nullSourceDecoder.read(null as BufferedSource?),
        )
        assertNull(nullSourceDecoder.getNextFrame())
        assertEquals(CoreGifDecoder.STATUS_OPEN_ERROR, nullSourceDecoder.status)

        val ioErrorDecoder = CoreGifDecoder()
        assertEquals(
            CoreGifDecoder.STATUS_OPEN_ERROR,
            ioErrorDecoder.read(failingBufferedSource(), 0),
        )
        assertNull(ioErrorDecoder.getNextFrame())
        assertEquals(CoreGifDecoder.STATUS_OPEN_ERROR, ioErrorDecoder.status)

        val openErrorHeader =
            CoreGifHeader().apply {
                status = CoreGifDecoder.STATUS_OPEN_ERROR
                width = 2
                height = 2
                frameCount = 1
                frames.add(
                    CoreGifFrame().apply {
                        iw = 2
                        ih = 2
                    }
                )
            }
        val headerDecoder = CoreGifDecoder(openErrorHeader, ByteArray(4))
        assertEquals(CoreGifDecoder.STATUS_OPEN_ERROR, headerDecoder.status)
        headerDecoder.advance()
        assertNull(headerDecoder.getNextFrame())
        assertEquals(CoreGifDecoder.STATUS_OPEN_ERROR, headerDecoder.status)

        val noAdvanceDecoder = CoreGifDecoder()
        assertEquals(
            CoreGifDecoder.STATUS_OK,
            noAdvanceDecoder.read(loadGifFixture("white_black_row.gif")),
        )
        assertNull(noAdvanceDecoder.getNextFrame())
        assertEquals(CoreGifDecoder.STATUS_FORMAT_ERROR, noAdvanceDecoder.status)
    }

    private fun buildMinimalTestGif(
        width: Int,
        height: Int,
        disposalMethod: Int? = null,
    ): ByteArray {
        val buf = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(buf, width, height, hasGct = true, gctSizeExponent = 0)
        GifBytesTestUtil.writeColorTable(buf, 2)
        if (disposalMethod != null) {
            GifBytesTestUtil.writeGraphicsControlExtension(
                buf,
                delayTime = 10,
                disposalMethod = disposalMethod,
            )
        }
        GifBytesTestUtil.writeImageDescriptor(
            buf,
            0,
            0,
            width,
            height,
            hasLct = false,
            numColors = 0,
        )
        GifBytesTestUtil.writeFakeImageData(buf, lzwMinCodeSize = 2)
        GifBytesTestUtil.writeTrailer(buf)
        return buf.readByteArray()
    }

    private fun buildTwoFramePreviousDisposalTestGif(): ByteArray {
        val buf = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(buf, 4, 4, hasGct = true, gctSizeExponent = 0)
        GifBytesTestUtil.writeColorTable(buf, 2)
        GifBytesTestUtil.writeGraphicsControlExtension(
            buf,
            delayTime = 10,
            disposalMethod = CoreGifFrame.DISPOSAL_NONE,
        )
        GifBytesTestUtil.writeImageDescriptor(buf, 0, 0, 4, 4, hasLct = false, numColors = 0)
        GifBytesTestUtil.writeLzwImageData(buf, minCodeSize = 2, ByteArray(16))
        GifBytesTestUtil.writeGraphicsControlExtension(
            buf,
            delayTime = 10,
            disposalMethod = CoreGifFrame.DISPOSAL_PREVIOUS,
        )
        GifBytesTestUtil.writeImageDescriptor(buf, 0, 0, 4, 4, hasLct = false, numColors = 0)
        GifBytesTestUtil.writeLzwImageData(buf, minCodeSize = 2, ByteArray(16) { 1 })
        GifBytesTestUtil.writeTrailer(buf)
        return buf.readByteArray()
    }

    private fun failingBufferedSource(): BufferedSource =
        object : Source {
                override fun read(sink: Buffer, byteCount: Long): Long =
                    throw IOException("Simulated stream read failure")

                override fun timeout(): Timeout = Timeout.NONE

                override fun close() = Unit
            }
            .buffer()
}
