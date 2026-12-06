package com.bumptech.glide.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.ShapeDrawable
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.signature.CoreObjectKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AndroidPlatformImageTest {
    @Test
    fun bitmapImageMeasuresLiveBitmapAndKeepsStableByteSizeAfterRecycle() {
        val bitmap = Bitmap.createBitmap(BMP_WIDTH, BMP_HEIGHT, Bitmap.Config.ARGB_8888)
        val expectedBytes = getBitmapByteSize(bitmap)
        assertEquals(BMP_WIDTH * BMP_HEIGHT * ARGB_BYTES_PER_PIXEL, expectedBytes)

        val image = AndroidPlatformImage.BitmapImage(bitmap)
        assertEquals(BMP_WIDTH, image.width)
        assertEquals(BMP_HEIGHT, image.height)
        assertEquals(expectedBytes, image.byteSize)

        val cache = LruCoreMemoryCache(CACHE_CAPACITY_BYTES)
        val key = CoreObjectKey("bmp-key")
        val resource = AndroidPlatformImageResource(image)
        cache.put(key, resource)
        assertEquals(expectedBytes.toLong(), cache.currentSize)

        // Recycle underlying bitmap while cached: byteSize must remain identical so cache
        // accounting never drifts or throws on removal/eviction.
        bitmap.recycle()
        assertTrue(bitmap.isRecycled)
        assertEquals(expectedBytes, image.byteSize)
        assertEquals(expectedBytes, resource.size)

        val removed = cache.remove(key)
        assertEquals(resource, removed)
        assertEquals(0L, cache.currentSize)
    }

    @Test
    fun getBitmapByteSizeThrowsIllegalStateExceptionForRecycledBitmap() {
        val bitmap = Bitmap.createBitmap(SMALL_DIM, SMALL_DIM, Bitmap.Config.ARGB_8888)
        bitmap.recycle()

        assertThrows(IllegalStateException::class.java) { getBitmapByteSize(bitmap) }
    }

    @Test
    fun bitmapImageWrapsAlreadyRecycledBitmapSafelyWithoutThrowing() {
        val bitmap = Bitmap.createBitmap(RECYCLED_WIDTH, RECYCLED_HEIGHT, Bitmap.Config.RGB_565)
        bitmap.recycle()

        val image = AndroidPlatformImage.BitmapImage(bitmap)
        assertTrue(image.byteSize >= 1)
    }

    @Test
    fun drawableImageSupportsBitmapDrawableAndNonBitmapDrawable() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bitmap = Bitmap.createBitmap(DRAWABLE_BMP_WIDTH, BMP_HEIGHT, Bitmap.Config.ARGB_8888)
        val bitmapDrawable = BitmapDrawable(context.resources, bitmap)
        val expectedDrawableBytes = DRAWABLE_BMP_WIDTH * BMP_HEIGHT * ARGB_BYTES_PER_PIXEL

        val bmpDrawableImage = AndroidPlatformImage.DrawableImage(bitmapDrawable)
        assertEquals(DRAWABLE_BMP_WIDTH, bmpDrawableImage.width)
        assertEquals(BMP_HEIGHT, bmpDrawableImage.height)
        assertEquals(expectedDrawableBytes, bmpDrawableImage.byteSize)

        // Stable after bitmap recycle.
        bitmap.recycle()
        assertEquals(expectedDrawableBytes, bmpDrawableImage.byteSize)

        // Non-BitmapDrawable with intrinsic bounds.
        val shapeDrawable =
            ShapeDrawable().apply {
                intrinsicWidth = SHAPE_WIDTH
                intrinsicHeight = SHAPE_HEIGHT
            }
        val shapeImage = AndroidPlatformImage.DrawableImage(shapeDrawable)
        assertEquals(SHAPE_WIDTH, shapeImage.width)
        assertEquals(SHAPE_HEIGHT, shapeImage.height)
        assertEquals(SHAPE_WIDTH * SHAPE_HEIGHT * ARGB_BYTES_PER_PIXEL, shapeImage.byteSize)

        // Non-BitmapDrawable with negative intrinsic bounds (ColorDrawable).
        val colorImage = AndroidPlatformImage.DrawableImage(ColorDrawable(Color.RED))
        assertEquals(0, colorImage.width)
        assertEquals(0, colorImage.height)
        assertTrue(colorImage.byteSize >= 1)
    }

    @Test
    fun androidPlatformImageResourceRecyclesOnceAndHonorsCustomCallback() {
        val defaultBitmap = Bitmap.createBitmap(TINY_DIM, TINY_DIM, Bitmap.Config.ARGB_8888)
        val defaultResource =
            AndroidPlatformImageResource(AndroidPlatformImage.BitmapImage(defaultBitmap))
        assertFalse(defaultBitmap.isRecycled)
        defaultResource.recycle()
        assertTrue(defaultBitmap.isRecycled)
        defaultResource.recycle()

        val customBitmap = Bitmap.createBitmap(TINY_DIM, TINY_DIM, Bitmap.Config.ARGB_8888)
        var callbackCount = 0
        val customResource =
            AndroidPlatformImageResource(AndroidPlatformImage.BitmapImage(customBitmap)) {
                callbackCount++
            }
        customResource.recycle()
        customResource.recycle()
        assertEquals(1, callbackCount)
        assertFalse(customBitmap.isRecycled)
        customBitmap.recycle()
    }

    private companion object {
        private const val CACHE_CAPACITY_BYTES = 1024L * 1024L
        private const val ARGB_BYTES_PER_PIXEL = 4
        private const val BMP_WIDTH = 16
        private const val BMP_HEIGHT = 10
        private const val DRAWABLE_BMP_WIDTH = 20
        private const val SHAPE_WIDTH = 30
        private const val SHAPE_HEIGHT = 15
        private const val RECYCLED_WIDTH = 12
        private const val RECYCLED_HEIGHT = 6
        private const val SMALL_DIM = 8
        private const val TINY_DIM = 4
    }
}
