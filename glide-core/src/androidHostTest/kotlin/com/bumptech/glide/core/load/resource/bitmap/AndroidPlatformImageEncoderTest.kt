package com.bumptech.glide.core.load.resource.bitmap

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.AndroidPlatformImageResource
import com.bumptech.glide.core.load.CoreEncodeStrategy
import com.bumptech.glide.core.load.CoreImageType
import com.bumptech.glide.core.load.CoreOptions
import java.io.ByteArrayOutputStream
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
class AndroidPlatformImageEncoderTest {
    private val encoder = AndroidPlatformImageEncoder()
    private val headerParser = CoreDefaultImageHeaderParser()

    @Test
    fun encodeStrategyIsTransformed() {
        assertEquals(CoreEncodeStrategy.TRANSFORMED, encoder.getEncodeStrategy(CoreOptions()))
    }

    @Test
    fun encodesAlphaBitmapAsPngAndOpaqueBitmapAsJpegAndHonorsOptions() {
        val alphaBitmap = Bitmap.createBitmap(DIM, DIM, Bitmap.Config.ARGB_8888)
        alphaBitmap.setHasAlpha(true)
        alphaBitmap.eraseColor(Color.argb(HALF_ALPHA, CHANNEL_MAX, 0, 0))
        val alphaBuffer = Buffer()
        assertTrue(
            encoder.encode(
                AndroidPlatformImageResource(AndroidPlatformImage.BitmapImage(alphaBitmap)),
                alphaBuffer,
                CoreOptions(),
            )
        )
        assertTrue(alphaBuffer.isOpen)
        val alphaBytes = alphaBuffer.readByteArray()
        assertEquals(CoreImageType.PNG_A, headerParser.getType(alphaBytes))
        val decodedAlpha = BitmapFactory.decodeByteArray(alphaBytes, 0, alphaBytes.size)
        assertNotNull(decodedAlpha)
        assertEquals(DIM, decodedAlpha.width)
        assertEquals(Color.argb(HALF_ALPHA, CHANNEL_MAX, 0, 0), decodedAlpha.getPixel(0, 0))
        decodedAlpha.recycle()
        alphaBitmap.recycle()

        val opaqueBitmap = Bitmap.createBitmap(DIM, DIM, Bitmap.Config.ARGB_8888)
        opaqueBitmap.setHasAlpha(false)
        opaqueBitmap.eraseColor(Color.BLUE)
        val jpegBuffer = Buffer()
        assertTrue(
            encoder.encode(
                AndroidPlatformImageResource(AndroidPlatformImage.BitmapImage(opaqueBitmap)),
                jpegBuffer,
                CoreOptions(),
            )
        )
        assertTrue(jpegBuffer.isOpen)
        val jpegBytes = jpegBuffer.readByteArray()
        assertEquals(CoreImageType.JPEG, headerParser.getType(jpegBytes))

        val customOptions =
            CoreOptions()
                .set(AndroidPlatformImageEncoder.COMPRESSION_FORMAT, Bitmap.CompressFormat.PNG)
                .set(AndroidPlatformImageEncoder.COMPRESSION_QUALITY, LOW_QUALITY)
        val customBuffer = Buffer()
        assertTrue(
            encoder.encode(
                AndroidPlatformImageResource(AndroidPlatformImage.BitmapImage(opaqueBitmap)),
                customBuffer,
                customOptions,
            )
        )
        val expectedOut = ByteArrayOutputStream()
        opaqueBitmap.compress(Bitmap.CompressFormat.PNG, LOW_QUALITY, expectedOut)
        assertArrayEquals(expectedOut.toByteArray(), customBuffer.readByteArray())
        opaqueBitmap.recycle()
    }

    @Test
    fun handlesDrawableImageAndRecycledBitmapSafely() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bitmap = Bitmap.createBitmap(DIM, DIM, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.GREEN)
        val drawableRes =
            AndroidPlatformImageResource(
                AndroidPlatformImage.DrawableImage(BitmapDrawable(context.resources, bitmap))
            )
        val drawableBuffer = Buffer()
        assertTrue(encoder.encode(drawableRes, drawableBuffer, CoreOptions()))
        assertTrue(drawableBuffer.size > 0L)
        bitmap.recycle()

        val recycledBuffer = Buffer()
        assertFalse(
            encoder.encode(
                AndroidPlatformImageResource(AndroidPlatformImage.BitmapImage(bitmap)),
                recycledBuffer,
                CoreOptions(),
            )
        )
        assertEquals(0L, recycledBuffer.size)

        val colorDrawableRes =
            AndroidPlatformImageResource(
                AndroidPlatformImage.DrawableImage(ColorDrawable(Color.RED))
            )
        val colorBuffer = Buffer()
        assertFalse(encoder.encode(colorDrawableRes, colorBuffer, CoreOptions()))
        assertEquals(0L, colorBuffer.size)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.LEGACY)
    fun copiesHardwareBitmapToSoftwareRecyclesTempCopyAndHandlesCopyFailuresSafely() {
        val hardwareBitmap = Bitmap.createBitmap(DIM, DIM, Bitmap.Config.HARDWARE)
        assertNotNull(hardwareBitmap)
        assertEquals(Bitmap.Config.HARDWARE, hardwareBitmap.config)

        // 1. Default copier in LEGACY shadow must never throw even if shadow copy fails/nulls.
        val defaultBuffer = Buffer()
        val defaultEncoded =
            encoder.encode(
                AndroidPlatformImageResource(AndroidPlatformImage.BitmapImage(hardwareBitmap)),
                defaultBuffer,
                CoreOptions(),
            )
        assertFalse(hardwareBitmap.isRecycled)
        assertTrue(defaultBuffer.isOpen)
        if (!defaultEncoded) {
            assertEquals(0L, defaultBuffer.size)
        }

        // 2. When software copy succeeds (as on API 26+ devices), compresses copy and recycles it.
        val softwareCopy = Bitmap.createBitmap(DIM, DIM, Bitmap.Config.ARGB_8888)
        softwareCopy.eraseColor(Color.CYAN)
        val copyingEncoder = AndroidPlatformImageEncoder { softwareCopy }
        val copyBuffer = Buffer()
        assertTrue(
            copyingEncoder.encode(
                AndroidPlatformImageResource(AndroidPlatformImage.BitmapImage(hardwareBitmap)),
                copyBuffer,
                CoreOptions(),
            )
        )
        assertTrue(copyBuffer.isOpen)
        assertTrue(copyBuffer.size > 0L)
        assertTrue("Temporary software copy must be recycled", softwareCopy.isRecycled)
        assertFalse("Original HARDWARE bitmap must remain live", hardwareBitmap.isRecycled)

        // 3. When hardware copy throws IllegalStateException / UnsupportedOperationException,
        // skips.
        val throwingEncoder = AndroidPlatformImageEncoder {
            throw IllegalStateException("GPU buffer unavailable")
        }
        val failBuffer = Buffer()
        assertFalse(
            throwingEncoder.encode(
                AndroidPlatformImageResource(AndroidPlatformImage.BitmapImage(hardwareBitmap)),
                failBuffer,
                CoreOptions(),
            )
        )
        assertTrue(failBuffer.isOpen)
        assertEquals(0L, failBuffer.size)
        hardwareBitmap.recycle()
    }

    private companion object {
        private const val DIM = 8
        private const val HALF_ALPHA = 128
        private const val CHANNEL_MAX = 255
        private const val LOW_QUALITY = 25
    }
}
