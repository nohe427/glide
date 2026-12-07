package com.bumptech.glide.parity

import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.CoreGifFrame
import com.bumptech.glide.core.gifdecoder.CoreGifHeader
import com.bumptech.glide.core.gifdecoder.CoreGifHeaderParser
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.parity.fixtures.ParityFixtures
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import okio.Buffer

/**
 * Cross-platform GIF decoding parity suite exercising all 11 real GIF fixtures from
 * `third_party/gif_decoder/src/test/resources/` plus synthetic GIF89a delay-clamping payloads.
 */
internal class GifParityTest : PlatformParityTestBase() {
    @Test
    fun parsesNetscapeLoopIterationCountsIdenticallyAcrossAllSixNetscapeFixtures() {
        val cases =
            listOf(
                NetscapeExpectation(
                    fileName = "gif_netscape_iteration_0.gif",
                    expectedLoopCount = CoreGifHeader.NETSCAPE_LOOP_COUNT_FOREVER,
                    expectedTotalIterations = CoreGifDecoder.TOTAL_ITERATION_COUNT_FOREVER,
                ),
                NetscapeExpectation(
                    fileName = "gif_netscape_iteration_1.gif",
                    expectedLoopCount = 1,
                    expectedTotalIterations = 2,
                ),
                NetscapeExpectation(
                    fileName = "gif_netscape_iteration_255.gif",
                    expectedLoopCount = 255,
                    expectedTotalIterations = 256,
                ),
                NetscapeExpectation(
                    fileName = "gif_netscape_iteration_256.gif",
                    expectedLoopCount = 256,
                    expectedTotalIterations = 257,
                ),
                NetscapeExpectation(
                    fileName = "gif_netscape_iteration_65535.gif",
                    expectedLoopCount = 65535,
                    expectedTotalIterations = 65536,
                ),
                NetscapeExpectation(
                    fileName = "gif_without_netscape_iteration.gif",
                    expectedLoopCount = CoreGifHeader.NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST,
                    expectedTotalIterations = 1,
                ),
            )

        for (c in cases) {
            val bytes = ParityFixtures.loadGif(c.fileName)
            val header = CoreGifHeaderParser().setData(bytes).parseHeader()
            assertEquals(CoreGifDecoder.STATUS_OK, header.status, "${c.fileName} status")
            assertTrue(header.frameCount >= 1, "${c.fileName} must have at least 1 frame")
            assertEquals(c.expectedLoopCount, header.loopCount, "${c.fileName} header.loopCount")

            val decoder = CoreGifDecoder(header, bytes, arrayPool = CoreLruArrayPool())
            assertEquals(
                c.expectedLoopCount,
                decoder.getNetscapeLoopCount(),
                "${c.fileName} netscapeLoopCount",
            )
            assertEquals(
                c.expectedTotalIterations,
                decoder.getTotalIterationCount(),
                "${c.fileName} totalIterationCount",
            )
            decoder.advance()
            val frame = assertNotNull(decoder.getNextFrame(), "${c.fileName} frame 0")
            assertEquals(header.width, frame.width)
            assertEquals(header.height, frame.height)
            decoder.clear()
        }
    }

    @Test
    fun decodesWhiteBlackRowAndNoGceAndPartialGifFixturesWithIdenticalSemantics() {
        // 1. gif_without_graphical_control_extension.gif
        val noGceBytes = ParityFixtures.loadGif("gif_without_graphical_control_extension.gif")
        val noGceHeader = CoreGifHeaderParser().setData(noGceBytes).parseHeader()
        assertEquals(CoreGifDecoder.STATUS_OK, noGceHeader.status)
        assertEquals(1, noGceHeader.frameCount)
        val noGceDecoder = CoreGifDecoder(noGceHeader, noGceBytes)
        noGceDecoder.advance()
        val noGceFrame = assertNotNull(noGceDecoder.getNextFrame())
        assertTrue(noGceFrame.width > 0 && noGceFrame.height > 0)
        noGceDecoder.clear()

        // 2. white_black_row.gif (exact alternating pixel pattern parity with GifDecoderTest)
        val rowBytes = ParityFixtures.loadGif("white_black_row.gif")
        val rowHeader = CoreGifHeaderParser().setData(rowBytes).parseHeader()
        assertEquals(CoreGifDecoder.STATUS_OK, rowHeader.status)
        assertTrue(rowHeader.frameCount >= 1)
        val rowDecoder = CoreGifDecoder(rowHeader, rowBytes)
        rowDecoder.advance()
        val rowFrame = assertNotNull(rowDecoder.getNextFrame())
        assertTrue(rowFrame.width >= MIN_ROW_WIDTH)
        val p0 = rowFrame.pixels[0]
        val p1 = rowFrame.pixels[1]
        val p2 = rowFrame.pixels[2]
        val p3 = rowFrame.pixels[3]
        assertEquals(p0, p2, "white_black_row.gif pixel(2,0) must match pixel(0,0)")
        assertEquals(p1, p3, "white_black_row.gif pixel(3,0) must match pixel(1,0)")
        assertNotEquals(p0, p1, "white_black_row.gif alternating columns must differ")
        rowDecoder.clear()

        // 3. partial_gif_decode.gif (resilient decoding without crashing)
        val partialBytes = ParityFixtures.loadGif("partial_gif_decode.gif")
        val partialHeader = CoreGifHeaderParser().setData(partialBytes).parseHeader()
        assertTrue(partialHeader.frameCount >= 1, "partial_gif_decode.gif must parse >= 1 frame")
        val partialDecoder = CoreGifDecoder(partialHeader, partialBytes)
        partialDecoder.advance()
        val firstPartialFrame = assertNotNull(partialDecoder.getNextFrame())
        assertEquals(CoreGifDecoder.STATUS_OK, partialDecoder.status)
        assertEquals(partialHeader.width, firstPartialFrame.width)
        assertEquals(partialHeader.height, firstPartialFrame.height)
        for (idx in 1 until partialHeader.frameCount) {
            partialDecoder.advance()
            val frame = assertNotNull(partialDecoder.getNextFrame(), "partial frame $idx")
            assertEquals(partialHeader.width, frame.width)
            assertEquals(partialHeader.height, frame.height)
        }
        partialDecoder.clear()
    }

    @Test
    fun disposalBackgroundAndDisposalNoneClearFirstFrameDeterministicallyOnLoopWrap() {
        verifyDisposalWrapAndTransparency(
            fileName = "transparent_disposal_background.gif",
            expectedDisposal = CoreGifFrame.DISPOSAL_BACKGROUND,
        )
        verifyDisposalWrapAndTransparency(
            fileName = "transparent_disposal_none.gif",
            expectedDisposal = CoreGifFrame.DISPOSAL_NONE,
        )
    }

    @Test
    fun clampsSubMinimumFrameDelaysToDefault100MsAndPreservesValidDelays() {
        val delayCases =
            listOf(
                0 to DEFAULT_DELAY_MS,
                1 to DEFAULT_DELAY_MS,
                MIN_VALID_DELAY_CS to MIN_VALID_DELAY_CS * DELAY_UNIT_MS,
                5 to 5 * DELAY_UNIT_MS,
                50 to 50 * DELAY_UNIT_MS,
            )

        for ((rawDelayCentiseconds, expectedMs) in delayCases) {
            val gifBytes = buildSinglePixelGif89a(delayCentiseconds = rawDelayCentiseconds)
            val header = CoreGifHeaderParser().setData(gifBytes).parseHeader()
            assertEquals(CoreGifDecoder.STATUS_OK, header.status)
            assertEquals(1, header.frameCount)
            assertEquals(
                expectedMs,
                header.frames[0].delay,
                "raw delay=$rawDelayCentiseconds cs must decode to ${expectedMs}ms",
            )

            val decoder = CoreGifDecoder(header, gifBytes)
            assertEquals(expectedMs, decoder.getDelay(0))
            decoder.advance()
            assertEquals(expectedMs, decoder.getNextDelay())
            val frame = assertNotNull(decoder.getNextFrame())
            assertEquals(1, frame.width)
            assertEquals(1, frame.height)
            decoder.clear()
        }
    }

    private fun verifyDisposalWrapAndTransparency(fileName: String, expectedDisposal: Int) {
        val bytes = ParityFixtures.loadGif(fileName)
        val header = CoreGifHeaderParser().setData(bytes).parseHeader()
        assertEquals(CoreGifDecoder.STATUS_OK, header.status, "$fileName status")
        assertTrue(header.frameCount >= 2, "$fileName must have >= 2 frames")
        assertTrue(
            header.frames.any { it.dispose == expectedDisposal },
            "$fileName must contain frame with disposal=$expectedDisposal",
        )
        assertTrue(header.frames.any { it.transparency }, "$fileName must enable transparency")

        val decoder = CoreGifDecoder(header, bytes)
        decoder.advance()
        val firstPassFrame0 = assertNotNull(decoder.getNextFrame(), "$fileName frame 0 (pass 1)")
        assertTrue(firstPassFrame0.hasAlpha, "$fileName frame 0 must report alpha")

        // Advance through all remaining frames of the animation.
        val subsequentFrames = ArrayList<IntArray>()
        for (i in 1 until header.frameCount) {
            decoder.advance()
            val frame = assertNotNull(decoder.getNextFrame(), "$fileName frame $i")
            subsequentFrames.add(frame.pixels)
        }
        assertTrue(
            subsequentFrames.any { pixels -> pixels.any { (it ushr SHIFT_ALPHA) == 0 } } ||
                firstPassFrame0.pixels.any { (it ushr SHIFT_ALPHA) == 0 },
            "$fileName must produce transparent pixels",
        )

        // Wrap back to frame 0: canvas MUST be cleared so pass 2 frame 0 is bit-identical to
        // pass 1 frame 0 (Glide GifDecoderTest parity).
        decoder.advance()
        assertEquals(0, decoder.currentFrameIndex)
        val secondPassFrame0 = assertNotNull(decoder.getNextFrame(), "$fileName frame 0 (pass 2)")
        assertContentEquals(
            firstPassFrame0.pixels,
            secondPassFrame0.pixels,
            "$fileName wrapped frame 0 must match initial frame 0 bit-for-bit",
        )
        decoder.clear()
    }

    private fun buildSinglePixelGif89a(delayCentiseconds: Int): ByteArray {
        val out = Buffer()
        // GIF89a header
        out.writeUtf8("GIF89a")
        // Logical Screen Descriptor: 1x1, GCT flag = 1, GCT size = 2 entries (exponent 0)
        out.writeShortLe(1)
        out.writeShortLe(1)
        out.writeByte(LSD_PACKED_2_COLOR_GCT)
        out.writeByte(0) // background color index
        out.writeByte(0) // pixel aspect ratio
        // Global Color Table: 2 RGB entries (red, blue)
        out.write(byteArrayOf(0xFF.toByte(), 0x00, 0x00, 0x00, 0x00, 0xFF.toByte()))
        // Graphic Control Extension (0x21 0xF9 0x04 packed delayLo delayHi transIdx 0x00)
        out.writeByte(GIF_EXT_INTRODUCER)
        out.writeByte(GIF_GCE_LABEL)
        out.writeByte(GCE_BLOCK_SIZE)
        out.writeByte(0) // packed: disposal=0, transparency=0
        out.writeShortLe(delayCentiseconds)
        out.writeByte(0) // transparent color index
        out.writeByte(0) // block terminator
        // Image Descriptor (0x2C, left=0, top=0, w=1, h=1, packed=0)
        out.writeByte(GIF_IMAGE_SEPARATOR)
        out.writeShortLe(0)
        out.writeShortLe(0)
        out.writeShortLe(1)
        out.writeShortLe(1)
        out.writeByte(0)
        // LZW image data: minCodeSize=2; clear=4, pixel=0, EOI=5 packed into 3-bit codes
        // bits (LSB first): 100 (4), 000 (0), 101 (5) => 0b1_0100_0100 = [0x44, 0x01]
        out.writeByte(LZW_MIN_CODE_SIZE)
        out.writeByte(2) // sub-block length
        out.writeByte(LZW_SINGLE_PIXEL_BYTE_0)
        out.writeByte(LZW_SINGLE_PIXEL_BYTE_1)
        out.writeByte(0) // sub-block terminator
        // GIF Trailer
        out.writeByte(GIF_TRAILER)
        return out.readByteArray()
    }

    private data class NetscapeExpectation(
        val fileName: String,
        val expectedLoopCount: Int,
        val expectedTotalIterations: Int,
    )

    private companion object {
        private const val MIN_ROW_WIDTH = 4
        private const val MIN_VALID_DELAY_CS = 2
        private const val DEFAULT_DELAY_MS = 100
        private const val DELAY_UNIT_MS = 10
        private const val SHIFT_ALPHA = 24
        private const val LSD_PACKED_2_COLOR_GCT = 0x80
        private const val GIF_EXT_INTRODUCER = 0x21
        private const val GIF_GCE_LABEL = 0xF9
        private const val GCE_BLOCK_SIZE = 0x04
        private const val GIF_IMAGE_SEPARATOR = 0x2C
        private const val LZW_MIN_CODE_SIZE = 2
        private const val LZW_SINGLE_PIXEL_BYTE_0 = 0x44
        private const val LZW_SINGLE_PIXEL_BYTE_1 = 0x01
        private const val GIF_TRAILER = 0x3B
    }
}
