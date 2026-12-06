package com.bumptech.glide.core.gifdecoder

import com.bumptech.glide.core.loadRepoFixture
import java.awt.image.BufferedImage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class JvmGifImageAdapterTest {
    @Test
    fun adaptsTransparentAndOpaqueGifFrameBuffersPreservingPixelsAndImageType() {
        val pixels = intArrayOf(COLOR_RED, COLOR_GREEN, COLOR_BLUE, COLOR_TRANSPARENT)
        val alphaFrame =
            GifFrameBuffer(width = FRAME_DIM, height = FRAME_DIM, pixels = pixels, hasAlpha = true)

        val buffered = JvmGifImageAdapter.toBufferedImage(alphaFrame)
        assertEquals(FRAME_DIM, buffered.width)
        assertEquals(FRAME_DIM, buffered.height)
        assertEquals(BufferedImage.TYPE_INT_ARGB, buffered.type)
        assertEquals(COLOR_RED, buffered.getRGB(0, 0))
        assertEquals(COLOR_GREEN, buffered.getRGB(1, 0))
        assertEquals(COLOR_BLUE, buffered.getRGB(0, 1))
        assertEquals(COLOR_TRANSPARENT, buffered.getRGB(1, 1))

        val platformImage = alphaFrame.toJvmPlatformImage()
        assertEquals(FRAME_DIM, platformImage.width)
        assertEquals(FRAME_DIM, platformImage.height)
        assertEquals(FRAME_DIM * FRAME_DIM * ARGB_BYTES_PER_PIXEL, platformImage.byteSize)
        assertEquals(COLOR_GREEN, platformImage.toBufferedImage().getRGB(1, 0))

        val opaqueFrame =
            GifFrameBuffer(
                width = 1,
                height = 1,
                pixels = intArrayOf(COLOR_YELLOW),
                hasAlpha = false,
            )
        var recycleCount = 0
        val opaqueRes = JvmGifImageAdapter.toResource(opaqueFrame) { recycleCount++ }
        val opaqueBuffered = opaqueRes.get().toBufferedImage()
        assertEquals(BufferedImage.TYPE_INT_RGB, opaqueBuffered.type)
        assertEquals(COLOR_YELLOW, opaqueBuffered.getRGB(0, 0))

        opaqueRes.recycle()
        opaqueRes.recycle()
        assertEquals(1, recycleCount)
    }

    @Test
    fun rejectsInvalidDimensionsAndUndersizedBuffers() {
        val zeroDims =
            GifFrameBuffer(width = 0, height = FRAME_DIM, pixels = IntArray(0), hasAlpha = false)
        assertFailsWith<IllegalArgumentException> { JvmGifImageAdapter.toBufferedImage(zeroDims) }

        val shortBuffer =
            GifFrameBuffer(
                width = FRAME_DIM,
                height = FRAME_DIM,
                pixels = IntArray(UNDERSIZED_PIXEL_COUNT),
                hasAlpha = false,
            )
        assertFailsWith<IllegalArgumentException> {
            JvmGifImageAdapter.toBufferedImage(shortBuffer)
        }
    }

    @Test
    fun decodesRealAnimatedGifFixturesThroughCoreGifDecoder() {
        val fixtures =
            listOf(
                "library/test/src/test/resources/test.gif",
                "third_party/gif_decoder/src/test/resources/transparent_disposal_background.gif",
                "third_party/gif_decoder/src/test/resources/white_black_row.gif",
            )

        for (fixturePath in fixtures) {
            val bytes = loadRepoFixture(fixturePath)
            val header = CoreGifHeaderParser().setData(bytes).parseHeader()
            assertEquals(CoreGifDecoder.STATUS_OK, header.status, "Header error for $fixturePath")
            assertTrue(header.frameCount > 0, "Expected frames in $fixturePath")

            val decoder = CoreGifDecoder(header = header, rawData = bytes)
            val framesToDecode = minOf(header.frameCount, MAX_FRAMES_TO_CHECK)
            for (frameIndex in 0 until framesToDecode) {
                decoder.advance()
                val image =
                    assertNotNull(
                        JvmGifImageAdapter.decodeNextFrame(decoder),
                        "Frame $frameIndex was null for $fixturePath",
                    )
                assertEquals(header.width, image.width)
                assertEquals(header.height, image.height)
                assertTrue(image.byteSize >= header.width * header.height * ARGB_BYTES_PER_PIXEL)
                image.toBufferedImage().flush()
            }
            decoder.clear()
        }
    }

    private companion object {
        private const val FRAME_DIM = 2
        private const val ARGB_BYTES_PER_PIXEL = 4
        private const val UNDERSIZED_PIXEL_COUNT = 3
        private const val MAX_FRAMES_TO_CHECK = 3
        private const val COLOR_RED = 0xFFFF0000.toInt()
        private const val COLOR_GREEN = 0xFF00FF00.toInt()
        private const val COLOR_BLUE = 0xFF0000FF.toInt()
        private const val COLOR_YELLOW = 0xFFFFFF00.toInt()
        private const val COLOR_TRANSPARENT = 0x00000000
    }
}
