package com.bumptech.glide.core.gifdecoder

import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okio.Buffer

/** Regression tests for GitHub issue #105 bounds, budget, and LZW stream hardening. */
public class CoreGifDecoderBoundsAndLzwTest {
    @Test
    public fun readRejects32767By32767OomBombWithoutAllocating() {
        val bombBuffer = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(
            bombBuffer,
            width = 32767,
            height = 32767,
            hasGct = true,
            gctSizeExponent = 0,
        )
        GifBytesTestUtil.writeColorTable(bombBuffer, 2)
        GifBytesTestUtil.writeImageDescriptor(bombBuffer, 0, 0, 32767, 32767, false, 0)
        GifBytesTestUtil.writeFakeImageData(bombBuffer, lzwMinCodeSize = 2)
        GifBytesTestUtil.writeTrailer(bombBuffer)

        val decoder = CoreGifDecoder()
        assertEquals(CoreGifDecoder.STATUS_FORMAT_ERROR, decoder.read(bombBuffer.readByteArray()))
        decoder.advance()
        assertNull(decoder.getNextFrame())
    }

    @Test
    public fun setDataAndDecodeRejectOversizedNegativeAndMutatedFrameDimensions() {
        val dummyPayload = ByteArray(4)
        val oversizedHeader =
            CoreGifHeader().apply {
                width = 32767
                height = 32767
                frameCount = 1
                gct = IntArray(4)
                frames.add(
                    CoreGifFrame().apply {
                        iw = 32767
                        ih = 32767
                    }
                )
            }
        val directDecoder = CoreGifDecoder(oversizedHeader, dummyPayload)
        assertEquals(CoreGifDecoder.STATUS_FORMAT_ERROR, directDecoder.status)
        assertEquals(dummyPayload.size, directDecoder.getByteSize())
        directDecoder.advance()
        assertNull(directDecoder.getNextFrame())

        val negativeHeader =
            CoreGifHeader().apply {
                width = 4
                height = 4
                frameCount = 1
                gct = IntArray(4)
                frames.add(
                    CoreGifFrame().apply {
                        iw = -5
                        ih = 4
                    }
                )
            }
        val negativeDecoder = CoreGifDecoder(negativeHeader, dummyPayload)
        assertEquals(CoreGifDecoder.STATUS_FORMAT_ERROR, negativeDecoder.status)
        negativeDecoder.advance()
        assertNull(negativeDecoder.getNextFrame())

        val validSmallHeader =
            CoreGifHeader().apply {
                width = 4
                height = 4
                frameCount = 1
                gct = IntArray(4)
                frames.add(
                    CoreGifFrame().apply {
                        iw = 4
                        ih = 4
                    }
                )
            }
        val mutatedDecoder = CoreGifDecoder(validSmallHeader, dummyPayload)
        validSmallHeader.frames[0].iw = 32767
        validSmallHeader.frames[0].ih = 32767
        mutatedDecoder.advance()
        assertNull(mutatedDecoder.getNextFrame())
        assertEquals(CoreGifDecoder.STATUS_FORMAT_ERROR, mutatedDecoder.status)
    }

    @Test
    public fun setDataRejectsDownsamplingResultingInZeroDimensions() {
        val tinyBuf = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(tinyBuf, 2, 2, hasGct = true, gctSizeExponent = 0)
        GifBytesTestUtil.writeColorTable(tinyBuf, 2)
        GifBytesTestUtil.writeImageDescriptor(tinyBuf, 0, 0, 2, 2, hasLct = false, numColors = 0)
        GifBytesTestUtil.writeLzwImageData(tinyBuf, minCodeSize = 2, ByteArray(4) { 1 })
        GifBytesTestUtil.writeTrailer(tinyBuf)
        val tinyBytes = tinyBuf.readByteArray()

        val header = CoreGifHeaderParser().setData(tinyBytes).parseHeader()
        val overDownsampled = CoreGifDecoder(header, tinyBytes, sampleSize = 4)
        assertEquals(CoreGifDecoder.STATUS_FORMAT_ERROR, overDownsampled.status)
        overDownsampled.advance()
        assertNull(overDownsampled.getNextFrame())
    }

    @Test
    public fun clampsOutOfBoundsAndNegativeFastPathCoordinatesAndDisposal() {
        val palette = intArrayOf(0x00000000, RED, GREEN, BLUE)
        val buf = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(buf, 4, 4, hasGct = true, gctSizeExponent = 1)
        GifBytesTestUtil.writeRgbColorTable(buf, palette)
        appendSolidFrame(buf, rect = FrameRect(2, 2, 4, 4), DISPOSAL_BG, colorIdx = 1)
        appendSolidFrame(buf, rect = FrameRect(0, 0, 4, 4), DISPOSAL_BG, colorIdx = 2)
        appendSolidFrame(buf, rect = FrameRect(10, 10, 4, 4), DISPOSAL_NONE, colorIdx = 3)
        appendSolidFrame(buf, rect = FrameRect(0, 0, 4, 4), DISPOSAL_BG, colorIdx = 3)
        GifBytesTestUtil.writeTrailer(buf)
        val gifBytes = buf.readByteArray()

        val header = CoreGifHeaderParser().setData(gifBytes).parseHeader()
        header.frames[1].ix = -2
        header.frames[1].iy = -2
        header.frames[3].ix = -10
        header.frames[3].iy = -10

        val decoder = CoreGifDecoder(header, gifBytes, sampleSize = 1)
        decoder.advance()
        val f0 = assertNotNull(decoder.getNextFrame())
        assertEquals(0, f0.getPixel(0, 0))
        assertEquals(RED, f0.getPixel(2, 2))
        assertEquals(RED, f0.getPixel(3, 3))

        decoder.advance()
        val f1 = assertNotNull(decoder.getNextFrame())
        assertEquals(GREEN, f1.getPixel(0, 0))
        assertEquals(GREEN, f1.getPixel(1, 1))
        assertEquals(0, f1.getPixel(2, 2))

        decoder.advance()
        val f2 = assertNotNull(decoder.getNextFrame())
        assertEquals(0, f2.getPixel(0, 0))
        assertEquals(0, f2.getPixel(3, 3))

        decoder.advance()
        val f3 = assertNotNull(decoder.getNextFrame())
        assertEquals(0, f3.getPixel(0, 0))
        decoder.clear()
    }

    @Test
    public fun clampsOutOfBoundsAndNegativeRobustInterlacedCoordinates() {
        val palette = intArrayOf(0x00000000, RED, GREEN, BLUE)
        val buf = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(buf, 4, 4, hasGct = true, gctSizeExponent = 1)
        GifBytesTestUtil.writeRgbColorTable(buf, palette)
        appendSolidFrame(buf, FrameRect(2, 2, 6, 6), DISPOSAL_NONE, colorIdx = 1, interlace = true)
        appendSolidFrame(buf, FrameRect(0, 0, 8, 8), DISPOSAL_NONE, colorIdx = 2, interlace = true)
        GifBytesTestUtil.writeTrailer(buf)
        val interlacedBytes = buf.readByteArray()

        for (sample in intArrayOf(1, 2)) {
            val robustHeader = CoreGifHeaderParser().setData(interlacedBytes).parseHeader()
            robustHeader.frames[1].ix = -2
            robustHeader.frames[1].iy = -2
            val robustDecoder = CoreGifDecoder(robustHeader, interlacedBytes, sampleSize = sample)
            robustDecoder.advance()
            val rf0 = assertNotNull(robustDecoder.getNextFrame())
            assertEquals(RED, rf0.getPixel(rf0.width - 1, rf0.height - 1))
            robustDecoder.advance()
            val rf1 = assertNotNull(robustDecoder.getNextFrame())
            assertEquals(GREEN, rf1.getPixel(0, 0))
            robustDecoder.clear()
        }
    }

    @Test
    public fun handlesInvalidLzwDataSizeWithoutCrashing() {
        for (invalidDataSize in intArrayOf(1, 12, 20, 255)) {
            val buf = Buffer()
            GifBytesTestUtil.writeHeaderAndLsd(buf, 2, 2, hasGct = true, gctSizeExponent = 0)
            GifBytesTestUtil.writeRgbColorTable(buf, intArrayOf(0x00000000, RED))
            GifBytesTestUtil.writeGraphicsControlExtension(
                buf,
                delayTime = 10,
                hasTransparency = true,
                transparentIndex = 0,
            )
            GifBytesTestUtil.writeImageDescriptor(buf, 0, 0, 2, 2, hasLct = false, numColors = 0)
            buf.writeByte(invalidDataSize)
            buf.writeByte(2)
            buf.writeByte(0x44)
            buf.writeByte(0x01)
            buf.writeByte(0x00)
            GifBytesTestUtil.writeTrailer(buf)

            val decoder = CoreGifDecoder()
            assertEquals(CoreGifDecoder.STATUS_OK, decoder.read(buf.readByteArray()))
            decoder.advance()
            val frame = assertNotNull(decoder.getNextFrame())
            assertEquals(CoreGifDecoder.STATUS_PARTIAL_DECODE, decoder.status)
            assertTrue(frame.pixels.all { it == 0 })
            decoder.clear()
        }
    }

    @Test
    public fun handlesCorruptLzwCodesAndPostClearInvalidCodesSafely() {
        val postClearGif =
            buildSingleFrameWithRawLzw(
                width = 2,
                height = 2,
                minCodeSize = 2,
                encodedPayload = pack3BitCodes(4, 6, 5),
            )
        val decoder1 = CoreGifDecoder()
        assertEquals(CoreGifDecoder.STATUS_OK, decoder1.read(postClearGif))
        decoder1.advance()
        val frame1 = assertNotNull(decoder1.getNextFrame())
        assertEquals(CoreGifDecoder.STATUS_PARTIAL_DECODE, decoder1.status)
        assertTrue(frame1.pixels.all { it == 0 })
        decoder1.clear()

        val oobCodeGif =
            buildSingleFrameWithRawLzw(
                width = 2,
                height = 2,
                minCodeSize = 2,
                encodedPayload = pack3BitCodes(4, 1, 7, 5),
            )
        val decoder2 = CoreGifDecoder()
        assertEquals(CoreGifDecoder.STATUS_OK, decoder2.read(oobCodeGif))
        decoder2.advance()
        val frame2 = assertNotNull(decoder2.getNextFrame())
        assertEquals(CoreGifDecoder.STATUS_PARTIAL_DECODE, decoder2.status)
        assertEquals(RED, frame2.getPixel(0, 0))
        assertEquals(0, frame2.getPixel(1, 0))
        decoder2.clear()
    }

    @Test
    public fun handlesTruncatedSubBlocksWithoutLeakingStaleBufferBytes() {
        val pool = CoreLruArrayPool()
        warmPooledSubBlockWithNonZeroBytes(pool)

        val truncated = buildTruncatedSubBlockGifPrefix()
        val lzwStartOffset = truncated.first
        val truncatedZeroBytes = truncated.second
        val manualHeader =
            CoreGifHeader().apply {
                width = 4
                height = 4
                frameCount = 1
                gct = intArrayOf(0x00000000, RED, GREEN, BLUE)
                frames.add(
                    CoreGifFrame().apply {
                        iw = 4
                        ih = 4
                        bufferFrameStart = lzwStartOffset
                    }
                )
            }

        for (payload in listOf(truncatedZeroBytes, truncatedZeroBytes + byteArrayOf(0x04))) {
            val decoder = CoreGifDecoder(manualHeader, payload, arrayPool = pool)
            decoder.advance()
            val frame = assertNotNull(decoder.getNextFrame())
            assertEquals(CoreGifDecoder.STATUS_PARTIAL_DECODE, decoder.status)
            assertTrue(frame.pixels.all { it == 0 }, "Stale pooled subBlock bytes leaked")
            decoder.clear()
        }
    }

    @Test
    public fun stopsOuterLoopAtEarlyEndOfInformationAndGuardsPixelBufferOverrun() {
        val palette = intArrayOf(0x00000000, RED, GREEN, BLUE)
        val firstBlock = pack3BitCodes(4, 1, 5)
        val trailingBlock = pack3BitCodes(4, 2, 2, 2, 2, 5)
        val earlyEoiBuf = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(earlyEoiBuf, 4, 4, hasGct = true, gctSizeExponent = 1)
        GifBytesTestUtil.writeRgbColorTable(earlyEoiBuf, palette)
        GifBytesTestUtil.writeGraphicsControlExtension(
            earlyEoiBuf,
            delayTime = 10,
            hasTransparency = true,
            transparentIndex = 0,
        )
        GifBytesTestUtil.writeImageDescriptor(earlyEoiBuf, 0, 0, 4, 4, false, 0)
        earlyEoiBuf.writeByte(2)
        earlyEoiBuf.writeByte(firstBlock.size)
        earlyEoiBuf.write(firstBlock)
        earlyEoiBuf.writeByte(trailingBlock.size)
        earlyEoiBuf.write(trailingBlock)
        earlyEoiBuf.writeByte(0x00)
        GifBytesTestUtil.writeTrailer(earlyEoiBuf)

        val eoiDecoder = CoreGifDecoder()
        assertEquals(CoreGifDecoder.STATUS_OK, eoiDecoder.read(earlyEoiBuf.readByteArray()))
        eoiDecoder.advance()
        val eoiFrame = assertNotNull(eoiDecoder.getNextFrame())
        assertEquals(CoreGifDecoder.STATUS_PARTIAL_DECODE, eoiDecoder.status)
        assertEquals(RED, eoiFrame.getPixel(0, 0))
        for (idx in 1 until eoiFrame.pixels.size) {
            assertEquals(0, eoiFrame.pixels[idx], "Pixel $idx after early EOI must remain 0")
        }
        eoiDecoder.clear()

        // Pixel-buffer overrun expansion: 3x1 frame where code 6 ([1, 2]) expands 2 pixels at pi=2.
        val overrunGif =
            buildSingleFrameWithRawLzw(
                width = 3,
                height = 1,
                minCodeSize = 2,
                encodedPayload = pack3BitCodes(4, 1, 2, 6, 5),
            )
        val overrunDecoder = CoreGifDecoder()
        assertEquals(CoreGifDecoder.STATUS_OK, overrunDecoder.read(overrunGif))
        overrunDecoder.advance()
        val overrunFrame = assertNotNull(overrunDecoder.getNextFrame())
        assertEquals(3, overrunFrame.width)
        assertEquals(1, overrunFrame.height)
        assertEquals(RED, overrunFrame.getPixel(0, 0))
        assertEquals(GREEN, overrunFrame.getPixel(1, 0))
        assertEquals(RED, overrunFrame.getPixel(2, 0))
        overrunDecoder.clear()
    }

    private fun warmPooledSubBlockWithNonZeroBytes(pool: CoreLruArrayPool) {
        val dirtyBuf = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(dirtyBuf, 16, 16, hasGct = true, gctSizeExponent = 1)
        GifBytesTestUtil.writeRgbColorTable(dirtyBuf, intArrayOf(0x00000000, RED, GREEN, BLUE))
        GifBytesTestUtil.writeImageDescriptor(dirtyBuf, 0, 0, 16, 16, false, 0)
        GifBytesTestUtil.writeLzwImageData(dirtyBuf, minCodeSize = 2, ByteArray(256) { 3 })
        GifBytesTestUtil.writeTrailer(dirtyBuf)
        val warmingDecoder = CoreGifDecoder(pool)
        assertEquals(CoreGifDecoder.STATUS_OK, warmingDecoder.read(dirtyBuf.readByteArray()))
        warmingDecoder.advance()
        assertNotNull(warmingDecoder.getNextFrame())
        warmingDecoder.clear()
    }

    private fun buildTruncatedSubBlockGifPrefix(): Pair<Int, ByteArray> {
        val buf = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(buf, 4, 4, hasGct = true, gctSizeExponent = 1)
        GifBytesTestUtil.writeRgbColorTable(buf, intArrayOf(0x00000000, RED, GREEN, BLUE))
        GifBytesTestUtil.writeImageDescriptor(buf, 0, 0, 4, 4, false, 0)
        val lzwStartOffset = buf.size.toInt()
        buf.writeByte(2)
        buf.writeByte(20)
        return lzwStartOffset to buf.readByteArray()
    }

    private fun appendSolidFrame(
        buf: Buffer,
        rect: FrameRect,
        disposal: Int,
        colorIdx: Byte,
        interlace: Boolean = false,
    ) {
        GifBytesTestUtil.writeGraphicsControlExtension(
            buf,
            delayTime = 10,
            disposalMethod = disposal,
            hasTransparency = true,
            transparentIndex = 0,
        )
        GifBytesTestUtil.writeImageDescriptor(
            buf,
            rect.ix,
            rect.iy,
            rect.iw,
            rect.ih,
            hasLct = false,
            numColors = 0,
            interlace = interlace,
        )
        GifBytesTestUtil.writeLzwImageData(
            buf,
            minCodeSize = 2,
            ByteArray(rect.iw * rect.ih) { colorIdx },
        )
    }

    private fun buildSingleFrameWithRawLzw(
        width: Int,
        height: Int,
        minCodeSize: Int,
        encodedPayload: ByteArray,
    ): ByteArray {
        val buf = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(buf, width, height, hasGct = true, gctSizeExponent = 1)
        GifBytesTestUtil.writeRgbColorTable(buf, intArrayOf(0x00000000, RED, GREEN, BLUE))
        GifBytesTestUtil.writeGraphicsControlExtension(
            buf,
            delayTime = 10,
            hasTransparency = true,
            transparentIndex = 0,
        )
        GifBytesTestUtil.writeImageDescriptor(buf, 0, 0, width, height, false, 0)
        buf.writeByte(minCodeSize)
        buf.writeByte(encodedPayload.size)
        buf.write(encodedPayload)
        buf.writeByte(0x00)
        GifBytesTestUtil.writeTrailer(buf)
        return buf.readByteArray()
    }

    private fun pack3BitCodes(vararg codes: Int): ByteArray {
        val out = mutableListOf<Byte>()
        var bitBuffer = 0
        var bitCount = 0
        for (code in codes) {
            bitBuffer = bitBuffer or (code shl bitCount)
            bitCount += 3
            while (bitCount >= 8) {
                out.add((bitBuffer and 0xFF).toByte())
                bitBuffer = bitBuffer ushr 8
                bitCount -= 8
            }
        }
        if (bitCount > 0) {
            out.add((bitBuffer and 0xFF).toByte())
        }
        return out.toByteArray()
    }

    private data class FrameRect(val ix: Int, val iy: Int, val iw: Int, val ih: Int)

    private companion object {
        private const val RED = 0xFFFF0000.toInt()
        private const val GREEN = 0xFF00FF00.toInt()
        private const val BLUE = 0xFF0000FF.toInt()
        private const val DISPOSAL_NONE = CoreGifFrame.DISPOSAL_NONE
        private const val DISPOSAL_BG = CoreGifFrame.DISPOSAL_BACKGROUND
    }
}
