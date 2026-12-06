package com.bumptech.glide.core.gifdecoder

import android.graphics.Bitmap
import android.graphics.Color
import com.bumptech.glide.core.AndroidPlatformImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AndroidGifBitmapBridgeTest {
    @Test
    fun toBitmapAndPlatformImagePreserveDimensionsConfigAlphaAndPixels() {
        val pixels = intArrayOf(Color.RED, Color.GREEN, Color.BLUE, Color.TRANSPARENT)
        val frame =
            GifFrameBuffer(width = FRAME_DIM, height = FRAME_DIM, pixels = pixels, hasAlpha = true)

        val bitmap = AndroidGifBitmapBridge.toBitmap(frame)
        assertEquals(FRAME_DIM, bitmap.width)
        assertEquals(FRAME_DIM, bitmap.height)
        assertEquals(Bitmap.Config.ARGB_8888, bitmap.config)
        assertTrue(bitmap.hasAlpha())
        assertEquals(Color.RED, bitmap.getPixel(0, 0))
        assertEquals(Color.GREEN, bitmap.getPixel(1, 0))
        assertEquals(Color.BLUE, bitmap.getPixel(0, 1))
        assertEquals(Color.TRANSPARENT, bitmap.getPixel(1, 1))
        bitmap.recycle()

        val platformImage: AndroidPlatformImage.BitmapImage = frame.toAndroidPlatformImage()
        assertEquals(FRAME_DIM, platformImage.width)
        assertEquals(FRAME_DIM, platformImage.height)
        assertEquals(FRAME_DIM * FRAME_DIM * ARGB_BYTES_PER_PIXEL, platformImage.byteSize)
        assertEquals(Color.GREEN, platformImage.bitmap.getPixel(1, 0))
        platformImage.bitmap.recycle()

        val opaqueFrame =
            GifFrameBuffer(
                width = 1,
                height = 1,
                pixels = intArrayOf(Color.YELLOW),
                hasAlpha = false,
            )
        val opaqueResource = AndroidGifBitmapBridge.toResource(opaqueFrame)
        val opaqueImage = opaqueResource.get() as AndroidPlatformImage.BitmapImage
        assertFalse(opaqueImage.bitmap.hasAlpha())
        assertEquals(Color.YELLOW, opaqueImage.bitmap.getPixel(0, 0))
        opaqueResource.recycle()
        assertTrue(opaqueImage.bitmap.isRecycled)
    }

    @Test
    fun toBitmapRejectsInvalidDimensionsOrUndersizedPixelBuffer() {
        val emptyDims =
            GifFrameBuffer(width = 0, height = FRAME_DIM, pixels = IntArray(0), hasAlpha = false)
        assertThrows(IllegalArgumentException::class.java) {
            AndroidGifBitmapBridge.toBitmap(emptyDims)
        }

        val shortBuffer =
            GifFrameBuffer(
                width = FRAME_DIM,
                height = FRAME_DIM,
                pixels = IntArray(UNDERSIZED_PIXEL_COUNT),
                hasAlpha = false,
            )
        assertThrows(IllegalArgumentException::class.java) {
            AndroidGifBitmapBridge.toBitmap(shortBuffer)
        }
    }

    private companion object {
        private const val FRAME_DIM = 2
        private const val ARGB_BYTES_PER_PIXEL = 4
        private const val UNDERSIZED_PIXEL_COUNT = 3
    }
}
