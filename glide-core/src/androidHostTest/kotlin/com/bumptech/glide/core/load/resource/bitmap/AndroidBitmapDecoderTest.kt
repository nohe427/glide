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
import com.bumptech.glide.core.load.CoreDecodeFormat
import com.bumptech.glide.core.load.CoreImageType
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.KeyDigest
import com.bumptech.glide.core.load.engine.AndroidDecodePolicyHook
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.loadRepoFixture
import com.bumptech.glide.core.request.RequestConfig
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
    fun buildDecodeOptionsConfiguresHardwareAndImmutableWhenAllowedOnApi26Plus() {
        val allowed = CoreOptions().set(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG, true)
        val guard = AndroidBitmapDecoder.HardwareBitmapGuard { NORMAL_FD_COUNT }
        for (sdkInt in
            listOf(
                Build.VERSION_CODES.O,
                Build.VERSION_CODES.P,
                Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            )) {
            for (orientation in listOf(-1, 0, 1)) {
                val opts =
                    buildTestOptions(
                        orientation = orientation,
                        imageType = CoreImageType.PNG,
                        options = allowed,
                        sdkInt = sdkInt,
                        guard = guard,
                    )
                assertEquals(
                    "Expected HARDWARE config on sdk=$sdkInt orientation=$orientation",
                    Bitmap.Config.HARDWARE,
                    opts.inPreferredConfig,
                )
                assertFalse("HARDWARE decode must set inMutable=false", opts.inMutable)
            }
        }
        assertDisallowedAndPreApi26Options(allowed)
    }

    private fun assertDisallowedAndPreApi26Options(allowed: CoreOptions) {
        val disallowed = CoreOptions().set(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG, false)
        assertEquals(
            Bitmap.Config.ARGB_8888,
            buildTestOptions(options = disallowed).inPreferredConfig,
        )
        val rgb565Opts =
            CoreOptions().set(AndroidBitmapDecoder.DECODE_FORMAT, CoreDecodeFormat.PREFER_RGB_565)
        val jpegOptions = buildTestOptions(imageType = CoreImageType.JPEG, options = rgb565Opts)
        assertEquals(Bitmap.Config.RGB_565, jpegOptions.inPreferredConfig)
        assertEquals(
            Bitmap.Config.ARGB_8888,
            buildTestOptions(options = allowed, sdkInt = Build.VERSION_CODES.N_MR1)
                .inPreferredConfig,
        )
    }

    @Test
    fun buildDecodeOptionsSuppressesHardwareConfigForExifOrientationsTwoThroughEight() {
        val allowed = CoreOptions().set(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG, true)
        val guard = AndroidBitmapDecoder.HardwareBitmapGuard { NORMAL_FD_COUNT }
        for (orientation in EXIF_TRANSFORM_MIN..EXIF_TRANSFORM_MAX) {
            val opts =
                buildTestOptions(
                    orientation = orientation,
                    imageType = CoreImageType.JPEG,
                    options = allowed,
                    guard = guard,
                )
            assertNotEquals(
                "EXIF orientation $orientation requires transform and must suppress HARDWARE",
                Bitmap.Config.HARDWARE,
                opts.inPreferredConfig,
            )
            assertEquals(Bitmap.Config.ARGB_8888, opts.inPreferredConfig)
        }
    }

    @Test
    fun buildDecodeOptionsEnforcesDimensionAndDeviceSafetyGuards() {
        val allowed = CoreOptions().set(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG, true)
        val guard = AndroidBitmapDecoder.HardwareBitmapGuard { NORMAL_FD_COUNT }
        for ((reqW, reqH) in
            listOf(0 to TARGET_128, TARGET_128 to 0, -1 to TARGET_128, TARGET_128 to -1)) {
            val opts =
                buildTestOptions(
                    requestedWidth = reqW,
                    requestedHeight = reqH,
                    options = allowed,
                    guard = guard,
                )
            assertEquals(
                "Invalid ($reqW x $reqH) must suppress HARDWARE",
                Bitmap.Config.ARGB_8888,
                opts.inPreferredConfig,
            )
        }
        val sizeOriginalOpts =
            buildTestOptions(
                requestedWidth = CoreTarget.SIZE_ORIGINAL,
                requestedHeight = CoreTarget.SIZE_ORIGINAL,
                options = allowed,
                guard = guard,
            )
        assertEquals(Bitmap.Config.HARDWARE, sizeOriginalOpts.inPreferredConfig)
        for ((sdk, blockedModel) in
            listOf(
                Build.VERSION_CODES.O to "SM-G960F",
                Build.VERSION_CODES.O to "moto e5 play",
                Build.VERSION_CODES.O_MR1 to "LG-M250",
            )) {
            val opts =
                buildTestOptions(
                    options = allowed,
                    sdkInt = sdk,
                    model = blockedModel,
                    guard = guard,
                )
            assertEquals(
                "Blocked $blockedModel on $sdk must suppress HARDWARE",
                Bitmap.Config.ARGB_8888,
                opts.inPreferredConfig,
            )
        }
    }

    @Test
    fun buildDecodeOptionsEnforcesFdLimitSafetyGuards() {
        assertFdLimitBlocksAtThreshold(
            sdkInt = Build.VERSION_CODES.O,
            model = UNBLOCKED_MODEL,
            belowLimit = FD_LIMIT_O - 1,
            atLimit = FD_LIMIT_O,
        )
        assertFdLimitBlocksAtThreshold(
            sdkInt = Build.VERSION_CODES.P,
            model = REDUCED_P_MODEL,
            belowLimit = FD_LIMIT_P_REDUCED - 1,
            atLimit = FD_LIMIT_P_REDUCED,
        )
        assertFdLimitBlocksAtThreshold(
            sdkInt = Build.VERSION_CODES.P,
            model = UNBLOCKED_MODEL,
            belowLimit = FD_LIMIT_P_REDUCED,
            atLimit = FD_LIMIT_P_NORMAL,
        )
    }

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
    fun endToEndAndroidDefaultsRespectHardwareAndTransformationPolicy() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pngBytes = createQuadrantPngBytes(SOURCE_256, SOURCE_256)
        val glideCore =
            GlideCore.Builder()
                .withAndroidDefaults(
                    context = context,
                    diskCacheDirectoryName = "android_bmp_decoder_test_${System.nanoTime()}",
                    registerMemoryPressureBridge = false,
                )
                .build()
        try {
            withTempPngFile(pngBytes) { pngPath ->
                verifyTransformationPolicyBehavior(glideCore, pngPath)
            }
        } finally {
            glideCore.clearDiskCache()
            glideCore.shutdown()
        }
    }

    private suspend fun verifyTransformationPolicyBehavior(
        glideCore: GlideCore,
        pngPath: okio.Path,
    ) {
        val policyHook = AndroidDecodePolicyHook()
        val guard = AndroidBitmapDecoder.HardwareBitmapGuard { NORMAL_FD_COUNT }
        val scaleOnlyPrepared =
            policyHook.prepareDecodeOptions(
                CoreOptions(),
                com.bumptech.glide.core.load.CoreDataSource.LOCAL,
                isScaleOnlyOrNoTransform = true,
            )
        assertEquals(
            Bitmap.Config.HARDWARE,
            buildTestOptions(options = scaleOnlyPrepared, guard = guard).inPreferredConfig,
        )
        val nonScalePrepared =
            policyHook.prepareDecodeOptions(
                CoreOptions(),
                com.bumptech.glide.core.load.CoreDataSource.LOCAL,
                isScaleOnlyOrNoTransform = false,
            )
        assertEquals(
            Bitmap.Config.ARGB_8888,
            buildTestOptions(options = nonScalePrepared, guard = guard).inPreferredConfig,
        )

        val tracker = TrackingPlatformImageTransformation()
        val hardwareConfig =
            buildBypassRequestConfig(allowHardware = true, isScaleOnly = true, tracker = tracker)
        val hardwareResult =
            glideCore.execute(
                ImageRequest.Builder(pngPath, AndroidPlatformImage::class)
                    .config(hardwareConfig)
                    .build()
            ) as GlideResult.Success<AndroidPlatformImage>
        val hardwareBmp = (hardwareResult.value as AndroidPlatformImage.BitmapImage).bitmap
        val expectedScaleOnlyCalls = if (hardwareBmp.config == Bitmap.Config.HARDWARE) 0 else 1
        assertEquals(expectedScaleOnlyCalls, tracker.invocations)
        assertEquals(TARGET_90, hardwareBmp.width)
        assertEquals(TARGET_90, hardwareBmp.height)
        assertFalse(hardwareBmp.isMutable)
        hardwareResult.release()

        tracker.invocations = 0
        val softwareConfig =
            buildBypassRequestConfig(allowHardware = false, isScaleOnly = false, tracker = tracker)
        val softwareResult =
            glideCore.execute(
                ImageRequest.Builder(pngPath, AndroidPlatformImage::class)
                    .config(softwareConfig)
                    .build()
            ) as GlideResult.Success<AndroidPlatformImage>
        assertEquals(1, tracker.invocations)
        val softwareBmp = (softwareResult.value as AndroidPlatformImage.BitmapImage).bitmap
        assertNotEquals(Bitmap.Config.HARDWARE, softwareBmp.config)
        softwareResult.release()
    }

    private fun buildBypassRequestConfig(
        allowHardware: Boolean,
        isScaleOnly: Boolean,
        tracker: TrackingPlatformImageTransformation,
    ): RequestConfig =
        RequestConfig.Builder()
            .override(TARGET_90, TARGET_90)
            .diskCacheStrategy(CoreDiskCacheStrategy.NONE)
            .option(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG, allowHardware)
            .option(AndroidDecodePolicyHook.BYPASS_TRANSFORMATIONS_FOR_HARDWARE_BITMAPS, true)
            .transform(AndroidPlatformImage::class, tracker, isScaleOnly = isScaleOnly)
            .build()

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

    private inline fun <T> withTempPngFile(bytes: ByteArray, block: (okio.Path) -> T): T {
        val tempFile = File.createTempFile("glide-android-test-", ".png")
        return try {
            tempFile.writeBytes(bytes)
            block(tempFile.toOkioPath())
        } finally {
            tempFile.delete()
        }
    }

    @Suppress("LongParameterList")
    private fun buildTestOptions(
        requestedWidth: Int = TARGET_128,
        requestedHeight: Int = TARGET_128,
        orientation: Int = 1,
        imageType: CoreImageType = CoreImageType.PNG,
        options: CoreOptions,
        sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
        model: String = UNBLOCKED_MODEL,
        guard: AndroidBitmapDecoder.HardwareBitmapGuard =
            AndroidBitmapDecoder.HardwareBitmapGuard { NORMAL_FD_COUNT },
    ) =
        AndroidBitmapDecoder.buildDecodeOptions(
            sourceWidth = SOURCE_256,
            sourceHeight = SOURCE_256,
            requestedWidth = requestedWidth,
            requestedHeight = requestedHeight,
            orientation = orientation,
            hasAlpha = false,
            imageType = imageType,
            options = options,
            sdkInt = sdkInt,
            model = model,
            hardwarePolicy = guard,
        )

    private fun assertFdLimitBlocksAtThreshold(
        sdkInt: Int,
        model: String,
        belowLimit: Int,
        atLimit: Int,
    ) {
        var currentFds = belowLimit
        val guard = AndroidBitmapDecoder.HardwareBitmapGuard { currentFds }
        val allowed = CoreOptions().set(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG, true)

        repeat(FD_CHECK_INTERVAL) {
            val opts =
                buildTestOptions(options = allowed, sdkInt = sdkInt, model = model, guard = guard)
            assertEquals(Bitmap.Config.HARDWARE, opts.inPreferredConfig)
        }

        currentFds = atLimit
        lateinit var lastOpts: android.graphics.BitmapFactory.Options
        repeat(FD_CHECK_INTERVAL) {
            lastOpts =
                buildTestOptions(options = allowed, sdkInt = sdkInt, model = model, guard = guard)
        }
        assertEquals(Bitmap.Config.ARGB_8888, lastOpts.inPreferredConfig)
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

    private class TrackingPlatformImageTransformation : CoreTransformation<AndroidPlatformImage> {
        var invocations: Int = 0

        override fun updateDiskCacheKey(digest: KeyDigest) {
            digest.update("tracking-transform".encodeToByteArray())
        }

        override fun transform(
            resource: CoreResource<AndroidPlatformImage>,
            outWidth: Int,
            outHeight: Int,
        ): CoreResource<AndroidPlatformImage> {
            invocations++
            return resource
        }

        override fun equals(other: Any?): Boolean = other === this

        override fun hashCode(): Int = HASH_CODE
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
        private const val TARGET_64 = 64
        private const val TARGET_90 = 90
        private const val TARGET_100 = 100
        private const val TARGET_128 = 128
        private const val TARGET_150 = 150
        private const val TARGET_300 = 300
        private const val BYTES_PER_ARGB_PIXEL = 4
        private const val POW2_128_ARGB_BYTES = TARGET_128 * TARGET_128 * BYTES_PER_ARGB_PIXEL
        private const val SOURCE_127_ARGB_BYTES = SOURCE_127 * SOURCE_127 * BYTES_PER_ARGB_PIXEL
        private const val PNG_QUALITY = 100
        private const val EXIF_TRANSFORM_MIN = 2
        private const val EXIF_TRANSFORM_MAX = 8
        private const val NORMAL_FD_COUNT = 64
        private const val FD_CHECK_INTERVAL = 50
        private const val FD_LIMIT_O = 700
        private const val FD_LIMIT_P_REDUCED = 500
        private const val FD_LIMIT_P_NORMAL = 20_000
        private const val QUARTER_DIVISOR = 4
        private const val THREE_QUARTERS_NUMERATOR = 3
        private const val HASH_CODE = 17
        private const val UNBLOCKED_MODEL = "Pixel 8"
        private const val REDUCED_P_MODEL = "ONEPLUS A6003"
    }
}
