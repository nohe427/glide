package com.bumptech.glide.core.load.resource.bitmap

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.load.CoreDataSource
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
import okio.Path
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@Suppress("TooManyFunctions")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class AndroidBitmapHardwarePolicyTest {
    private val headerParsers = listOf(CoreDefaultImageHeaderParser())
    private val arrayPool = CoreLruArrayPool()

    @Test
    fun buildDecodeOptionsEnforcesApi28PlusAndAllowsExifOrientationOne() {
        val allowed = CoreOptions().set(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG, true)
        val unblockedGuard =
            AndroidBitmapDecoder.HardwareBitmapGuard(
                initialGlContextInitialized = true,
                fdCountProvider = { NORMAL_FD_COUNT },
            )
        for (sdkInt in
            listOf(
                Build.VERSION_CODES.P,
                Build.VERSION_CODES.Q,
                Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            )) {
            for (orientation in listOf(-1, 0, 1)) {
                val opts =
                    buildTestOptions(
                        orientation = orientation,
                        imageType = CoreImageType.PNG,
                        options = allowed,
                        sdkInt = sdkInt,
                        guard = unblockedGuard,
                    )
                assertEquals(
                    "Expected HARDWARE config on sdk=$sdkInt orientation=$orientation",
                    Bitmap.Config.HARDWARE,
                    opts.inPreferredConfig,
                )
                assertFalse("HARDWARE decode must set inMutable=false", opts.inMutable)
            }
        }
        assertDisallowedAndPreApi28Options(allowed, unblockedGuard)
    }

    @Test
    fun buildDecodeOptionsEnforcesPreQGlGuardUntilUnblocked() {
        val allowed = CoreOptions().set(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG, true)
        val defaultGuard = AndroidBitmapDecoder.HardwareBitmapGuard { NORMAL_FD_COUNT }
        assertEquals(
            Bitmap.Config.ARGB_8888,
            buildTestOptions(
                    options = allowed,
                    sdkInt = Build.VERSION_CODES.P,
                    guard = defaultGuard,
                )
                .inPreferredConfig,
        )
        defaultGuard.unblockHardwareBitmaps()
        assertEquals(
            Bitmap.Config.HARDWARE,
            buildTestOptions(
                    options = allowed,
                    sdkInt = Build.VERSION_CODES.P,
                    guard = defaultGuard,
                )
                .inPreferredConfig,
        )
        defaultGuard.blockHardwareBitmaps()
        assertEquals(
            Bitmap.Config.ARGB_8888,
            buildTestOptions(
                    options = allowed,
                    sdkInt = Build.VERSION_CODES.P,
                    guard = defaultGuard,
                )
                .inPreferredConfig,
        )

        val qGuard = AndroidBitmapDecoder.HardwareBitmapGuard { NORMAL_FD_COUNT }
        assertEquals(
            Bitmap.Config.HARDWARE,
            buildTestOptions(options = allowed, sdkInt = Build.VERSION_CODES.Q, guard = qGuard)
                .inPreferredConfig,
        )
    }

    @Test
    fun buildDecodeOptionsSuppressesHardwareConfigForExifOrientationsTwoThroughEight() {
        val allowed = CoreOptions().set(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG, true)
        val guard =
            AndroidBitmapDecoder.HardwareBitmapGuard(initialGlContextInitialized = true) {
                NORMAL_FD_COUNT
            }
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
        val guard =
            AndroidBitmapDecoder.HardwareBitmapGuard(initialGlContextInitialized = true) {
                NORMAL_FD_COUNT
            }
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
        for ((sdk, modelName) in
            listOf(Build.VERSION_CODES.O to "SM-G960F", Build.VERSION_CODES.O_MR1 to "LG-M250")) {
            val opts =
                buildTestOptions(options = allowed, sdkInt = sdk, model = modelName, guard = guard)
            assertEquals(Bitmap.Config.ARGB_8888, opts.inPreferredConfig)
        }
        val pSamsungOpts =
            buildTestOptions(
                options = allowed,
                sdkInt = Build.VERSION_CODES.P,
                model = "SM-G960F",
                guard = guard,
            )
        assertEquals(Bitmap.Config.HARDWARE, pSamsungOpts.inPreferredConfig)
    }

    @Test
    fun buildDecodeOptionsEnforcesFdLimitSafetyGuards() {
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
        assertFdLimitBlocksAtThreshold(
            sdkInt = Build.VERSION_CODES.Q,
            model = UNBLOCKED_MODEL,
            belowLimit = FD_LIMIT_P_REDUCED,
            atLimit = FD_LIMIT_P_NORMAL,
        )
    }

    @Test
    fun endToEndAndroidDefaultsRespectHardwareAndTransformationPolicy() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pngBytes = createSolidPngBytes(SOURCE_256, SOURCE_256)
        val glideCore =
            GlideCore.Builder()
                .withAndroidDefaults(
                    context = context,
                    diskCacheDirectoryName = "android_hw_policy_test_${System.nanoTime()}",
                    registerMemoryPressureBridge = false,
                )
                .build()
        try {
            withTempPngFile(pngBytes) { pngPath ->
                verifyPolicyHookOptions()
                verifyBypassRequestBehavior(glideCore, pngPath)
                verifyScaleOnlyWithoutBypassUsesSoftware(glideCore, pngPath)
            }
        } finally {
            glideCore.clearDiskCache()
            glideCore.shutdown()
        }
    }

    @Test
    fun hardwareNullDecodeFallsBackToSoftwareOnceWithoutReReadingBounds() {
        val jpegBytes = loadRepoFixture("exifsamples/Landscape_1.jpg")
        val guard =
            AndroidBitmapDecoder.HardwareBitmapGuard(initialGlContextInitialized = true) {
                NORMAL_FD_COUNT
            }
        val options =
            CoreOptions()
                .set(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG, true)
                .set(AndroidBitmapDecoder.DECODE_FORMAT, CoreDecodeFormat.PREFER_RGB_565)
        val retryConfigs = ArrayList<Bitmap.Config?>()
        var boundsProbeCount = 0
        val fallbackRes =
            assertNotNull(
                AndroidBitmapDecoder.decodeBytesWithFactory(
                    bytes = jpegBytes,
                    width = TARGET_100,
                    height = TARGET_100,
                    options = options,
                    headerParsers = headerParsers,
                    arrayPool = arrayPool,
                    sdkInt = Build.VERSION_CODES.Q,
                    hardwarePolicy = guard,
                ) { data, opts ->
                    if (opts.inJustDecodeBounds) {
                        boundsProbeCount++
                        BitmapFactory.decodeByteArray(data, 0, data.size, opts)
                    } else {
                        retryConfigs.add(opts.inPreferredConfig)
                        if (opts.inPreferredConfig == Bitmap.Config.HARDWARE) {
                            null
                        } else {
                            Bitmap.createBitmap(
                                TARGET_100,
                                FIT_CENTER_LANDSCAPE_H,
                                opts.inPreferredConfig ?: Bitmap.Config.ARGB_8888,
                            )
                        }
                    }
                }
            )
        assertEquals(1, boundsProbeCount)
        assertEquals(listOf(Bitmap.Config.HARDWARE, Bitmap.Config.RGB_565), retryConfigs)
        assertEquals(
            Bitmap.Config.RGB_565,
            (fallbackRes.get() as AndroidPlatformImage.BitmapImage).bitmap.config,
        )
        fallbackRes.recycle()
    }

    @Test
    fun hardwareThrowDecodeFileFallsBackToSoftwareOnceWithoutReReadingBounds() {
        val pngBytes = createSolidPngBytes(SOURCE_256, SOURCE_256)
        val guard =
            AndroidBitmapDecoder.HardwareBitmapGuard(initialGlContextInitialized = true) {
                NORMAL_FD_COUNT
            }
        withTempPngFile(pngBytes) { path ->
            val fileRetryConfigs = ArrayList<Bitmap.Config?>()
            var fileBoundsProbes = 0
            val fallbackRes =
                assertNotNull(
                    AndroidBitmapDecoder.decodeFileWithFactory(
                        file = path.toFile(),
                        path = path,
                        width = TARGET_90,
                        height = TARGET_90,
                        options =
                            CoreOptions().set(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG, true),
                        headerParsers = headerParsers,
                        arrayPool = arrayPool,
                        sdkInt = Build.VERSION_CODES.Q,
                        hardwarePolicy = guard,
                    ) { filePath, opts ->
                        if (opts.inJustDecodeBounds) {
                            fileBoundsProbes++
                            BitmapFactory.decodeFile(filePath, opts)
                        } else {
                            fileRetryConfigs.add(opts.inPreferredConfig)
                            if (opts.inPreferredConfig == Bitmap.Config.HARDWARE) {
                                throw IllegalArgumentException("Simulated gralloc failure")
                            }
                            Bitmap.createBitmap(
                                TARGET_90,
                                TARGET_90,
                                opts.inPreferredConfig ?: Bitmap.Config.ARGB_8888,
                            )
                        }
                    }
                )
            assertEquals(1, fileBoundsProbes)
            assertEquals(listOf(Bitmap.Config.HARDWARE, Bitmap.Config.ARGB_8888), fileRetryConfigs)
            assertEquals(
                Bitmap.Config.ARGB_8888,
                (fallbackRes.get() as AndroidPlatformImage.BitmapImage).bitmap.config,
            )
            fallbackRes.recycle()
        }
    }

    @Test
    fun softwareNullDecodeDoesNotRetry() {
        val jpegBytes = loadRepoFixture("exifsamples/Landscape_1.jpg")
        val guard =
            AndroidBitmapDecoder.HardwareBitmapGuard(initialGlContextInitialized = true) {
                NORMAL_FD_COUNT
            }
        var softwareDecodeCalls = 0
        val noRetryNull =
            AndroidBitmapDecoder.decodeBytesWithFactory(
                bytes = jpegBytes,
                width = TARGET_100,
                height = TARGET_100,
                options = CoreOptions().set(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG, false),
                headerParsers = headerParsers,
                arrayPool = arrayPool,
                sdkInt = Build.VERSION_CODES.Q,
                hardwarePolicy = guard,
            ) { data, opts ->
                if (opts.inJustDecodeBounds) {
                    BitmapFactory.decodeByteArray(data, 0, data.size, opts)
                } else {
                    softwareDecodeCalls++
                    null
                }
            }
        assertEquals(1, softwareDecodeCalls)
        assertNull(noRetryNull)
    }

    private fun verifyPolicyHookOptions() {
        val policyHook = AndroidDecodePolicyHook()
        val guard = AndroidBitmapDecoder.HardwareBitmapGuard { NORMAL_FD_COUNT }
        val scaleOnlyPrepared =
            policyHook.prepareDecodeOptions(
                CoreOptions(),
                CoreDataSource.LOCAL,
                isScaleOnlyOrNoTransform = true,
            )
        assertEquals(
            Bitmap.Config.HARDWARE,
            buildTestOptions(options = scaleOnlyPrepared, guard = guard).inPreferredConfig,
        )
        val nonScalePrepared =
            policyHook.prepareDecodeOptions(
                CoreOptions(),
                CoreDataSource.LOCAL,
                isScaleOnlyOrNoTransform = false,
            )
        assertEquals(
            Bitmap.Config.ARGB_8888,
            buildTestOptions(options = nonScalePrepared, guard = guard).inPreferredConfig,
        )
    }

    private suspend fun verifyBypassRequestBehavior(glideCore: GlideCore, pngPath: Path) {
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
        assertNotEquals(
            Bitmap.Config.HARDWARE,
            (softwareResult.value as AndroidPlatformImage.BitmapImage).bitmap.config,
        )
        softwareResult.release()
    }

    private suspend fun verifyScaleOnlyWithoutBypassUsesSoftware(
        glideCore: GlideCore,
        pngPath: Path,
    ) {
        val tracker = TrackingPlatformImageTransformation()
        val scaleOnlyWithoutBypass =
            RequestConfig.Builder()
                .override(TARGET_90, TARGET_90)
                .diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                .transform(AndroidPlatformImage::class, tracker, isScaleOnly = true)
                .build()
        assertFalse(scaleOnlyWithoutBypass.isScaleOnlyOrNoTransform)
        val result =
            glideCore.execute(
                ImageRequest.Builder(pngPath, AndroidPlatformImage::class)
                    .config(scaleOnlyWithoutBypass)
                    .build()
            ) as GlideResult.Success<AndroidPlatformImage>
        assertEquals(1, tracker.invocations)
        assertNotEquals(
            Bitmap.Config.HARDWARE,
            (result.value as AndroidPlatformImage.BitmapImage).bitmap.config,
        )
        result.release()
    }

    private fun assertDisallowedAndPreApi28Options(
        allowed: CoreOptions,
        guard: AndroidBitmapDecoder.HardwareBitmapGuard,
    ) {
        val disallowed = CoreOptions().set(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG, false)
        assertEquals(
            Bitmap.Config.ARGB_8888,
            buildTestOptions(options = disallowed, guard = guard).inPreferredConfig,
        )
        val rgb565Opts =
            CoreOptions().set(AndroidBitmapDecoder.DECODE_FORMAT, CoreDecodeFormat.PREFER_RGB_565)
        val jpegOptions =
            buildTestOptions(imageType = CoreImageType.JPEG, options = rgb565Opts, guard = guard)
        assertEquals(Bitmap.Config.RGB_565, jpegOptions.inPreferredConfig)
        for (prePSdk in
            listOf(Build.VERSION_CODES.N_MR1, Build.VERSION_CODES.O, Build.VERSION_CODES.O_MR1)) {
            assertEquals(
                "API < 28 ($prePSdk) must disallow HARDWARE",
                Bitmap.Config.ARGB_8888,
                buildTestOptions(options = allowed, sdkInt = prePSdk, guard = guard)
                    .inPreferredConfig,
            )
        }
    }

    private fun assertFdLimitBlocksAtThreshold(
        sdkInt: Int,
        model: String,
        belowLimit: Int,
        atLimit: Int,
    ) {
        var currentFds = belowLimit
        val guard =
            AndroidBitmapDecoder.HardwareBitmapGuard(initialGlContextInitialized = true) {
                currentFds
            }
        val allowed = CoreOptions().set(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG, true)

        repeat(FD_CHECK_INTERVAL) {
            val opts =
                buildTestOptions(options = allowed, sdkInt = sdkInt, model = model, guard = guard)
            assertEquals(Bitmap.Config.HARDWARE, opts.inPreferredConfig)
        }

        currentFds = atLimit
        lateinit var lastOpts: BitmapFactory.Options
        repeat(FD_CHECK_INTERVAL) {
            lastOpts =
                buildTestOptions(options = allowed, sdkInt = sdkInt, model = model, guard = guard)
        }
        assertEquals(Bitmap.Config.ARGB_8888, lastOpts.inPreferredConfig)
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

    private inline fun <T> withTempPngFile(bytes: ByteArray, block: (Path) -> T): T {
        val tempFile = File.createTempFile("glide-hw-policy-test-", ".png")
        return try {
            tempFile.writeBytes(bytes)
            block(tempFile.toOkioPath())
        } finally {
            tempFile.delete()
        }
    }

    private fun createSolidPngBytes(width: Int, height: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawColor(Color.BLUE)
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
        private const val FIT_CENTER_LANDSCAPE_H = 75
        private const val TARGET_90 = 90
        private const val TARGET_100 = 100
        private const val TARGET_128 = 128
        private const val PNG_QUALITY = 100
        private const val EXIF_TRANSFORM_MIN = 2
        private const val EXIF_TRANSFORM_MAX = 8
        private const val NORMAL_FD_COUNT = 64
        private const val FD_CHECK_INTERVAL = 50
        private const val FD_LIMIT_P_REDUCED = 500
        private const val FD_LIMIT_P_NORMAL = 20_000
        private const val HASH_CODE = 17
        private const val UNBLOCKED_MODEL = "Pixel 8"
        private const val REDUCED_P_MODEL = "ONEPLUS A6003"
    }
}
