package com.bumptech.glide.core.load.resource.bitmap

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.AndroidPlatformImageResource
import com.bumptech.glide.core.load.CoreDecodeFormat
import com.bumptech.glide.core.load.CoreImageHeaderParser
import com.bumptech.glide.core.load.CoreImageHeaderParserUtils
import com.bumptech.glide.core.load.CoreOption
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.resource.transcode.CoreResourceTranscoder
import com.bumptech.glide.core.request.target.CoreTarget
import java.io.File
import kotlin.reflect.KClass
import okio.BufferedSource
import okio.FileSystem
import okio.IOException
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

/**
 * Shared Android bitmap decoding engine supporting [CoreDownsampleStrategy], EXIF orientation
 * normalization via [CoreImageHeaderParser], and [CoreDecodeFormat].
 */
public object AndroidBitmapDecoder {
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
    ): CoreResource<AndroidPlatformImage>? {
        val bounds =
            if (bytes.isEmpty()) {
                null
            } else {
                BitmapFactory.Options()
                    .apply { inJustDecodeBounds = true }
                    .also { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }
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
                options = options,
            )
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
        return decoded?.let {
            AndroidPlatformImageResource(
                AndroidPlatformImage.BitmapImage(applyExifOrientation(it, orientation))
            )
        }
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
    ): CoreResource<AndroidPlatformImage>? {
        val bounds =
            if (!file.isFile || file.length() <= 0L) {
                null
            } else {
                BitmapFactory.Options()
                    .apply { inJustDecodeBounds = true }
                    .also { BitmapFactory.decodeFile(file.absolutePath, it) }
                    .takeIf { it.outWidth > 0 && it.outHeight > 0 }
            } ?: return null

        val (imageType, orientation) =
            FileSystem.SYSTEM.source(path).buffer().use { source ->
                val type = CoreImageHeaderParserUtils.getType(headerParsers, source)
                val orient =
                    CoreImageHeaderParserUtils.getOrientation(headerParsers, source, arrayPool)
                type to orient
            }
        val decodeOpts =
            buildDecodeOptions(
                sourceWidth = bounds.outWidth,
                sourceHeight = bounds.outHeight,
                requestedWidth = width,
                requestedHeight = height,
                orientation = orientation,
                hasAlpha = imageType.hasAlpha,
                options = options,
            )
        val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
        return decoded?.let {
            AndroidPlatformImageResource(
                AndroidPlatformImage.BitmapImage(applyExifOrientation(it, orientation))
            )
        }
    }

    @Suppress("LongParameterList")
    private fun buildDecodeOptions(
        sourceWidth: Int,
        sourceHeight: Int,
        requestedWidth: Int,
        requestedHeight: Int,
        orientation: Int,
        hasAlpha: Boolean,
        options: CoreOptions,
    ): BitmapFactory.Options {
        val rotated = isRotated90Or270(orientation)
        val orientedWidth = if (rotated) sourceHeight else sourceWidth
        val orientedHeight = if (rotated) sourceWidth else sourceHeight
        val targetWidth =
            if (requestedWidth == CoreTarget.SIZE_ORIGINAL || requestedWidth <= 0) {
                orientedWidth
            } else {
                requestedWidth
            }
        val targetHeight =
            if (requestedHeight == CoreTarget.SIZE_ORIGINAL || requestedHeight <= 0) {
                orientedHeight
            } else {
                requestedHeight
            }
        val strategy = options.get(CoreDownsampleStrategy.OPTION) ?: CoreDownsampleStrategy.DEFAULT
        val sampleSize =
            calculateInSampleSize(
                sourceWidth = orientedWidth,
                sourceHeight = orientedHeight,
                targetWidth = targetWidth,
                targetHeight = targetHeight,
                strategy = strategy,
            )
        val preferredFormat = options.get(DECODE_FORMAT) ?: CoreDecodeFormat.DEFAULT
        val preferredConfig =
            if (preferredFormat == CoreDecodeFormat.PREFER_RGB_565 && !hasAlpha) {
                Bitmap.Config.RGB_565
            } else {
                Bitmap.Config.ARGB_8888
            }

        return BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = preferredConfig
        }
    }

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

    private fun isRotated90Or270(orientation: Int): Boolean =
        orientation == EXIF_ORIENTATION_TRANSPOSE ||
            orientation == EXIF_ORIENTATION_ROTATE_90 ||
            orientation == EXIF_ORIENTATION_TRANSVERSE ||
            orientation == EXIF_ORIENTATION_ROTATE_270

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        val hasTransform =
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
        if (!hasTransform) {
            return bitmap
        }
        val transformed =
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (transformed !== bitmap && !bitmap.isRecycled) {
            bitmap.recycle()
        }
        return transformed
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
        try {
            !source.peek().exhausted()
        } catch (_: IOException) {
            false
        }

    override fun decode(
        source: BufferedSource,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<AndroidPlatformImage>? {
        val bytes = source.readByteArray()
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

    override fun handles(source: ByteArray, options: CoreOptions): Boolean = source.isNotEmpty()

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

    override fun handles(source: Path, options: CoreOptions): Boolean = source.toFile().isFile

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
                is AndroidPlatformImage.DrawableImage -> (image.drawable as? BitmapDrawable)?.bitmap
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
