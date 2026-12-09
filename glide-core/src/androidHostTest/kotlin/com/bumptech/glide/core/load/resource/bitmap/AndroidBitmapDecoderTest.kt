package com.bumptech.glide.core.load.resource.bitmap

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.load.CoreImageType
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.engine.AndroidDecodePolicyHook
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.loadRepoFixture
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.withAndroidDefaults
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.assertNotNull
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@Suppress("TooManyFunctions")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class AndroidBitmapDecoderTest {
    private val headerParsers = listOf(CoreDefaultImageHeaderParser())
    private val arrayPool = CoreLruArrayPool()
    private val byteArrayDecoder = AndroidByteArrayBitmapDecoder(headerParsers, arrayPool)
    private val sourceDecoder = AndroidBufferedSourceBitmapDecoder(headerParsers, arrayPool)
    private val pathDecoder = AndroidPathBitmapDecoder(headerParsers, arrayPool)

    @Test
    fun hardwareConfigDecodesRealImagesAndHandlesExifSafely() {
        val pngBytes = createQuadrantPngBytes(SOURCE_256, SOURCE_256)
        val hardwareOpts = CoreOptions().set(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG, true)

        val byteRes =
            assertNotNull(byteArrayDecoder.decode(pngBytes, TARGET_90, TARGET_90, hardwareOpts))
        val decodedBmp = (byteRes.get() as AndroidPlatformImage.BitmapImage).bitmap
        assertEquals(TARGET_90, decodedBmp.width)
        assertEquals(TARGET_90, decodedBmp.height)
        // Robolectric host Skia has no AHardwareBuffer and falls back HARDWARE -> ARGB_8888,
        // while Android O+ devices decode into HARDWARE; both keep isMutable=false.
        assertTrue(
            "Expected HARDWARE or host-fallback ARGB_8888, got ${decodedBmp.config}",
            decodedBmp.config == Bitmap.Config.HARDWARE ||
                decodedBmp.config == Bitmap.Config.ARGB_8888,
        )
        assertFalse(decodedBmp.isMutable)
        byteRes.recycle()

        val rotatedJpegBytes = loadRepoFixture("exifsamples/Landscape_6.jpg")
        val rotatedOpts =
            CoreOptions()
                .set(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG, true)
                .set(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.FIT_CENTER)
        val rotatedRes =
            assertNotNull(
                sourceDecoder.decode(
                    Buffer().write(rotatedJpegBytes),
                    TARGET_100,
                    TARGET_100,
                    rotatedOpts,
                )
            )
        val rotatedBmp = (rotatedRes.get() as AndroidPlatformImage.BitmapImage).bitmap
        assertEquals(TARGET_100, rotatedBmp.width)
        assertEquals(FIT_CENTER_LANDSCAPE_H, rotatedBmp.height)
        assertNotEquals(Bitmap.Config.HARDWARE, rotatedBmp.config)
        rotatedRes.recycle()
    }

    @Test
    fun subPow2DownscalingProducesExactTargetDimensionsAcrossAllDecoders() {
        val png256 = createQuadrantPngBytes(SOURCE_256, SOURCE_256)
        val png127 = createQuadrantPngBytes(SOURCE_127, SOURCE_127)
        val fitCenterOpts =
            CoreOptions().set(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.FIT_CENTER)

        val byteRes90 =
            assertNotNull(byteArrayDecoder.decode(png256, TARGET_90, TARGET_90, fitCenterOpts))
        val bmp90 = (byteRes90.get() as AndroidPlatformImage.BitmapImage).bitmap
        assertEquals(TARGET_90, bmp90.width)
        assertEquals(TARGET_90, bmp90.height)
        assertTrue(byteRes90.size < POW2_128_ARGB_BYTES)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val drawable90 = BitmapDrawable(context.resources, bmp90)
        assertEquals(TARGET_90, drawable90.intrinsicWidth)
        assertEquals(TARGET_90, drawable90.intrinsicHeight)
        assertQuadrantColors(bmp90)
        byteRes90.recycle()

        val sourceRes90 =
            assertNotNull(
                sourceDecoder.decode(Buffer().write(png256), TARGET_90, TARGET_90, fitCenterOpts)
            )
        assertEquals(TARGET_90, sourceRes90.get().width)
        assertEquals(TARGET_90, sourceRes90.get().height)
        sourceRes90.recycle()

        assertPathSubPow2Decode(png127, fitCenterOpts)
    }

    private fun assertPathSubPow2Decode(png127: ByteArray, options: CoreOptions) {
        withTempPngFile(png127) { path ->
            val pathRes64 = assertNotNull(pathDecoder.decode(path, TARGET_64, TARGET_64, options))
            assertEquals(TARGET_64, pathRes64.get().width)
            assertEquals(TARGET_64, pathRes64.get().height)
            assertTrue(pathRes64.size < SOURCE_127_ARGB_BYTES / 2)
            pathRes64.recycle()
        }
    }

    @Test
    fun subPow2DownscalingMatchesAllSixStrategiesForJpegAndPng() {
        val jpeg320x240 = loadRepoFixture("exifsamples/Landscape_1.jpg")
        val png320x240 = createQuadrantPngBytes(LANDSCAPE_W, LANDSCAPE_H)
        val expectedByStrategy =
            listOf(
                CoreDownsampleStrategy.FIT_CENTER to (TARGET_100 to FIT_CENTER_LANDSCAPE_H),
                CoreDownsampleStrategy.CENTER_INSIDE to (TARGET_100 to FIT_CENTER_LANDSCAPE_H),
                CoreDownsampleStrategy.CENTER_OUTSIDE to (CENTER_OUTSIDE_LANDSCAPE_W to TARGET_100),
                CoreDownsampleStrategy.AT_LEAST to (HALF_LANDSCAPE_W to HALF_LANDSCAPE_H),
                CoreDownsampleStrategy.AT_MOST to (QUARTER_LANDSCAPE_W to QUARTER_LANDSCAPE_H),
                CoreDownsampleStrategy.NONE to (LANDSCAPE_W to LANDSCAPE_H),
            )
        for ((formatName, bytes) in listOf("JPEG" to jpeg320x240, "PNG" to png320x240)) {
            for ((strategy, expected) in expectedByStrategy) {
                val opts = CoreOptions().set(CoreDownsampleStrategy.OPTION, strategy)
                val res =
                    assertNotNull(byteArrayDecoder.decode(bytes, TARGET_100, TARGET_100, opts))
                assertEquals(
                    "$formatName $strategy width mismatch",
                    expected.first,
                    res.get().width,
                )
                assertEquals(
                    "$formatName $strategy height mismatch",
                    expected.second,
                    res.get().height,
                )
                res.recycle()
            }
        }
    }

    @Test
    fun subPow2DownscalingPreservesExifOrientation() {
        val fitCenterOpts =
            CoreOptions().set(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.FIT_CENTER)

        val rotatedLandscape =
            assertNotNull(
                byteArrayDecoder.decode(
                    loadRepoFixture("exifsamples/Landscape_6.jpg"),
                    TARGET_100,
                    TARGET_100,
                    fitCenterOpts,
                )
            )
        assertEquals(TARGET_100, rotatedLandscape.get().width)
        assertEquals(FIT_CENTER_LANDSCAPE_H, rotatedLandscape.get().height)
        rotatedLandscape.recycle()

        val rotatedPortrait =
            assertNotNull(
                byteArrayDecoder.decode(
                    loadRepoFixture("exifsamples/Portrait_6.jpg"),
                    TARGET_100,
                    TARGET_100,
                    fitCenterOpts,
                )
            )
        assertEquals(FIT_CENTER_LANDSCAPE_H, rotatedPortrait.get().width)
        assertEquals(TARGET_100, rotatedPortrait.get().height)
        rotatedPortrait.recycle()
    }

    @Test
    fun subPow2DownscalingPreservesSizeOriginal() {
        val png256 = createQuadrantPngBytes(SOURCE_256, SOURCE_256)
        val fitCenterOpts =
            CoreOptions().set(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.FIT_CENTER)
        val centerOutsideOpts =
            CoreOptions().set(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.CENTER_OUTSIDE)

        val originalRes =
            assertNotNull(
                byteArrayDecoder.decode(
                    png256,
                    CoreTarget.SIZE_ORIGINAL,
                    CoreTarget.SIZE_ORIGINAL,
                    fitCenterOpts,
                )
            )
        assertEquals(SOURCE_256, originalRes.get().width)
        assertEquals(SOURCE_256, originalRes.get().height)
        originalRes.recycle()

        val singleFitRes =
            assertNotNull(
                byteArrayDecoder.decode(png256, TARGET_90, CoreTarget.SIZE_ORIGINAL, fitCenterOpts)
            )
        assertEquals(TARGET_90, singleFitRes.get().width)
        assertEquals(TARGET_90, singleFitRes.get().height)
        singleFitRes.recycle()

        val singleOutsideRes =
            assertNotNull(
                byteArrayDecoder.decode(
                    png256,
                    TARGET_90,
                    CoreTarget.SIZE_ORIGINAL,
                    centerOutsideOpts,
                )
            )
        assertEquals(SOURCE_256, singleOutsideRes.get().width)
        assertEquals(SOURCE_256, singleOutsideRes.get().height)
        singleOutsideRes.recycle()
    }

    @Test
    fun upscalingGuardPreventsUpscalingAcrossAllStrategies() {
        val png100 = createQuadrantPngBytes(TARGET_100, TARGET_100)
        val png200x100 = createQuadrantPngBytes(WIDE_200, TARGET_100)
        val allStrategies =
            listOf(
                CoreDownsampleStrategy.FIT_CENTER,
                CoreDownsampleStrategy.CENTER_INSIDE,
                CoreDownsampleStrategy.CENTER_OUTSIDE,
                CoreDownsampleStrategy.AT_LEAST,
                CoreDownsampleStrategy.AT_MOST,
                CoreDownsampleStrategy.NONE,
            )
        for (strategy in allStrategies) {
            val opts = CoreOptions().set(CoreDownsampleStrategy.OPTION, strategy)
            val res = assertNotNull(byteArrayDecoder.decode(png100, TARGET_300, TARGET_300, opts))
            assertEquals("$strategy must not upscale width", TARGET_100, res.get().width)
            assertEquals("$strategy must not upscale height", TARGET_100, res.get().height)
            res.recycle()
        }

        val centerOutsideOpts =
            CoreOptions().set(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.CENTER_OUTSIDE)
        val asymmetricRes =
            assertNotNull(
                byteArrayDecoder.decode(png200x100, TARGET_150, TARGET_150, centerOutsideOpts)
            )
        assertEquals(WIDE_200, asymmetricRes.get().width)
        assertEquals(TARGET_100, asymmetricRes.get().height)
        asymmetricRes.recycle()
    }

    @Test
    fun drawableTranscoderPreservesIntrinsicDimensionsAfterSubPow2Decode() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val png256 = createQuadrantPngBytes(SOURCE_256, SOURCE_256)
        val glideCore =
            GlideCore.Builder()
                .withAndroidDefaults(
                    context = context,
                    diskCacheDirectoryName = "android_drawable_subpow2_${System.nanoTime()}",
                    registerMemoryPressureBridge = false,
                )
                .build()
        try {
            withTempPngFile(png256) { pngPath ->
                val result =
                    glideCore.execute(
                        ImageRequest.Builder(pngPath, Drawable::class)
                            .config {
                                override(TARGET_90, TARGET_90)
                                option(
                                    CoreDownsampleStrategy.OPTION,
                                    CoreDownsampleStrategy.FIT_CENTER,
                                )
                                diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                            }
                            .build()
                    )
                val success = result as GlideResult.Success<Drawable>
                assertEquals(TARGET_90, success.value.intrinsicWidth)
                assertEquals(TARGET_90, success.value.intrinsicHeight)
                success.release()
            }
        } finally {
            glideCore.clearDiskCache()
            glideCore.shutdown()
        }
    }

    @Test
    fun elongatedImagesClampMinorAxisToAtLeastOnePixelOnDensityScaling() {
        val samples =
            listOf(
                "2000x2" to createQuadrantPngBytes(ELONGATED_MAJOR_2000, ELONGATED_MINOR_2),
                "2x2000" to createQuadrantPngBytes(ELONGATED_MINOR_2, ELONGATED_MAJOR_2000),
                "2000x1" to createQuadrantPngBytes(ELONGATED_MAJOR_2000, ELONGATED_MINOR_1),
                "1x2000" to createQuadrantPngBytes(ELONGATED_MINOR_1, ELONGATED_MAJOR_2000),
            )
        val strategies =
            listOf(CoreDownsampleStrategy.FIT_CENTER, CoreDownsampleStrategy.CENTER_INSIDE)

        for (strategy in strategies) {
            val opts = CoreOptions().set(CoreDownsampleStrategy.OPTION, strategy)
            for ((label, bytes) in samples) {
                assertElongatedDecodeNonEmpty(label, bytes, strategy, opts)
            }
            withTempPngFile(samples[0].second) { path ->
                val pathRes =
                    assertNotNull(
                        pathDecoder.decode(path, TARGET_10, TARGET_10, opts),
                        "Path decode returned null for 2000x2 with $strategy",
                    )
                assertTrue(pathRes.get().width >= 1 && pathRes.get().height >= 1)
                pathRes.recycle()
            }
            assertElongatedDensityClamp(opts)
        }
    }

    private fun assertElongatedDecodeNonEmpty(
        label: String,
        bytes: ByteArray,
        strategy: CoreDownsampleStrategy,
        opts: CoreOptions,
    ) {
        val byteRes =
            assertNotNull(
                byteArrayDecoder.decode(bytes, TARGET_10, TARGET_10, opts),
                "ByteArray decode returned null for $label with $strategy",
            )
        val byteBmp = (byteRes.get() as AndroidPlatformImage.BitmapImage).bitmap
        assertTrue(
            "Expected width >= 1 for $label ($strategy), got ${byteBmp.width}",
            byteBmp.width >= 1,
        )
        assertTrue(
            "Expected height >= 1 for $label ($strategy), got ${byteBmp.height}",
            byteBmp.height >= 1,
        )
        byteRes.recycle()

        val sourceRes =
            assertNotNull(
                sourceDecoder.decode(Buffer().write(bytes), TARGET_10, TARGET_10, opts),
                "Source decode returned null for $label with $strategy",
            )
        val sourceBmp = (sourceRes.get() as AndroidPlatformImage.BitmapImage).bitmap
        assertTrue(sourceBmp.width >= 1 && sourceBmp.height >= 1)
        sourceRes.recycle()
    }

    private fun assertElongatedDensityClamp(opts: CoreOptions) {
        // Verify density ratio preserves >= 0.5px on the minor sampled axis for both PNG
        // (powerOfTwo 1000x1) and JPEG (powerOfTwo 125x2 at sampleSize=8).
        val pngOptions =
            AndroidBitmapDecoder.buildDecodeOptions(
                sourceWidth = ELONGATED_MAJOR_2000,
                sourceHeight = ELONGATED_MINOR_2,
                requestedWidth = TARGET_10,
                requestedHeight = TARGET_10,
                orientation = 1,
                hasAlpha = true,
                imageType = CoreImageType.PNG_A,
                options = opts,
            )
        assertTrue(pngOptions.inScaled)
        val pngRatio = pngOptions.inTargetDensity.toDouble() / pngOptions.inDensity.toDouble()
        assertTrue(
            "Expected PNG density ratio >= 0.5 for 1px minor axis, got $pngRatio",
            pngRatio >= MIN_HALF_PIXEL_THRESHOLD,
        )

        val jpegOptions =
            AndroidBitmapDecoder.buildDecodeOptions(
                sourceWidth = SOURCE_1000,
                sourceHeight = TARGET_10,
                requestedWidth = TARGET_10,
                requestedHeight = TARGET_10,
                orientation = 1,
                hasAlpha = false,
                imageType = CoreImageType.JPEG,
                options = opts,
            )
        assertTrue(jpegOptions.inScaled)
        val jpegRatio = jpegOptions.inTargetDensity.toDouble() / jpegOptions.inDensity.toDouble()
        assertTrue(
            "Expected JPEG 2px minor axis scaled >= 0.5px, got ${jpegRatio * 2}",
            jpegRatio * 2 >= MIN_HALF_PIXEL_THRESHOLD,
        )
    }

    private inline fun <T> withTempPngFile(bytes: ByteArray, block: (okio.Path) -> T): T {
        val tempFile = File.createTempFile("glide-android-test-", ".png")
        return try {
            tempFile.writeBytes(bytes)
            block(tempFile.toOkioPath())
        } finally {
            tempFile.delete()
        }
    }

    private fun assertQuadrantColors(bitmap: Bitmap) {
        val q1 = bitmap.width / QUARTER_DIVISOR
        val q3 = (bitmap.width * THREE_QUARTERS_NUMERATOR) / QUARTER_DIVISOR
        assertEquals(Color.RED, bitmap.getPixel(q1, q1))
        assertEquals(Color.GREEN, bitmap.getPixel(q3, q1))
        assertEquals(Color.BLUE, bitmap.getPixel(q1, q3))
        assertEquals(Color.YELLOW, bitmap.getPixel(q3, q3))
    }

    private fun createQuadrantPngBytes(width: Int, height: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val halfW = width / 2f
        val halfH = height / 2f
        val paint = Paint()
        paint.color = Color.RED
        canvas.drawRect(0f, 0f, halfW, halfH, paint)
        paint.color = Color.GREEN
        canvas.drawRect(halfW, 0f, width.toFloat(), halfH, paint)
        paint.color = Color.BLUE
        canvas.drawRect(0f, halfH, halfW, height.toFloat(), paint)
        paint.color = Color.YELLOW
        canvas.drawRect(halfW, halfH, width.toFloat(), height.toFloat(), paint)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private companion object {
        private const val SOURCE_256 = 256
        private const val SOURCE_127 = 127
        private const val LANDSCAPE_W = 320
        private const val LANDSCAPE_H = 240
        private const val HALF_LANDSCAPE_W = 160
        private const val HALF_LANDSCAPE_H = 120
        private const val QUARTER_LANDSCAPE_W = 80
        private const val QUARTER_LANDSCAPE_H = 60
        private const val FIT_CENTER_LANDSCAPE_H = 75
        private const val CENTER_OUTSIDE_LANDSCAPE_W = 133
        private const val WIDE_200 = 200
        private const val TARGET_10 = 10
        private const val TARGET_64 = 64
        private const val TARGET_90 = 90
        private const val TARGET_100 = 100
        private const val TARGET_128 = 128
        private const val TARGET_150 = 150
        private const val TARGET_300 = 300
        private const val SOURCE_1000 = 1000
        private const val ELONGATED_MAJOR_2000 = 2000
        private const val ELONGATED_MINOR_2 = 2
        private const val ELONGATED_MINOR_1 = 1
        private const val MIN_HALF_PIXEL_THRESHOLD = 0.5
        private const val BYTES_PER_ARGB_PIXEL = 4
        private const val POW2_128_ARGB_BYTES = TARGET_128 * TARGET_128 * BYTES_PER_ARGB_PIXEL
        private const val SOURCE_127_ARGB_BYTES = SOURCE_127 * SOURCE_127 * BYTES_PER_ARGB_PIXEL
        private const val PNG_QUALITY = 100
        private const val QUARTER_DIVISOR = 4
        private const val THREE_QUARTERS_NUMERATOR = 3
    }
}
