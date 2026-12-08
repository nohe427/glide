package com.bumptech.glide.core.gifdecoder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import okio.Buffer

/** Regression tests for [GifScratchBlitter] downsampling, interlacing, and boundary clamping. */
@Suppress("MagicNumber")
public class GifScratchBlitterTest {
    @Test
    public fun averageColorsNearIncludesSecondRowWhenDownsampling() {
        val palette = intArrayOf(TRANSPARENT, RED, GREEN, BLUE)
        // 2x2 frame downsampled by 2 -> 1x1: row 0 = RED, row 1 = BLUE.
        val twoRowsFrame =
            decodeSingleFrame(
                width = 2,
                height = 2,
                palette = palette,
                pixels = byteArrayOf(1, 1, 3, 3),
                hasTransparency = false,
                interlace = false,
                sampleSize = 2,
            )
        assertEquals(1, twoRowsFrame.width)
        assertEquals(1, twoRowsFrame.height)
        val px = twoRowsFrame.getPixel(0, 0)
        assertEquals(255, (px ushr 24) and 0xFF)
        assertEquals(127, (px ushr 16) and 0xFF)
        assertEquals(0, (px ushr 8) and 0xFF)
        assertEquals(127, px and 0xFF)

        // Row 0 transparent + row 1 opaque GREEN must average to opaque GREEN.
        val transTopFrame =
            decodeSingleFrame(
                width = 2,
                height = 2,
                palette = palette,
                pixels = byteArrayOf(0, 0, 2, 2),
                hasTransparency = true,
                interlace = false,
                sampleSize = 2,
            )
        assertEquals(GREEN, transTopFrame.getPixel(0, 0))
    }

    @Test
    public fun averageColorsNearTracksFirstFrameTransparencyAcrossBothRows() {
        val colorTable = IntArray(256)
        intArrayOf(TRANSPARENT, RED, GREEN, BLUE).copyInto(colorTable)
        val frame =
            CoreGifFrame().apply {
                iw = 2
                ih = 2
            }

        val destRow1Opaque = IntArray(1)
        val row1OpaqueTarget =
            GifScratchBlitter.Target(
                dest = destRow1Opaque,
                pixels = byteArrayOf(0, 0, 2, 2),
                colorTable = colorTable,
                width = 1,
                height = 1,
                sampleSize = 2,
            )
        assertFalse(
            GifScratchBlitter.copyIntoScratchRobust(
                target = row1OpaqueTarget,
                currentFrame = frame,
                isFirstFrame = true,
                isFirstFrameTransparent = null,
            )
        )
        assertEquals(GREEN, destRow1Opaque[0])

        val destEmpty = IntArray(1) { WHITE }
        val emptyTarget =
            GifScratchBlitter.Target(
                dest = destEmpty,
                pixels = byteArrayOf(0, 0, 0, 0),
                colorTable = colorTable,
                width = 1,
                height = 1,
                sampleSize = 2,
            )
        assertTrue(
            GifScratchBlitter.copyIntoScratchRobust(
                target = emptyTarget,
                currentFrame = frame,
                isFirstFrame = true,
                isFirstFrameTransparent = null,
            )
        )
        assertEquals(WHITE, destEmpty[0])
    }

    @Test
    public fun sampleSize4AveragesTopTwoRowsPerCellWithoutReadingWrongRow() {
        val palette = intArrayOf(TRANSPARENT, RED, GREEN, BLUE)
        val pixels = byteArrayOf(1, 1, 3, 3, 2, 2, 0, 0, 3, 3, 3, 3, 3, 3, 3, 3)
        val frame =
            decodeSingleFrame(
                width = 4,
                height = 4,
                palette = palette,
                pixels = pixels,
                hasTransparency = true,
                interlace = false,
                sampleSize = 4,
            )
        assertEquals(1, frame.width)
        assertEquals(1, frame.height)
        val px = frame.getPixel(0, 0)
        assertEquals(255, (px ushr 24) and 0xFF)
        assertEquals(85, (px ushr 16) and 0xFF)
        assertEquals(85, (px ushr 8) and 0xFF)
        assertEquals(85, px and 0xFF)
    }

    @Test
    public fun interlacedSampleSize1HandlesShortHeights1Through9() {
        val palette = intArrayOf(TRANSPARENT, RED, GREEN, BLUE, WHITE)
        for (height in intArrayOf(1, 2, 3, 4, 5, 8, 9)) {
            val width = 4
            val linearPixels =
                ByteArray(width * height) { idx ->
                    (1 + ((idx % width + idx / width) % 4)).toByte()
                }
            assertInterlacedMatchesNonInterlaced(
                width = width,
                height = height,
                sampleSize = 1,
                palette = palette,
                linearPixels = linearPixels,
                hasTransparency = false,
            )
        }
    }

    @Test
    public fun interlacedDownsamplingMatchesNonInterlacedAcrossDimensionsAndSamples() {
        val palette = intArrayOf(TRANSPARENT, RED, GREEN, BLUE, WHITE)
        val specs =
            arrayOf(
                intArrayOf(8, 8, 1),
                intArrayOf(8, 8, 2),
                intArrayOf(8, 8, 4),
                intArrayOf(10, 5, 1),
                intArrayOf(10, 5, 2),
                intArrayOf(4, 4, 1),
                intArrayOf(4, 4, 2),
                intArrayOf(12, 13, 2),
                intArrayOf(12, 13, 4),
            )
        for (spec in specs) {
            val width = spec[0]
            val height = spec[1]
            val linearPixels =
                ByteArray(width * height) { idx ->
                    (((idx % width) + (idx / width) * 3) % 5).toByte()
                }
            assertInterlacedMatchesNonInterlaced(
                width = width,
                height = height,
                sampleSize = spec[2],
                palette = palette,
                linearPixels = linearPixels,
                hasTransparency = true,
            )
        }
    }

    @Test
    public fun downsamplingSubframeOffsetsNegativeCoordsAndOddDimensionsClampSafely() {
        val colorTable = IntArray(256)
        intArrayOf(TRANSPARENT, RED, GREEN, BLUE, WHITE).copyInto(colorTable)
        val fw = 9
        val fh = 7
        val linear = ByteArray(fw * fh) { idx -> (1 + (idx % 4)).toByte() }
        val interlaced = interlaceRows(linear, fw, fh)

        val destLinear = IntArray(16)
        val destInterlaced = IntArray(16)
        val linearFrame =
            CoreGifFrame().apply {
                ix = -4
                iy = -2
                iw = fw
                ih = fh
            }
        val interlacedFrame =
            CoreGifFrame().apply {
                ix = -4
                iy = -2
                iw = fw
                ih = fh
                interlace = true
            }

        GifScratchBlitter.copyIntoScratchRobust(
            GifScratchBlitter.Target(destLinear, linear, colorTable, 4, 4, sampleSize = 2),
            linearFrame,
            isFirstFrame = true,
            isFirstFrameTransparent = null,
        )
        GifScratchBlitter.copyIntoScratchRobust(
            GifScratchBlitter.Target(destInterlaced, interlaced, colorTable, 4, 4, sampleSize = 2),
            interlacedFrame,
            isFirstFrame = true,
            isFirstFrameTransparent = null,
        )

        assertEquals(destLinear.toList(), destInterlaced.toList())
        assertTrue(destLinear[0] != 0)
        assertEquals(0, destLinear[2])
        assertEquals(0, destLinear[3])
        assertEquals(0, destLinear[8])
        assertEquals(0, destLinear[12])
    }

    @Test
    public fun zeroSampleSizeAndTruncatedPixelsClampSafely() {
        val colorTable = IntArray(256) { if (it == 0) TRANSPARENT else RED }
        val zeroSampleDest = IntArray(4) { WHITE }
        val frame4x4 =
            CoreGifFrame().apply {
                iw = 4
                ih = 4
            }

        GifScratchBlitter.clearRectToBackground(
            dest = zeroSampleDest,
            downsampledWidth = 2,
            downsampledHeight = 2,
            sampleSize = 0,
            fillColor = BLUE,
            previousFrame = frame4x4,
        )
        assertTrue(zeroSampleDest.all { it == WHITE })
        assertFalse(
            GifScratchBlitter.copyIntoScratchRobust(
                GifScratchBlitter.Target(
                    dest = zeroSampleDest,
                    pixels = byteArrayOf(1, 1, 1, 1),
                    colorTable = colorTable,
                    width = 2,
                    height = 2,
                    sampleSize = 0,
                ),
                frame4x4,
                isFirstFrame = true,
                isFirstFrameTransparent = null,
            )
        )

        val shortPixelsDest = IntArray(4)
        GifScratchBlitter.copyIntoScratchRobust(
            GifScratchBlitter.Target(
                dest = shortPixelsDest,
                pixels = byteArrayOf(1, 1, 1, 1, 1, 1),
                colorTable = colorTable,
                width = 2,
                height = 2,
                sampleSize = 2,
            ),
            frame4x4,
            isFirstFrame = true,
            isFirstFrameTransparent = null,
        )
        assertEquals(listOf(RED, RED, 0, 0), shortPixelsDest.toList())
    }

    @Test
    public fun oversizedDimensionsAndSmallDestClampWithoutOverflow() {
        val colorTable = IntArray(256) { if (it == 0) TRANSPARENT else RED }
        val tinyDest = IntArray(2)
        val hugeFrame =
            CoreGifFrame().apply {
                ix = -100_000
                iy = -100_000
                iw = 200_008
                ih = 200_008
                interlace = true
            }
        val pixels = byteArrayOf(1, 1, 1, 1)

        GifScratchBlitter.copyIntoScratchRobust(
            GifScratchBlitter.Target(tinyDest, pixels, colorTable, 100_000, 100_000, 2),
            hugeFrame,
            isFirstFrame = false,
            isFirstFrameTransparent = false,
        )
        GifScratchBlitter.copyIntoScratchFast(
            GifScratchBlitter.Target(tinyDest, pixels, colorTable, 100_000, 100_000, 1),
            hugeFrame,
            isFirstFrame = false,
            isFirstFrameTransparent = false,
        )
        GifScratchBlitter.clearRectToBackground(
            dest = tinyDest,
            downsampledWidth = 100_000,
            downsampledHeight = 100_000,
            sampleSize = 2,
            fillColor = BLUE,
            previousFrame = hugeFrame,
        )
        assertEquals(2, tinyDest.size)
    }

    @Test
    public fun transparentPaletteIndex255WorksAcrossAllBlitPaths() {
        val palette256 = IntArray(256) { GREEN }
        palette256[255] = TRANSPARENT
        val pixels = byteArrayOf(-1, -1, 1, 1, -1, -1, 1, 1)

        val downsampledDest = IntArray(2) { WHITE }
        assertTrue(
            GifScratchBlitter.copyIntoScratchRobust(
                GifScratchBlitter.Target(downsampledDest, pixels, palette256, 2, 1, 2),
                CoreGifFrame().apply {
                    iw = 4
                    ih = 2
                    interlace = true
                },
                isFirstFrame = true,
                isFirstFrameTransparent = null,
            )
        )
        assertEquals(listOf(WHITE, GREEN), downsampledDest.toList())

        for (interlaced in booleanArrayOf(false, true)) {
            val dest = IntArray(8) { WHITE }
            val frame =
                CoreGifFrame().apply {
                    iw = 4
                    ih = 2
                    interlace = interlaced
                }
            val target = GifScratchBlitter.Target(dest, pixels, palette256, 4, 2, 1)
            val result =
                if (interlaced) {
                    GifScratchBlitter.copyIntoScratchRobust(target, frame, true, null)
                } else {
                    GifScratchBlitter.copyIntoScratchFast(target, frame, true, null)
                }
            assertTrue(result)
            val expectedDest = listOf(WHITE, WHITE, GREEN, GREEN, WHITE, WHITE, GREEN, GREEN)
            assertEquals(expectedDest, dest.toList())
        }
    }

    @Test
    public fun interlacedDownsampledMultiFrameDisposalMatchesNonInterlaced() {
        val palette = intArrayOf(TRANSPARENT, RED, GREEN, BLUE, WHITE)
        val f0Linear = ByteArray(8 * 8) { idx -> (1 + ((idx / 8 + idx % 8) % 4)).toByte() }
        val f1Linear = ByteArray(4 * 4) { idx -> if (idx % 2 == 0) 0 else 2 }
        val f2Linear = ByteArray(4 * 4) { 3 }

        val normalGif =
            buildMultiFrameDisposalGif(palette, f0Linear, f1Linear, f2Linear, interlace = false)
        val interlacedGif =
            buildMultiFrameDisposalGif(
                palette,
                interlaceRows(f0Linear, 8, 8),
                interlaceRows(f1Linear, 4, 4),
                interlaceRows(f2Linear, 4, 4),
                interlace = true,
            )

        val normalDecoder =
            CoreGifDecoder(
                CoreGifHeaderParser().setData(normalGif).parseHeader(),
                normalGif,
                sampleSize = 2,
            )
        val interlacedDecoder =
            CoreGifDecoder(
                CoreGifHeaderParser().setData(interlacedGif).parseHeader(),
                interlacedGif,
                sampleSize = 2,
            )

        repeat(3) { frameIndex ->
            normalDecoder.advance()
            interlacedDecoder.advance()
            val expected = assertNotNull(normalDecoder.getNextFrame())
            val actual = assertNotNull(interlacedDecoder.getNextFrame())
            assertFramesEqual("multi-frame index=$frameIndex", expected, actual)
        }
        normalDecoder.clear()
        interlacedDecoder.clear()
    }

    private fun decodeSingleFrame(
        width: Int,
        height: Int,
        palette: IntArray,
        pixels: ByteArray,
        hasTransparency: Boolean,
        interlace: Boolean,
        sampleSize: Int,
    ): GifFrameBuffer {
        val gif = buildSingleFrameGif(width, height, palette, pixels, hasTransparency, interlace)
        val header = CoreGifHeaderParser().setData(gif).parseHeader()
        val decoder = CoreGifDecoder(header, gif, sampleSize = sampleSize)
        decoder.advance()
        val frame = assertNotNull(decoder.getNextFrame())
        decoder.clear()
        return frame
    }

    private fun assertInterlacedMatchesNonInterlaced(
        width: Int,
        height: Int,
        sampleSize: Int,
        palette: IntArray,
        linearPixels: ByteArray,
        hasTransparency: Boolean,
    ) {
        val expected =
            decodeSingleFrame(
                width,
                height,
                palette,
                linearPixels,
                hasTransparency,
                interlace = false,
                sampleSize = sampleSize,
            )
        val actual =
            decodeSingleFrame(
                width,
                height,
                palette,
                interlaceRows(linearPixels, width, height),
                hasTransparency,
                interlace = true,
                sampleSize = sampleSize,
            )
        assertFramesEqual("${width}x$height sample=$sampleSize", expected, actual)
        assertEquals(expected.hasAlpha, actual.hasAlpha)
    }

    private fun buildMultiFrameDisposalGif(
        palette: IntArray,
        f0Pixels: ByteArray,
        f1Pixels: ByteArray,
        f2Pixels: ByteArray,
        interlace: Boolean,
    ): ByteArray {
        val buf = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(buf, 8, 8, hasGct = true, gctSizeExponent = 2)
        GifBytesTestUtil.writeRgbColorTable(buf, palette + IntArray(8 - palette.size))
        GifBytesTestUtil.writeGraphicsControlExtension(
            buf,
            delayTime = 10,
            disposalMethod = CoreGifFrame.DISPOSAL_NONE,
            hasTransparency = true,
            transparentIndex = 0,
        )
        GifBytesTestUtil.writeImageDescriptor(buf, 0, 0, 8, 8, false, 0, interlace = interlace)
        GifBytesTestUtil.writeLzwImageData(buf, minCodeSize = 3, f0Pixels)
        GifBytesTestUtil.writeGraphicsControlExtension(
            buf,
            delayTime = 10,
            disposalMethod = CoreGifFrame.DISPOSAL_PREVIOUS,
            hasTransparency = true,
            transparentIndex = 0,
        )
        GifBytesTestUtil.writeImageDescriptor(buf, 2, 2, 4, 4, false, 0, interlace = interlace)
        GifBytesTestUtil.writeLzwImageData(buf, minCodeSize = 3, f1Pixels)
        GifBytesTestUtil.writeGraphicsControlExtension(
            buf,
            delayTime = 10,
            disposalMethod = CoreGifFrame.DISPOSAL_BACKGROUND,
            hasTransparency = true,
            transparentIndex = 0,
        )
        GifBytesTestUtil.writeImageDescriptor(buf, 0, 0, 4, 4, false, 0, interlace = interlace)
        GifBytesTestUtil.writeLzwImageData(buf, minCodeSize = 3, f2Pixels)
        GifBytesTestUtil.writeTrailer(buf)
        return buf.readByteArray()
    }

    private fun buildSingleFrameGif(
        width: Int,
        height: Int,
        palette: IntArray,
        pixels: ByteArray,
        hasTransparency: Boolean,
        interlace: Boolean,
    ): ByteArray {
        var gctExp = 0
        var gctSize = 2
        while (gctSize < palette.size) {
            gctExp++
            gctSize *= 2
        }
        val minCodeSize = maxOf(2, gctExp + 1)
        val paddedPalette =
            if (palette.size == gctSize) palette else palette + IntArray(gctSize - palette.size)

        val buf = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(
            buf,
            width,
            height,
            hasGct = true,
            gctSizeExponent = gctExp,
        )
        GifBytesTestUtil.writeRgbColorTable(buf, paddedPalette)
        if (hasTransparency) {
            GifBytesTestUtil.writeGraphicsControlExtension(
                buf,
                delayTime = 10,
                disposalMethod = CoreGifFrame.DISPOSAL_NONE,
                hasTransparency = true,
                transparentIndex = 0,
            )
        }
        GifBytesTestUtil.writeImageDescriptor(buf, 0, 0, width, height, false, 0, interlace)
        GifBytesTestUtil.writeLzwImageData(buf, minCodeSize = minCodeSize, pixels)
        GifBytesTestUtil.writeTrailer(buf)
        return buf.readByteArray()
    }

    private fun interlaceRows(linearPixels: ByteArray, width: Int, height: Int): ByteArray {
        val interlaced = ByteArray(linearPixels.size)
        val starts = intArrayOf(0, 4, 2, 1)
        val steps = intArrayOf(8, 8, 4, 2)
        var dstRow = 0
        for (pass in 0 until 4) {
            var y = starts[pass]
            while (y < height) {
                linearPixels.copyInto(
                    destination = interlaced,
                    destinationOffset = dstRow * width,
                    startIndex = y * width,
                    endIndex = y * width + width,
                )
                dstRow++
                y += steps[pass]
            }
        }
        return interlaced
    }

    private fun assertFramesEqual(label: String, expected: GifFrameBuffer, actual: GifFrameBuffer) {
        assertEquals(expected.width, actual.width, "$label width mismatch")
        assertEquals(expected.height, actual.height, "$label height mismatch")
        for (y in 0 until expected.height) {
            for (x in 0 until expected.width) {
                assertEquals(
                    expected.getPixel(x, y),
                    actual.getPixel(x, y),
                    "$label pixel mismatch at ($x, $y)",
                )
            }
        }
    }

    private companion object {
        private const val TRANSPARENT = 0x00000000
        private const val RED = 0xFFFF0000.toInt()
        private const val GREEN = 0xFF00FF00.toInt()
        private const val BLUE = 0xFF0000FF.toInt()
        private const val WHITE = 0xFFFFFFFF.toInt()
    }
}
