package com.bumptech.glide.core.gifdecoder

import com.bumptech.glide.core.loadGifFixture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okio.Buffer

@Suppress("TooManyFunctions")
public class CoreGifHeaderParserTest {
    @Test
    public fun returnsHeaderWithFormatErrorIfDoesNotStartWithGifHeader() {
        val parser = CoreGifHeaderParser()
        parser.setData("wrong_header".encodeToByteArray())
        val result = parser.parseHeader()
        assertEquals(CoreGifDecoder.STATUS_FORMAT_ERROR, result.status)
    }

    @Test
    public fun canReadValidHeaderAndLsd() {
        val width = 10
        val height = 20
        val buffer = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(
            buffer,
            width,
            height,
            hasGct = false,
            gctSizeExponent = 0,
        )
        GifBytesTestUtil.writeTrailer(buffer)

        val header = CoreGifHeaderParser().setData(buffer.readByteArray()).parseHeader()
        assertEquals(width, header.width)
        assertEquals(height, header.height)
        assertFalse(header.gctFlag)
        assertEquals(2, header.gctSize)
        assertEquals(0, header.bgIndex)
        assertEquals(0, header.pixelAspect)
    }

    @Test
    public fun canParseHeaderOfTestImageWithoutGraphicalExtension() {
        val data = loadGifFixture("gif_without_graphical_control_extension.gif")
        val header = CoreGifHeaderParser().setData(data).parseHeader()
        assertEquals(1, header.frameCount)
        assertNotNull(header.frames[0])
        assertEquals(CoreGifDecoder.STATUS_OK, header.status)
    }

    @Test
    public fun canReadAllNetscapeIterationFixtures() {
        val cases =
            listOf(
                "gif_netscape_iteration_0.gif" to CoreGifHeader.NETSCAPE_LOOP_COUNT_FOREVER,
                "gif_netscape_iteration_1.gif" to 1,
                "gif_netscape_iteration_255.gif" to 255,
                "gif_netscape_iteration_256.gif" to 256,
                "gif_netscape_iteration_65535.gif" to 65535,
                "gif_without_netscape_iteration.gif" to
                    CoreGifHeader.NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST,
            )
        val parser = CoreGifHeaderParser()
        for ((fixture, expectedLoopCount) in cases) {
            val header = parser.setData(loadGifFixture(fixture)).parseHeader()
            assertEquals(expectedLoopCount, header.loopCount, "Mismatch for $fixture")
            assertEquals(CoreGifDecoder.STATUS_OK, header.status, "Status mismatch for $fixture")
        }
    }

    @Test
    public fun canReadImageDescriptorWithoutGraphicalExtension() {
        val buffer = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(buffer, 1, 1, hasGct = false, gctSizeExponent = 0)
        GifBytesTestUtil.writeImageDescriptor(buffer, 0, 0, 1, 1, hasLct = false, numColors = 0)
        GifBytesTestUtil.writeFakeImageData(buffer, lzwMinCodeSize = 2)
        GifBytesTestUtil.writeTrailer(buffer)

        val header = CoreGifHeaderParser().setData(buffer.readByteArray()).parseHeader()
        assertEquals(1, header.width)
        assertEquals(1, header.height)
        assertEquals(1, header.frameCount)
        assertEquals(1, header.numFrames)
        assertNotNull(header.frames[0])
    }

    @Test
    public fun parsesFrameDelayAndEnforcesMinimumDelay() {
        val parser = CoreGifHeaderParser()

        val validDelay = parser.setData(writeHeaderWithGceAndFrameDelay(50)).parseHeader()
        assertEquals(500, validDelay.frames[0].delay)

        val zeroDelay = parser.setData(writeHeaderWithGceAndFrameDelay(0)).parseHeader()
        assertEquals(CoreGifHeaderParser.DEFAULT_FRAME_DELAY * 10, zeroDelay.frames[0].delay)

        val belowMinDelay =
            parser
                .setData(writeHeaderWithGceAndFrameDelay(CoreGifHeaderParser.MIN_FRAME_DELAY - 1))
                .parseHeader()
        assertEquals(CoreGifHeaderParser.DEFAULT_FRAME_DELAY * 10, belowMinDelay.frames[0].delay)

        val atMinDelay =
            parser
                .setData(writeHeaderWithGceAndFrameDelay(CoreGifHeaderParser.MIN_FRAME_DELAY))
                .parseHeader()
        assertEquals(CoreGifHeaderParser.MIN_FRAME_DELAY * 10, atMinDelay.frames[0].delay)
    }

    @Test
    public fun setsFrameLocalColorTableWhenPresentOrNullWhenAbsent() {
        val noLct = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(noLct, 1, 1, hasGct = false, gctSizeExponent = 0)
        GifBytesTestUtil.writeImageDescriptor(noLct, 0, 0, 1, 1, hasLct = false, numColors = 0)
        GifBytesTestUtil.writeFakeImageData(noLct, 2)
        GifBytesTestUtil.writeTrailer(noLct)

        val headerNoLct = CoreGifHeaderParser().setData(noLct.readByteArray()).parseHeader()
        assertNull(headerNoLct.frames[0].lct)

        val numColors = 4
        val withLct = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(withLct, 1, 1, hasGct = false, gctSizeExponent = 0)
        GifBytesTestUtil.writeImageDescriptor(
            withLct,
            0,
            0,
            1,
            1,
            hasLct = true,
            numColors = numColors,
        )
        GifBytesTestUtil.writeColorTable(withLct, numColors)
        GifBytesTestUtil.writeFakeImageData(withLct, 2)
        GifBytesTestUtil.writeTrailer(withLct)

        val headerWithLct = CoreGifHeaderParser().setData(withLct.readByteArray()).parseHeader()
        assertNotNull(headerWithLct.frames[0].lct)
    }

    @Test
    public fun canParseMultipleFramesAndDetectAnimated() {
        val multiFrame = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(multiFrame, 1, 1, hasGct = false, gctSizeExponent = 0)
        repeat(3) {
            GifBytesTestUtil.writeImageDescriptor(
                multiFrame,
                0,
                0,
                1,
                1,
                hasLct = false,
                numColors = 0,
            )
            GifBytesTestUtil.writeFakeImageData(multiFrame, 2)
        }
        GifBytesTestUtil.writeTrailer(multiFrame)
        val multiBytes = multiFrame.readByteArray()

        val parser = CoreGifHeaderParser()
        val header = parser.setData(multiBytes).parseHeader()
        assertEquals(3, header.frameCount)
        assertEquals(3, header.frames.size)
        assertTrue(parser.isAnimated())

        val singleFrame = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(singleFrame, 1, 1, hasGct = false, gctSizeExponent = 0)
        GifBytesTestUtil.writeImageDescriptor(
            singleFrame,
            0,
            0,
            1,
            1,
            hasLct = false,
            numColors = 0,
        )
        GifBytesTestUtil.writeFakeImageData(singleFrame, 2)
        GifBytesTestUtil.writeTrailer(singleFrame)
        assertFalse(parser.setData(singleFrame.readByteArray()).isAnimated())
    }

    @Test
    public fun supportsByteArraySliceOffsetAndLength() {
        val raw = loadGifFixture("white_black_row.gif")
        val padded = ByteArray(16 + raw.size + 12)
        raw.copyInto(padded, destinationOffset = 16)

        val header =
            CoreGifHeaderParser().setData(padded, offset = 16, length = raw.size).parseHeader()
        assertEquals(CoreGifDecoder.STATUS_OK, header.status)
        assertEquals(1, header.frameCount)

        val decoder = CoreGifDecoder()
        decoder.setData(header, padded, sampleSize = 1, offset = 16, length = raw.size)
        decoder.advance()
        val frame = decoder.getNextFrame()
        assertNotNull(frame)
        assertEquals(frame.getPixel(0, 0), frame.getPixel(2, 0))
        assertEquals(frame.getPixel(1, 0), frame.getPixel(3, 0))
    }

    @Test
    public fun throwsIfParseHeaderCalledBeforeSetData() {
        val parser = CoreGifHeaderParser()
        assertFailsWith<IllegalStateException> { parser.parseHeader() }
        parser.clear()
        assertFailsWith<IllegalStateException> { parser.parseHeader() }
    }

    @Test
    public fun parsesUnsigned16BitDimensionsAndOffsetsWithoutSignExtension() {
        val width = 0x8001 // 32769 (previously sign-extended to -32767)
        val offsetX = 0x8000 // 32768 (previously sign-extended to -32768)
        val buffer = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(buffer, width, 1, hasGct = true, gctSizeExponent = 0)
        GifBytesTestUtil.writeColorTable(buffer, 2)
        GifBytesTestUtil.writeImageDescriptor(
            buffer,
            imageLeft = offsetX,
            imageTop = 0,
            imageWidth = width,
            imageHeight = 1,
            hasLct = false,
            numColors = 0,
        )
        GifBytesTestUtil.writeFakeImageData(buffer, lzwMinCodeSize = 2)
        GifBytesTestUtil.writeTrailer(buffer)
        val bytes = buffer.readByteArray()

        val header = CoreGifHeaderParser().setData(bytes).parseHeader()
        assertEquals(CoreGifDecoder.STATUS_OK, header.status)
        assertEquals(0x8001, header.width)
        assertEquals(1, header.height)
        assertEquals(1, header.frameCount)
        assertEquals(0x8000, header.frames[0].ix)
        assertEquals(0x8001, header.frames[0].iw)

        val decoder = CoreGifDecoder(header, bytes)
        assertEquals(CoreGifDecoder.STATUS_OK, decoder.status)
        decoder.advance()
        val frame = assertNotNull(decoder.getNextFrame())
        assertEquals(0x8001, frame.width)
        assertEquals(1, frame.height)
        decoder.clear()
    }

    @Test
    public fun rejectsNonPositiveAndOversizedDimensionsWithoutAllocating() {
        val invalidLsdDimensions =
            listOf(0 to 10, 10 to 0, 0 to 0, 32767 to 32767, 0x8000 to 0x8000, 0xFFFF to 0xFFFF)
        for ((w, h) in invalidLsdDimensions) {
            val buffer = Buffer()
            GifBytesTestUtil.writeHeaderAndLsd(buffer, w, h, hasGct = false, gctSizeExponent = 0)
            GifBytesTestUtil.writeImageDescriptor(buffer, 0, 0, 1, 1, hasLct = false, numColors = 0)
            GifBytesTestUtil.writeFakeImageData(buffer, lzwMinCodeSize = 2)
            GifBytesTestUtil.writeTrailer(buffer)
            val header = CoreGifHeaderParser().setData(buffer.readByteArray()).parseHeader()
            assertEquals(
                CoreGifDecoder.STATUS_FORMAT_ERROR,
                header.status,
                "Expected STATUS_FORMAT_ERROR for LSD ${w}x$h",
            )
            assertEquals(0, header.frameCount)
        }

        val invalidFrameDimensions = listOf(0 to 10, 10 to 0, 32767 to 32767, 0xFFFF to 0xFFFF)
        for ((fw, fh) in invalidFrameDimensions) {
            val buffer = Buffer()
            GifBytesTestUtil.writeHeaderAndLsd(buffer, 4, 4, hasGct = true, gctSizeExponent = 0)
            GifBytesTestUtil.writeColorTable(buffer, 2)
            GifBytesTestUtil.writeImageDescriptor(
                buffer,
                0,
                0,
                fw,
                fh,
                hasLct = false,
                numColors = 0,
            )
            GifBytesTestUtil.writeFakeImageData(buffer, lzwMinCodeSize = 2)
            GifBytesTestUtil.writeTrailer(buffer)
            val header = CoreGifHeaderParser().setData(buffer.readByteArray()).parseHeader()
            assertEquals(
                CoreGifDecoder.STATUS_FORMAT_ERROR,
                header.status,
                "Expected STATUS_FORMAT_ERROR for frame ${fw}x$fh",
            )
            assertEquals(0, header.frameCount)
        }
    }

    @Test
    public fun parsesMultipleFramesWithoutGceAsDistinctFrameDescriptors() {
        val red = 0xFFFF0000.toInt()
        val green = 0xFF00FF00.toInt()
        val buffer = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(buffer, 2, 2, hasGct = true, gctSizeExponent = 0)
        GifBytesTestUtil.writeRgbColorTable(buffer, intArrayOf(red, green))
        GifBytesTestUtil.writeImageDescriptor(buffer, 0, 0, 2, 2, hasLct = false, numColors = 0)
        GifBytesTestUtil.writeLzwImageData(buffer, minCodeSize = 2, ByteArray(4) { 0 })
        GifBytesTestUtil.writeImageDescriptor(buffer, 1, 1, 1, 1, hasLct = false, numColors = 0)
        GifBytesTestUtil.writeLzwImageData(buffer, minCodeSize = 2, byteArrayOf(1))
        GifBytesTestUtil.writeTrailer(buffer)
        val bytes = buffer.readByteArray()

        val header = CoreGifHeaderParser().setData(bytes).parseHeader()
        assertEquals(CoreGifDecoder.STATUS_OK, header.status)
        assertEquals(2, header.frameCount)
        assertEquals(2, header.frames[0].iw)
        assertEquals(1, header.frames[1].iw)
        assertEquals(1, header.frames[1].ix)
        assertEquals(1, header.frames[1].iy)

        val decoder = CoreGifDecoder(header, bytes)
        decoder.advance()
        val f0 = assertNotNull(decoder.getNextFrame())
        assertEquals(red, f0.getPixel(0, 0))
        assertEquals(red, f0.getPixel(1, 1))
        decoder.advance()
        val f1 = assertNotNull(decoder.getNextFrame())
        assertEquals(red, f1.getPixel(0, 0))
        assertEquals(green, f1.getPixel(1, 1))
        decoder.clear()
    }

    private fun writeHeaderWithGceAndFrameDelay(frameDelay: Int): ByteArray {
        val buffer = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(buffer, 1, 1, hasGct = false, gctSizeExponent = 0)
        GifBytesTestUtil.writeGraphicsControlExtension(buffer, frameDelay)
        GifBytesTestUtil.writeImageDescriptor(buffer, 0, 0, 1, 1, hasLct = false, numColors = 0)
        GifBytesTestUtil.writeFakeImageData(buffer, 2)
        GifBytesTestUtil.writeTrailer(buffer)
        return buffer.readByteArray()
    }
}
