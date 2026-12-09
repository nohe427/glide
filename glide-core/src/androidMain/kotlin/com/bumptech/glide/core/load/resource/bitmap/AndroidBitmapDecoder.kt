package com.bumptech.glide.core.load.resource.bitmap

import android.annotation.SuppressLint
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.DisplayMetrics
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.AndroidPlatformImageResource
import com.bumptech.glide.core.gifdecoder.CoreGifDrawable
import com.bumptech.glide.core.load.CoreDecodeFormat
import com.bumptech.glide.core.load.CoreImageHeaderParser
import com.bumptech.glide.core.load.CoreImageHeaderParserUtils
import com.bumptech.glide.core.load.CoreImageType
import com.bumptech.glide.core.load.CoreOption
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.engine.AndroidDecodePolicyHook
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.resource.transcode.CoreResourceTranscoder
import com.bumptech.glide.core.request.target.CoreTarget
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.reflect.KClass
import okio.BufferedSource
import okio.FileSystem
import okio.Path
import okio.buffer
import okio.use

private const val EXIF_ORIENTATION_FLIP_HORIZONTAL = 2
private const val EXIF_ORIENTATION_ROTATE_180 = 3
private const val EXIF_ORIENTATION_FLIP_VERTICAL = 4
private const val EXIF_ORIENTATION_TRANSPOSE = 5
private const val EXIF_ORIENTATION_ROTATE_90 = 6
private const val EXIF_ORIENTATION_TRANSVERSE = 7
private const val EXIF_ORIENTATION_ROTATE_270 = 8
private const val DEGREES_90 = 90f
private const val DEGREES_180 = 180f
private const val DEGREES_MINUS_90 = -90f
private const val ROUNDING_OFFSET = 0.5f
private const val DOUBLE_ROUNDING_OFFSET = 0.5
private const val HALF_SCALE_FACTOR = 0.5f
private const val MIN_SCALED_AXIS_NUMERATOR = 0.51
private const val JPEG_MAX_NATIVE_SAMPLE_SIZE = 8
private const val MIN_DECODES_BETWEEN_FD_CHECKS = 50
private const val MAX_FDS_FOR_HARDWARE_CONFIGS_P = 20_000
private const val REDUCED_MAX_FDS_FOR_HARDWARE_CONFIGS_P = 500
private const val WBMP_MIME_TYPE = "image/vnd.wap.wbmp"
private const val ICO_MIME_TYPE = "image/x-ico"

private val FD_LIST_DIR = File("/proc/self/fd")

private val REDUCED_FD_P_MODEL_PREFIXES =
    listOf(
        "GM1900",
        "GM1901",
        "GM1903",
        "GM1911",
        "GM1915",
        "ONEPLUS A3000",
        "ONEPLUS A3010",
        "ONEPLUS A5010",
        "ONEPLUS A5000",
        "ONEPLUS A3003",
        "ONEPLUS A6000",
        "ONEPLUS A6003",
        "ONEPLUS A6010",
        "ONEPLUS A6013",
    )

/**
 * Shared Android bitmap decoding engine supporting [CoreDownsampleStrategy], EXIF orientation
 * normalization via [CoreImageHeaderParser], [CoreDecodeFormat], and Android P+ hardware bitmaps
 * with pre-Q GL-context gating and software decode fallback.
 */
@Suppress("TooManyFunctions")
public object AndroidBitmapDecoder {
    private val hardwareGuard = HardwareBitmapGuard()

    internal fun isPreQHardwareBitmapsUnblocked(): Boolean = hardwareGuard.isGlContextReady()

    /**
     * Option controlling preferred [CoreDecodeFormat], matching Glide's `Downsampler.DECODE_FORMAT`
     * key string.
     */
    public val DECODE_FORMAT: CoreOption<CoreDecodeFormat> =
        CoreOption.memory(
            "com.bumptech.glide.load.resource.bitmap.Downsampler.DecodeFormat",
            CoreDecodeFormat.DEFAULT,
        )

    /** Decodes an [AndroidPlatformImage.BitmapImage] resource from raw encoded [bytes]. */
    public fun decodeBytes(
        bytes: ByteArray,
        width: Int,
        height: Int,
        options: CoreOptions,
        headerParsers: List<CoreImageHeaderParser>,
        arrayPool: CoreLruArrayPool,
    ): CoreResource<AndroidPlatformImage>? =
        decodeBytesWithFactory(
            bytes = bytes,
            width = width,
            height = height,
            options = options,
            headerParsers = headerParsers,
            arrayPool = arrayPool,
        )

    @Suppress("LongParameterList")
    internal fun decodeBytesWithFactory(
        bytes: ByteArray,
        width: Int,
        height: Int,
        options: CoreOptions,
        headerParsers: List<CoreImageHeaderParser>,
        arrayPool: CoreLruArrayPool,
        sdkInt: Int = Build.VERSION.SDK_INT,
        model: String = Build.MODEL.orEmpty(),
        hardwarePolicy: HardwareBitmapGuard = hardwareGuard,
        decodeFactory: (ByteArray, BitmapFactory.Options) -> Bitmap? = { data, opts ->
            BitmapFactory.decodeByteArray(data, 0, data.size, opts)
        },
    ): CoreResource<AndroidPlatformImage>? {
        val bounds =
            if (bytes.isEmpty()) {
                null
            } else {
                BitmapFactory.Options()
                    .apply { inJustDecodeBounds = true }
                    .also { decodeFactory(bytes, it) }
                    .takeIf { it.outWidth > 0 && it.outHeight > 0 }
            } ?: return null

        val imageType = CoreImageHeaderParserUtils.getType(headerParsers, bytes)
        val orientation = CoreImageHeaderParserUtils.getOrientation(headerParsers, bytes, arrayPool)
        val decodeOpts =
            buildDecodeOptions(
                sourceWidth = bounds.outWidth,
                sourceHeight = bounds.outHeight,
                requestedWidth = width,
                requestedHeight = height,
                orientation = orientation,
                hasAlpha = imageType.hasAlpha,
                imageType = imageType,
                sourceMimeType = bounds.outMimeType,
                options = options,
                sdkInt = sdkInt,
                model = model,
                hardwarePolicy = hardwarePolicy,
                sampleBoundsProvider = { sampleSize ->
                    AndroidBitmapScalingHelper.probeSampledBounds { opts ->
                        opts.inSampleSize = sampleSize
                        decodeFactory(bytes, opts)
                    }
                },
            )
        val decoded =
            decodeWithHardwareFallback(
                decodeOpts = decodeOpts,
                preferredFormat = options.get(DECODE_FORMAT) ?: CoreDecodeFormat.DEFAULT,
                hasAlpha = imageType.hasAlpha,
            ) { opts ->
                decodeFactory(bytes, opts)
            }
        return finishDecodedBitmap(
            decoded = decoded,
            decodeOpts = decodeOpts,
            orientation = orientation,
        )
    }

    /**
     * Decodes an [AndroidPlatformImage.BitmapImage] resource directly from a local [file] on disk
     * without copying the file bytes into a heap [ByteArray].
     */
    public fun decodeFile(
        file: File,
        path: Path,
        width: Int,
        height: Int,
        options: CoreOptions,
        headerParsers: List<CoreImageHeaderParser>,
        arrayPool: CoreLruArrayPool,
    ): CoreResource<AndroidPlatformImage>? =
        decodeFileWithFactory(
            file = file,
            path = path,
            width = width,
            height = height,
            options = options,
            headerParsers = headerParsers,
            arrayPool = arrayPool,
        )

    @Suppress("LongParameterList")
    internal fun decodeFileWithFactory(
        file: File,
        path: Path,
        width: Int,
        height: Int,
        options: CoreOptions,
        headerParsers: List<CoreImageHeaderParser>,
        arrayPool: CoreLruArrayPool,
        sdkInt: Int = Build.VERSION.SDK_INT,
        model: String = Build.MODEL.orEmpty(),
        hardwarePolicy: HardwareBitmapGuard = hardwareGuard,
        decodeFactory: (String, BitmapFactory.Options) -> Bitmap? = { filePath, opts ->
            BitmapFactory.decodeFile(filePath, opts)
        },
    ): CoreResource<AndroidPlatformImage>? {
        val bounds =
            if (!file.isFile || file.length() <= 0L) {
                null
            } else {
                BitmapFactory.Options()
                    .apply { inJustDecodeBounds = true }
                    .also { decodeFactory(file.absolutePath, it) }
                    .takeIf { it.outWidth > 0 && it.outHeight > 0 }
            } ?: return null

        val imageType: CoreImageType
        val orientation: Int
        FileSystem.SYSTEM.source(path).buffer().use { source ->
            imageType = CoreImageHeaderParserUtils.getType(headerParsers, source)
            orientation =
                CoreImageHeaderParserUtils.getOrientation(headerParsers, source, arrayPool)
        }
        val decodeOpts =
            buildDecodeOptions(
                sourceWidth = bounds.outWidth,
                sourceHeight = bounds.outHeight,
                requestedWidth = width,
                requestedHeight = height,
                orientation = orientation,
                hasAlpha = imageType.hasAlpha,
                imageType = imageType,
                sourceMimeType = bounds.outMimeType,
                options = options,
                sdkInt = sdkInt,
                model = model,
                hardwarePolicy = hardwarePolicy,
                sampleBoundsProvider = { sampleSize ->
                    AndroidBitmapScalingHelper.probeSampledBounds { opts ->
                        opts.inSampleSize = sampleSize
                        decodeFactory(file.absolutePath, opts)
                    }
                },
            )
        val decoded =
            decodeWithHardwareFallback(
                decodeOpts = decodeOpts,
                preferredFormat = options.get(DECODE_FORMAT) ?: CoreDecodeFormat.DEFAULT,
                hasAlpha = imageType.hasAlpha,
            ) { opts ->
                decodeFactory(file.absolutePath, opts)
            }
        return finishDecodedBitmap(
            decoded = decoded,
            decodeOpts = decodeOpts,
            orientation = orientation,
        )
    }

    @SuppressLint("NewApi")
    private inline fun decodeWithHardwareFallback(
        decodeOpts: BitmapFactory.Options,
        preferredFormat: CoreDecodeFormat,
        hasAlpha: Boolean,
        decodeBlock: (BitmapFactory.Options) -> Bitmap?,
    ): Bitmap? {
        val isHardware =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                decodeOpts.inPreferredConfig == Bitmap.Config.HARDWARE
        var decoded =
            try {
                decodeBlock(decodeOpts)
            } catch (e: IllegalArgumentException) {
                if (!isHardware) {
                    throw e
                }
                null
            }
        if (decoded == null && isHardware) {
            decodeOpts.inPreferredConfig =
                AndroidBitmapExifHelper.resolvePreferredConfig(
                    useHardwareConfig = false,
                    preferredFormat = preferredFormat,
                    hasAlpha = hasAlpha,
                )
            decoded = decodeBlock(decodeOpts)
        }
        return decoded
    }

    private fun finishDecodedBitmap(
        decoded: Bitmap?,
        decodeOpts: BitmapFactory.Options,
        orientation: Int,
    ): CoreResource<AndroidPlatformImage>? =
        decoded?.let {
            if (decodeOpts.inScaled) {
                it.density = AndroidBitmapExifHelper.defaultDisplayDensityDpi()
            }
            AndroidPlatformImageResource(
                AndroidPlatformImage.BitmapImage(
                    AndroidBitmapExifHelper.applyExifOrientation(it, orientation)
                )
            )
        }

    @Suppress("LongParameterList")
    internal fun buildDecodeOptions(
        sourceWidth: Int,
        sourceHeight: Int,
        requestedWidth: Int,
        requestedHeight: Int,
        orientation: Int,
        hasAlpha: Boolean,
        imageType: CoreImageType = CoreImageType.UNKNOWN,
        sourceMimeType: String? = null,
        options: CoreOptions,
        sdkInt: Int = Build.VERSION.SDK_INT,
        model: String = Build.MODEL.orEmpty(),
        hardwarePolicy: HardwareBitmapGuard = hardwareGuard,
        sampleBoundsProvider: (Int) -> Pair<Int, Int>? = { null },
    ): BitmapFactory.Options {
        val rotated = AndroidBitmapExifHelper.isRotated90Or270(orientation)
        val orientedWidth = if (rotated) sourceHeight else sourceWidth
        val orientedHeight = if (rotated) sourceWidth else sourceHeight
        val targetWidth = resolveTargetDimension(requestedWidth, orientedWidth)
        val targetHeight = resolveTargetDimension(requestedHeight, orientedHeight)
        val scaling =
            resolveDecodeScaling(
                orientedWidth = orientedWidth,
                orientedHeight = orientedHeight,
                targetWidth = targetWidth,
                targetHeight = targetHeight,
                rotated = rotated,
                imageType = imageType,
                sourceMimeType = sourceMimeType,
                options = options,
                sdkInt = sdkInt,
                sampleBoundsProvider = sampleBoundsProvider,
            )
        val useHardwareConfig =
            shouldUseHardwareConfig(
                sourceWidth = sourceWidth,
                sourceHeight = sourceHeight,
                requestedWidth = requestedWidth,
                requestedHeight = requestedHeight,
                targetWidth = targetWidth,
                targetHeight = targetHeight,
                orientation = orientation,
                options = options,
                sdkInt = sdkInt,
                model = model,
                hardwarePolicy = hardwarePolicy,
            )
        val preferredConfig =
            AndroidBitmapExifHelper.resolvePreferredConfig(
                useHardwareConfig = useHardwareConfig,
                preferredFormat = options.get(DECODE_FORMAT) ?: CoreDecodeFormat.DEFAULT,
                hasAlpha = hasAlpha,
            )

        return BitmapFactory.Options().apply {
            inSampleSize = scaling.sampleSize
            inPreferredConfig = preferredConfig
            if (useHardwareConfig) {
                inMutable = false
            }
            if (scaling.isScaled) {
                inDensity = scaling.density
                inTargetDensity = scaling.targetDensity
                inScaled = true
            }
        }
    }

    private fun resolveTargetDimension(requested: Int, oriented: Int): Int =
        if (requested == CoreTarget.SIZE_ORIGINAL || requested <= 0) oriented else requested

    @Suppress("LongParameterList")
    private fun resolveDecodeScaling(
        orientedWidth: Int,
        orientedHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
        rotated: Boolean,
        imageType: CoreImageType,
        sourceMimeType: String?,
        options: CoreOptions,
        sdkInt: Int,
        sampleBoundsProvider: (Int) -> Pair<Int, Int>?,
    ): DecodeScaling {
        val strategy = options.get(CoreDownsampleStrategy.OPTION) ?: CoreDownsampleStrategy.DEFAULT
        val exactScaleFactor =
            strategy.getScaleFactor(orientedWidth, orientedHeight, targetWidth, targetHeight)
        if (exactScaleFactor <= 0f || exactScaleFactor >= 1f) {
            return DecodeScaling(sampleSize = 1)
        }
        val sampleSize =
            if (AndroidBitmapScalingHelper.isPreNNoDownsample(sdkInt, sourceMimeType)) {
                1
            } else {
                calculateInSampleSizeFromScaleFactor(
                    sourceWidth = orientedWidth,
                    sourceHeight = orientedHeight,
                    targetWidth = targetWidth,
                    targetHeight = targetHeight,
                    strategy = strategy,
                    exactScaleFactor = exactScaleFactor,
                )
            }
        return resolveDensityScaling(
            orientedWidth = orientedWidth,
            orientedHeight = orientedHeight,
            targetWidth = targetWidth,
            targetHeight = targetHeight,
            sampleSize = sampleSize,
            exactScaleFactor = exactScaleFactor,
            rotated = rotated,
            imageType = imageType,
            sdkInt = sdkInt,
            strategy = strategy,
            sampleBoundsProvider = sampleBoundsProvider,
        )
    }

    @Suppress("LongParameterList")
    private fun resolveDensityScaling(
        orientedWidth: Int,
        orientedHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
        sampleSize: Int,
        exactScaleFactor: Float,
        rotated: Boolean,
        imageType: CoreImageType,
        sdkInt: Int,
        strategy: CoreDownsampleStrategy,
        sampleBoundsProvider: (Int) -> Pair<Int, Int>?,
    ): DecodeScaling {
        val powerOfTwoWidth: Int
        val powerOfTwoHeight: Int
        val adjustedScaleFactor: Float
        if (sampleSize <= 1) {
            powerOfTwoWidth = orientedWidth
            powerOfTwoHeight = orientedHeight
            adjustedScaleFactor = exactScaleFactor
        } else {
            val resolvedDimensions =
                AndroidBitmapScalingHelper.resolvePowerOfTwoDimensions(
                    orientedWidth = orientedWidth,
                    orientedHeight = orientedHeight,
                    sampleSize = sampleSize,
                    rotated = rotated,
                    imageType = imageType,
                    sdkInt = sdkInt,
                    sampleBoundsProvider = sampleBoundsProvider,
                )
            powerOfTwoWidth = resolvedDimensions.first
            powerOfTwoHeight = resolvedDimensions.second
            adjustedScaleFactor =
                strategy.getScaleFactor(
                    powerOfTwoWidth,
                    powerOfTwoHeight,
                    targetWidth,
                    targetHeight,
                )
        }
        if (adjustedScaleFactor <= 0f || adjustedScaleFactor >= 1f) {
            return DecodeScaling(sampleSize = sampleSize)
        }
        var scaleDouble = adjustedScaleFactor.toDouble()
        if (adjustedScaleFactor < HALF_SCALE_FACTOR) {
            val minPowerOfTwoDimension = minOf(powerOfTwoWidth, powerOfTwoHeight).coerceAtLeast(1)
            // BitmapFactory density scaling rounds uniformly; keep minor axis >= 1px so Skia
            // does not round it to 0px and return null on elongated images.
            if (scaleDouble * minPowerOfTwoDimension < DOUBLE_ROUNDING_OFFSET) {
                scaleDouble = MIN_SCALED_AXIS_NUMERATOR / minPowerOfTwoDimension
            }
        }
        val density = AndroidBitmapScalingHelper.getDensityMultiplier(scaleDouble)
        val targetDensity =
            AndroidBitmapScalingHelper.adjustTargetDensityForError(scaleDouble, density)
        return if (targetDensity > 0 && density > 0 && targetDensity != density) {
            DecodeScaling(
                sampleSize = sampleSize,
                density = density,
                targetDensity = targetDensity,
                isScaled = true,
            )
        } else {
            DecodeScaling(sampleSize = sampleSize)
        }
    }

    @Suppress("LongParameterList")
    private fun shouldUseHardwareConfig(
        sourceWidth: Int,
        sourceHeight: Int,
        requestedWidth: Int,
        requestedHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
        orientation: Int,
        options: CoreOptions,
        sdkInt: Int,
        model: String,
        hardwarePolicy: HardwareBitmapGuard,
    ): Boolean {
        val hasValidDimensions =
            hasValidHardwareDimensions(
                sourceWidth = sourceWidth,
                sourceHeight = sourceHeight,
                requestedWidth = requestedWidth,
                requestedHeight = requestedHeight,
                targetWidth = targetWidth,
                targetHeight = targetHeight,
            )
        return hardwarePolicy.isAllowed(
            isHardwareConfigRequested =
                options.get(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG) == true,
            isExifOrientationRequired =
                AndroidBitmapExifHelper.isExifOrientationRequired(orientation),
            hasValidDimensions = hasValidDimensions,
            sdkInt = sdkInt,
            model = model,
        )
    }

    @Suppress("LongParameterList")
    private fun hasValidHardwareDimensions(
        sourceWidth: Int,
        sourceHeight: Int,
        requestedWidth: Int,
        requestedHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
    ): Boolean =
        sourceWidth > 0 &&
            sourceHeight > 0 &&
            isValidRequestedDimension(requestedWidth) &&
            isValidRequestedDimension(requestedHeight) &&
            targetWidth > 0 &&
            targetHeight > 0

    private fun isValidRequestedDimension(dimension: Int): Boolean =
        dimension == CoreTarget.SIZE_ORIGINAL || dimension > 0

    private class DecodeScaling(
        val sampleSize: Int,
        val density: Int = 0,
        val targetDensity: Int = 0,
        val isScaled: Boolean = false,
    )

    internal fun calculateInSampleSize(
        sourceWidth: Int,
        sourceHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
        strategy: CoreDownsampleStrategy,
    ): Int {
        val exactScaleFactor =
            strategy.getScaleFactor(sourceWidth, sourceHeight, targetWidth, targetHeight)
        if (exactScaleFactor <= 0f || exactScaleFactor >= 1f) {
            return 1
        }
        return calculateInSampleSizeFromScaleFactor(
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            targetWidth = targetWidth,
            targetHeight = targetHeight,
            strategy = strategy,
            exactScaleFactor = exactScaleFactor,
        )
    }

    @Suppress("LongParameterList")
    private fun calculateInSampleSizeFromScaleFactor(
        sourceWidth: Int,
        sourceHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
        strategy: CoreDownsampleStrategy,
        exactScaleFactor: Float,
    ): Int {
        val rounding =
            strategy.getSampleSizeRounding(sourceWidth, sourceHeight, targetWidth, targetHeight)
        val outWidth = (exactScaleFactor * sourceWidth + ROUNDING_OFFSET).toInt().coerceAtLeast(1)
        val outHeight = (exactScaleFactor * sourceHeight + ROUNDING_OFFSET).toInt().coerceAtLeast(1)
        val widthScaleFactor = sourceWidth / outWidth
        val heightScaleFactor = sourceHeight / outHeight
        val scaleFactor =
            if (rounding == CoreSampleSizeRounding.MEMORY) {
                maxOf(widthScaleFactor, heightScaleFactor)
            } else {
                minOf(widthScaleFactor, heightScaleFactor)
            }
        var powerOfTwo = maxOf(1, scaleFactor.takeHighestOneBit())
        if (rounding == CoreSampleSizeRounding.MEMORY && powerOfTwo < 1f / exactScaleFactor) {
            powerOfTwo = powerOfTwo shl 1
        }
        return powerOfTwo
    }

    internal class HardwareBitmapGuard(
        initialGlContextInitialized: Boolean = false,
        private val fdCountProvider: () -> Int? = { FD_LIST_DIR.list()?.size },
    ) {
        private val isHardwareConfigAllowedByAppState = AtomicBoolean(initialGlContextInitialized)
        private var decodesSinceLastFdCheck: Int = 0
        private var isFdBelowLimit: Boolean = true

        fun isGlContextReady(): Boolean = isHardwareConfigAllowedByAppState.get()

        fun blockHardwareBitmaps() {
            isHardwareConfigAllowedByAppState.set(false)
        }

        fun unblockHardwareBitmaps() {
            isHardwareConfigAllowedByAppState.set(true)
        }

        fun isAllowed(
            isHardwareConfigRequested: Boolean,
            isExifOrientationRequired: Boolean,
            hasValidDimensions: Boolean,
            sdkInt: Int = Build.VERSION.SDK_INT,
            model: String = Build.MODEL.orEmpty(),
        ): Boolean =
            hasHardwarePrerequisites(
                isHardwareConfigRequested = isHardwareConfigRequested,
                isExifOrientationRequired = isExifOrientationRequired,
                hasValidDimensions = hasValidDimensions,
                sdkInt = sdkInt,
            ) && isFdCountBelowLimit(sdkInt = sdkInt, model = model)

        private fun hasHardwarePrerequisites(
            isHardwareConfigRequested: Boolean,
            isExifOrientationRequired: Boolean,
            hasValidDimensions: Boolean,
            sdkInt: Int,
        ): Boolean =
            isHardwareConfigRequested &&
                sdkInt >= Build.VERSION_CODES.P &&
                !areHardwareBitmapsBlockedByAppState(sdkInt) &&
                !isExifOrientationRequired &&
                hasValidDimensions

        private fun areHardwareBitmapsBlockedByAppState(sdkInt: Int): Boolean =
            sdkInt < Build.VERSION_CODES.Q && !isHardwareConfigAllowedByAppState.get()

        @Synchronized
        private fun isFdCountBelowLimit(sdkInt: Int, model: String): Boolean {
            if (++decodesSinceLastFdCheck >= MIN_DECODES_BETWEEN_FD_CHECKS) {
                decodesSinceLastFdCheck = 0
                val currentFds = fdCountProvider()
                if (currentFds != null) {
                    isFdBelowLimit = currentFds < maxFdCount(sdkInt = sdkInt, model = model)
                }
            }
            return isFdBelowLimit
        }

        private fun maxFdCount(sdkInt: Int, model: String): Int =
            if (
                sdkInt == Build.VERSION_CODES.P &&
                    REDUCED_FD_P_MODEL_PREFIXES.any { model.startsWith(it) }
            ) {
                REDUCED_MAX_FDS_FOR_HARDWARE_CONFIGS_P
            } else {
                MAX_FDS_FOR_HARDWARE_CONFIGS_P
            }
    }
}

private object AndroidBitmapScalingHelper {
    @Suppress("LongParameterList")
    fun resolvePowerOfTwoDimensions(
        orientedWidth: Int,
        orientedHeight: Int,
        sampleSize: Int,
        rotated: Boolean,
        imageType: CoreImageType,
        sdkInt: Int,
        sampleBoundsProvider: (Int) -> Pair<Int, Int>?,
    ): Pair<Int, Int> =
        when {
            sampleSize <= 1 -> orientedWidth to orientedHeight
            imageType == CoreImageType.JPEG ->
                resolveJpegPowerOfTwoDimensions(orientedWidth, orientedHeight, sampleSize)
            imageType == CoreImageType.PNG || imageType == CoreImageType.PNG_A ->
                floorDimensions(orientedWidth, orientedHeight, sampleSize)
            imageType.isWebp ->
                resolveWebpPowerOfTwoDimensions(orientedWidth, orientedHeight, sampleSize, sdkInt)
            else ->
                resolveFallbackPowerOfTwoDimensions(
                    orientedWidth = orientedWidth,
                    orientedHeight = orientedHeight,
                    sampleSize = sampleSize,
                    rotated = rotated,
                    sampleBoundsProvider = sampleBoundsProvider,
                )
        }

    private fun resolveJpegPowerOfTwoDimensions(
        orientedWidth: Int,
        orientedHeight: Int,
        sampleSize: Int,
    ): Pair<Int, Int> {
        val nativeScaling = minOf(sampleSize, JPEG_MAX_NATIVE_SAMPLE_SIZE)
        var powerOfTwoWidth = ceil(orientedWidth / nativeScaling.toFloat()).toInt()
        var powerOfTwoHeight = ceil(orientedHeight / nativeScaling.toFloat()).toInt()
        val secondaryScaling = sampleSize / JPEG_MAX_NATIVE_SAMPLE_SIZE
        if (secondaryScaling > 0) {
            powerOfTwoWidth /= secondaryScaling
            powerOfTwoHeight /= secondaryScaling
        }
        return powerOfTwoWidth.coerceAtLeast(1) to powerOfTwoHeight.coerceAtLeast(1)
    }

    private fun resolveWebpPowerOfTwoDimensions(
        orientedWidth: Int,
        orientedHeight: Int,
        sampleSize: Int,
        sdkInt: Int,
    ): Pair<Int, Int> =
        if (sdkInt >= Build.VERSION_CODES.N) {
            val width = (orientedWidth / sampleSize.toFloat()).roundToInt().coerceAtLeast(1)
            val height = (orientedHeight / sampleSize.toFloat()).roundToInt().coerceAtLeast(1)
            width to height
        } else {
            floorDimensions(orientedWidth, orientedHeight, sampleSize)
        }

    private fun floorDimensions(
        orientedWidth: Int,
        orientedHeight: Int,
        sampleSize: Int,
    ): Pair<Int, Int> {
        val width = floor(orientedWidth / sampleSize.toFloat()).toInt().coerceAtLeast(1)
        val height = floor(orientedHeight / sampleSize.toFloat()).toInt().coerceAtLeast(1)
        return width to height
    }

    private fun resolveFallbackPowerOfTwoDimensions(
        orientedWidth: Int,
        orientedHeight: Int,
        sampleSize: Int,
        rotated: Boolean,
        sampleBoundsProvider: (Int) -> Pair<Int, Int>?,
    ): Pair<Int, Int> {
        val fallback =
            (orientedWidth / sampleSize).coerceAtLeast(1) to
                (orientedHeight / sampleSize).coerceAtLeast(1)
        val sampled =
            if (orientedWidth % sampleSize != 0 || orientedHeight % sampleSize != 0) {
                sampleBoundsProvider(sampleSize)?.takeIf { it.first > 0 && it.second > 0 }
            } else {
                null
            }
        return when {
            sampled == null -> fallback
            rotated -> sampled.second to sampled.first
            else -> sampled
        }
    }

    inline fun probeSampledBounds(decodeBounds: (BitmapFactory.Options) -> Unit): Pair<Int, Int>? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        decodeBounds(opts)
        return if (opts.outWidth > 0 && opts.outHeight > 0) {
            opts.outWidth to opts.outHeight
        } else {
            null
        }
    }

    fun getDensityMultiplier(adjustedScaleFactor: Double): Int {
        val factor =
            if (adjustedScaleFactor <= 1.0) adjustedScaleFactor else 1.0 / adjustedScaleFactor
        return Math.round(Int.MAX_VALUE * factor).toInt()
    }

    fun adjustTargetDensityForError(adjustedScaleFactor: Double, densityMultiplier: Int): Int {
        val targetDensity =
            if (densityMultiplier > 0) {
                roundHalfUp(densityMultiplier * adjustedScaleFactor)
            } else {
                0
            }
        if (targetDensity <= 0) {
            return 0
        }
        val scaleFactorWithError = targetDensity / densityMultiplier.toFloat()
        val difference = adjustedScaleFactor / scaleFactorWithError
        return roundHalfUp(difference * targetDensity)
    }

    private fun roundHalfUp(value: Double): Int = (value + DOUBLE_ROUNDING_OFFSET).toInt()

    fun isPreNNoDownsample(sdkInt: Int, mimeType: String?): Boolean =
        sdkInt <= Build.VERSION_CODES.M && (mimeType == WBMP_MIME_TYPE || mimeType == ICO_MIME_TYPE)
}

private object AndroidBitmapExifHelper {
    @SuppressLint("NewApi")
    fun resolvePreferredConfig(
        useHardwareConfig: Boolean,
        preferredFormat: CoreDecodeFormat,
        hasAlpha: Boolean,
    ): Bitmap.Config =
        when {
            useHardwareConfig && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ->
                Bitmap.Config.HARDWARE
            preferredFormat == CoreDecodeFormat.PREFER_RGB_565 && !hasAlpha -> Bitmap.Config.RGB_565
            else -> Bitmap.Config.ARGB_8888
        }

    fun defaultDisplayDensityDpi(): Int =
        Resources.getSystem()?.displayMetrics?.densityDpi ?: DisplayMetrics.DENSITY_DEFAULT

    fun isExifOrientationRequired(orientation: Int): Boolean =
        orientation in EXIF_ORIENTATION_FLIP_HORIZONTAL..EXIF_ORIENTATION_ROTATE_270

    fun isRotated90Or270(orientation: Int): Boolean =
        orientation == EXIF_ORIENTATION_TRANSPOSE ||
            orientation == EXIF_ORIENTATION_ROTATE_90 ||
            orientation == EXIF_ORIENTATION_TRANSVERSE ||
            orientation == EXIF_ORIENTATION_ROTATE_270

    fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        if (!buildExifMatrix(orientation, matrix)) {
            return bitmap
        }
        val softwareSource = ensureSoftwareBitmap(bitmap)
        val transformed =
            Bitmap.createBitmap(
                softwareSource,
                0,
                0,
                softwareSource.width,
                softwareSource.height,
                matrix,
                true,
            )
        recycleIntermediateBitmap(softwareSource, bitmap, transformed)
        recycleOriginalBitmap(bitmap, transformed)
        return transformed
    }

    private fun buildExifMatrix(orientation: Int, matrix: Matrix): Boolean =
        when (orientation) {
            EXIF_ORIENTATION_FLIP_HORIZONTAL -> {
                matrix.setScale(-1f, 1f)
                true
            }
            EXIF_ORIENTATION_ROTATE_180 -> {
                matrix.setRotate(DEGREES_180)
                true
            }
            EXIF_ORIENTATION_FLIP_VERTICAL -> {
                matrix.setRotate(DEGREES_180)
                matrix.postScale(-1f, 1f)
                true
            }
            EXIF_ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(DEGREES_90)
                matrix.postScale(-1f, 1f)
                true
            }
            EXIF_ORIENTATION_ROTATE_90 -> {
                matrix.setRotate(DEGREES_90)
                true
            }
            EXIF_ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(DEGREES_MINUS_90)
                matrix.postScale(-1f, 1f)
                true
            }
            EXIF_ORIENTATION_ROTATE_270 -> {
                matrix.setRotate(DEGREES_MINUS_90)
                true
            }
            else -> false
        }

    private fun recycleIntermediateBitmap(
        softwareSource: Bitmap,
        original: Bitmap,
        transformed: Bitmap,
    ) {
        if (
            softwareSource !== original &&
                softwareSource !== transformed &&
                !softwareSource.isRecycled
        ) {
            softwareSource.recycle()
        }
    }

    private fun recycleOriginalBitmap(original: Bitmap, transformed: Bitmap) {
        if (transformed !== original && !original.isRecycled) {
            original.recycle()
        }
    }

    @SuppressLint("NewApi")
    private fun ensureSoftwareBitmap(bitmap: Bitmap): Bitmap {
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                bitmap.config == Bitmap.Config.HARDWARE
        ) {
            return bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: bitmap
        }
        return bitmap
    }
}

/** [CoreResourceDecoder] decoding [BufferedSource] streams into [AndroidPlatformImage]. */
public class AndroidBufferedSourceBitmapDecoder(
    private val headerParsersProvider: () -> List<CoreImageHeaderParser>,
    private val arrayPool: CoreLruArrayPool,
) : CoreResourceDecoder<BufferedSource, AndroidPlatformImage> {
    public constructor(
        headerParsers: List<CoreImageHeaderParser>,
        arrayPool: CoreLruArrayPool,
    ) : this({ headerParsers }, arrayPool)

    override fun handles(source: BufferedSource, options: CoreOptions): Boolean =
        CoreMarkupSniffer.handlesNonMarkupSource(source)

    override fun decode(
        source: BufferedSource,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<AndroidPlatformImage>? {
        val bytes = source.peek().readByteArray()
        return AndroidBitmapDecoder.decodeBytes(
            bytes = bytes,
            width = width,
            height = height,
            options = options,
            headerParsers = headerParsersProvider(),
            arrayPool = arrayPool,
        )
    }
}

/** [CoreResourceDecoder] decoding [ByteArray] payloads into [AndroidPlatformImage]. */
public class AndroidByteArrayBitmapDecoder(
    private val headerParsersProvider: () -> List<CoreImageHeaderParser>,
    private val arrayPool: CoreLruArrayPool,
) : CoreResourceDecoder<ByteArray, AndroidPlatformImage> {
    public constructor(
        headerParsers: List<CoreImageHeaderParser>,
        arrayPool: CoreLruArrayPool,
    ) : this({ headerParsers }, arrayPool)

    override fun handles(source: ByteArray, options: CoreOptions): Boolean =
        CoreMarkupSniffer.handlesNonMarkupBytes(source)

    override fun decode(
        source: ByteArray,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<AndroidPlatformImage>? =
        AndroidBitmapDecoder.decodeBytes(
            bytes = source,
            width = width,
            height = height,
            options = options,
            headerParsers = headerParsersProvider(),
            arrayPool = arrayPool,
        )
}

/**
 * Zero-copy [CoreResourceDecoder] decoding local filesystem [Path]s directly into
 * [AndroidPlatformImage] via [BitmapFactory.decodeFile].
 */
public class AndroidPathBitmapDecoder(
    private val headerParsersProvider: () -> List<CoreImageHeaderParser>,
    private val arrayPool: CoreLruArrayPool,
) : CoreResourceDecoder<Path, AndroidPlatformImage> {
    public constructor(
        headerParsers: List<CoreImageHeaderParser>,
        arrayPool: CoreLruArrayPool,
    ) : this({ headerParsers }, arrayPool)

    override fun handles(source: Path, options: CoreOptions): Boolean =
        CoreMarkupSniffer.handlesNonMarkupPath(source, FileSystem.SYSTEM)

    override fun decode(
        source: Path,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<AndroidPlatformImage>? =
        AndroidBitmapDecoder.decodeFile(
            file = source.toFile(),
            path = source,
            width = width,
            height = height,
            options = options,
            headerParsers = headerParsersProvider(),
            arrayPool = arrayPool,
        )
}

/**
 * [CoreResourceTranscoder] extracting a [Bitmap] from an [AndroidPlatformImage] while preserving
 * cached byte size and recycling delegation.
 */
public class AndroidPlatformImageToBitmapTranscoder :
    CoreResourceTranscoder<AndroidPlatformImage, Bitmap> {
    override fun transcode(
        toTranscode: CoreResource<AndroidPlatformImage>,
        options: CoreOptions,
    ): CoreResource<Bitmap>? {
        val bitmap =
            when (val image = toTranscode.get()) {
                is AndroidPlatformImage.BitmapImage -> image.bitmap
                is AndroidPlatformImage.DrawableImage ->
                    (image.drawable as? BitmapDrawable)?.bitmap
                        ?: (image.drawable as? CoreGifDrawable)?.firstFrame
            } ?: return null
        return DelegatingBitmapResource(bitmap = bitmap, delegate = toTranscode)
    }

    private class DelegatingBitmapResource(
        private val bitmap: Bitmap,
        private val delegate: CoreResource<AndroidPlatformImage>,
    ) : CoreResource<Bitmap> {
        override val resourceClass: KClass<Bitmap> = Bitmap::class

        override fun get(): Bitmap = bitmap

        override val size: Int
            get() = delegate.size

        override fun recycle() {
            delegate.recycle()
        }
    }
}

/**
 * [CoreResourceTranscoder] converting an [AndroidPlatformImage] into a [Drawable] (wrapping
 * [AndroidPlatformImage.BitmapImage] in a [BitmapDrawable] backed by [resources]).
 */
public class AndroidPlatformImageToDrawableTranscoder(private val resources: Resources) :
    CoreResourceTranscoder<AndroidPlatformImage, Drawable> {
    override fun transcode(
        toTranscode: CoreResource<AndroidPlatformImage>,
        options: CoreOptions,
    ): CoreResource<Drawable> {
        val drawable: Drawable =
            when (val image = toTranscode.get()) {
                is AndroidPlatformImage.BitmapImage -> BitmapDrawable(resources, image.bitmap)
                is AndroidPlatformImage.DrawableImage -> image.drawable
            }
        return DelegatingDrawableResource(drawable = drawable, delegate = toTranscode)
    }

    private class DelegatingDrawableResource(
        private val drawable: Drawable,
        private val delegate: CoreResource<AndroidPlatformImage>,
    ) : CoreResource<Drawable> {
        override val resourceClass: KClass<Drawable> = Drawable::class

        override fun get(): Drawable = drawable

        override val size: Int
            get() = delegate.size

        override fun recycle() {
            delegate.recycle()
        }
    }
}
