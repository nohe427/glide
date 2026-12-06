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
