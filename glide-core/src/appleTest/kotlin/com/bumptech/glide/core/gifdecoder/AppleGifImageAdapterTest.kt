package com.bumptech.glide.core.gifdecoder

import com.bumptech.glide.core.loadRepoFixture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AppleGifImageAdapterTest {
    @Test
    fun adaptsTransparentAndOpaqueFramesWithStableByteSizeAndIdempotentRecycle() {
        val pixels = intArrayOf(COLOR_RED, COLOR_GREEN, COLOR_BLUE, COLOR_TRANSPARENT)
        val alphaFrame =
            GifFrameBuffer(width = FRAME_DIM, height = FRAME_DIM, pixels = pixels, hasAlpha = true)

        val image = alphaFrame.toApplePlatformImage()
        assertEquals(FRAME_DIM, image.width)
        assertEquals(FRAME_DIM, image.height)
        assertTrue(image.byteSize >= FRAME_DIM * FRAME_DIM * BYTES_PER_PIXEL)
        val savedSize = image.byteSize
        assertFalse(image.isRecycled)
        image.recycle()
        image.recycle()
        assertTrue(image.isRecycled)
        assertEquals(savedSize, image.byteSize)

        val opaqueFrame =
            GifFrameBuffer(
                width = 1,
                height = 1,
                pixels = intArrayOf(COLOR_YELLOW),
                hasAlpha = false,
            )
        var recycleCount = 0
        val resource =
            AppleGifImageAdapter.toResource(opaqueFrame) { img ->
                recycleCount++
                img.recycle()
            }
        assertEquals(1, resource.get().width)
        assertEquals(1, resource.get().height)
        resource.recycle()
        resource.recycle()
        assertEquals(1, recycleCount)
        assertTrue(resource.get().isRecycled)
    }

    @Test
    fun rejectsInvalidDimensionsAndUndersizedBuffers() {
        val zeroDims =
            GifFrameBuffer(width = 0, height = FRAME_DIM, pixels = IntArray(0), hasAlpha = false)
        assertFailsWith<IllegalArgumentException> { AppleGifImageAdapter.toPlatformImage(zeroDims) }

        val shortBuffer =
            GifFrameBuffer(
                width = FRAME_DIM,
                height = FRAME_DIM,
                pixels = IntArray(UNDERSIZED_PIXEL_COUNT),
                hasAlpha = false,
            )
        assertFailsWith<IllegalArgumentException> {
            AppleGifImageAdapter.toPlatformImage(shortBuffer)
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
                        AppleGifImageAdapter.decodeNextFrame(decoder),
                        "Frame $frameIndex was null for $fixturePath",
                    )
                assertEquals(header.width, image.width)
                assertEquals(header.height, image.height)
                assertTrue(image.byteSize >= header.width * header.height * BYTES_PER_PIXEL)
                image.recycle()
            }
            decoder.clear()
        }
    }

    private companion object {
        private const val FRAME_DIM = 2
        private const val BYTES_PER_PIXEL = 4
        private const val UNDERSIZED_PIXEL_COUNT = 3
        private const val MAX_FRAMES_TO_CHECK = 3
        private const val COLOR_RED = 0xFFFF0000.toInt()
        private const val COLOR_GREEN = 0xFF00FF00.toInt()
        private const val COLOR_BLUE = 0xFF0000FF.toInt()
        private const val COLOR_YELLOW = 0xFFFFFF00.toInt()
        private const val COLOR_TRANSPARENT = 0x00000000
    }
}
