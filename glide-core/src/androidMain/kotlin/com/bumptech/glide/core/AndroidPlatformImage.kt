package com.bumptech.glide.core

import android.graphics.Bitmap
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.CoreGifDrawable
import com.bumptech.glide.core.gifdecoder.GifAnimationPayload
import com.bumptech.glide.core.load.engine.CoreResource
import kotlin.reflect.KClass

private const val BYTES_PER_PIXEL_ALPHA_8 = 1
private const val BYTES_PER_PIXEL_16_BIT = 2
private const val BYTES_PER_PIXEL_32_BIT = 4
private const val BYTES_PER_PIXEL_64_BIT = 8
private const val DEFAULT_FALLBACK_DRAWABLE_BYTE_SIZE = 1

/**
 * Android implementation of [PlatformImage] wrapping either a [Bitmap] ([BitmapImage]) or a
 * [Drawable] ([DrawableImage]).
 *
 * Dimensions and [byteSize] are measured eagerly at construction time so
 * [com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache] never observes drifting sizes or
 * crashes if the wrapped [Bitmap] is recycled later.
 */
public sealed class AndroidPlatformImage : PlatformImage {
    /**
     * [AndroidPlatformImage] backed by an Android [Bitmap].
     *
     * Measures [width], [height], and [byteSize] eagerly at construction time using
     * [getBitmapByteSize] when [bitmap] is live, and falls back safely without throwing if [bitmap]
     * was already recycled before wrapping so cache eviction/accounting never crashes.
     */
    public class BitmapImage(public val bitmap: Bitmap) : AndroidPlatformImage() {
        private val measuredMetrics: BitmapMetrics = measureBitmapMetricsSafe(bitmap)

        override val width: Int
            get() = measuredMetrics.width

        override val height: Int
            get() = measuredMetrics.height

        override val byteSize: Int
            get() = measuredMetrics.byteSize

        override fun equals(other: Any?): Boolean = other is BitmapImage && bitmap == other.bitmap

        override fun hashCode(): Int = bitmap.hashCode()

        override fun toString(): String =
            "AndroidPlatformImage.BitmapImage(width=$width, height=$height, byteSize=$byteSize)"
    }

    /**
     * [AndroidPlatformImage] backed by an Android [Drawable].
     *
     * When [drawable] is a [BitmapDrawable] with a non-null [Bitmap], measures [width], [height],
     * and [byteSize] eagerly from its bitmap (with recycled-bitmap safety). For all other
     * [Drawable]s, computes a stable non-negative byte estimate from intrinsic dimensions (falling
     * back to `1` when intrinsic dimensions are non-positive).
     */
    public class DrawableImage(public val drawable: Drawable) : AndroidPlatformImage() {
        private val measuredMetrics: BitmapMetrics = measureDrawableMetricsSafe(drawable)

        override val width: Int
            get() = measuredMetrics.width

        override val height: Int
            get() = measuredMetrics.height

        override val byteSize: Int
            get() = measuredMetrics.byteSize

        override val isAnimated: Boolean
            get() = (drawable as? CoreGifDrawable)?.isAnimated ?: (drawable is Animatable)

        override fun equals(other: Any?): Boolean =
            other is DrawableImage && drawable == other.drawable

        override fun hashCode(): Int = drawable.hashCode()

        override fun toString(): String =
            "AndroidPlatformImage.DrawableImage(width=$width, height=$height, byteSize=$byteSize)"
    }
}

/**
 * [CoreResource] wrapping an [AndroidPlatformImage] with idempotent [recycle] behavior.
 *
 * When [onRecycle] is provided, [recycle] delegates cleanup to [onRecycle] (for example returning a
 * bitmap to a `BitmapPool`). Otherwise, for [AndroidPlatformImage.BitmapImage], [recycle] calls
 * [Bitmap.recycle] if the bitmap is not already recycled.
 */
public class AndroidPlatformImageResource(
    private val image: AndroidPlatformImage,
    private val onRecycle: ((AndroidPlatformImage) -> Unit)? = null,
) : CoreResource<AndroidPlatformImage> {
    private val recycled = AtomicBoolean(false)

    override val resourceClass: KClass<AndroidPlatformImage> = AndroidPlatformImage::class

    override fun get(): AndroidPlatformImage = image

    override val size: Int
        get() = image.byteSize

    override fun recycle() {
        if (!recycled.compareAndSet(false, true)) {
            return
        }
        val callback = onRecycle
        if (callback != null) {
            callback(image)
        } else if (image is AndroidPlatformImage.BitmapImage && !image.bitmap.isRecycled) {
            image.bitmap.recycle()
        }
    }
}

/**
 * Returns the in-memory size of [bitmap] in bytes, matching Glide's `Util.getBitmapByteSize`.
 *
 * @throws IllegalStateException if [bitmap] is already recycled (since `getAllocationByteCount`
 *   silently drifts after recycling and would corrupt LRU cache accounting).
 */
@Suppress("SwallowedException")
public fun getBitmapByteSize(bitmap: Bitmap): Int {
    if (bitmap.isRecycled) {
        throw IllegalStateException(
            "Cannot obtain size for recycled Bitmap: " +
                "$bitmap[${bitmap.width}x${bitmap.height}] ${bitmap.config}"
        )
    }
    // Workaround for KitKat MR0 NPE in Bitmap.getAllocationByteCount (#148), preserved for parity.
    try {
        return bitmap.allocationByteCount
    } catch (_: NullPointerException) {
        // Fallback below.
    }
    return bitmap.height * bitmap.rowBytes
}

/**
 * Returns the approximate in-memory byte size of a [Bitmap] with dimensions [width] x [height] and
 * [config].
 */
public fun getBitmapByteSize(width: Int, height: Int, config: Bitmap.Config?): Int =
    width * height * getBytesPerPixel(config)

/**
 * Returns the number of bytes required to store each pixel of a [Bitmap] with the given [config],
 * defaulting to `4` (`ARGB_8888`) when [config] is `null`.
 */
@Suppress("DEPRECATION")
public fun getBytesPerPixel(config: Bitmap.Config?): Int =
    when {
        config == null -> BYTES_PER_PIXEL_32_BIT
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && config == Bitmap.Config.RGBA_F16 ->
            BYTES_PER_PIXEL_64_BIT
        config == Bitmap.Config.ALPHA_8 -> BYTES_PER_PIXEL_ALPHA_8
        config == Bitmap.Config.RGB_565 || config == Bitmap.Config.ARGB_4444 ->
            BYTES_PER_PIXEL_16_BIT
        else -> BYTES_PER_PIXEL_32_BIT
    }

private data class BitmapMetrics(val width: Int, val height: Int, val byteSize: Int)

private fun measureBitmapMetricsSafe(bitmap: Bitmap): BitmapMetrics {
    if (!bitmap.isRecycled) {
        val width = bitmap.width.coerceAtLeast(0)
        val height = bitmap.height.coerceAtLeast(0)
        val bytes = getBitmapByteSize(bitmap).coerceAtLeast(0)
        return BitmapMetrics(width = width, height = height, byteSize = bytes)
    }
    // Already recycled before wrapping: compute a stable non-throwing fallback size.
    val width = runCatching { bitmap.width }.getOrDefault(0).coerceAtLeast(0)
    val height = runCatching { bitmap.height }.getOrDefault(0).coerceAtLeast(0)
    val config = runCatching { bitmap.config }.getOrNull()
    val estimated =
        if (width > 0 && height > 0) {
            val product = width.toLong() * height.toLong() * getBytesPerPixel(config).toLong()
            product.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
        } else {
            DEFAULT_FALLBACK_DRAWABLE_BYTE_SIZE
        }
    return BitmapMetrics(width = width, height = height, byteSize = estimated)
}

private fun measureDrawableMetricsSafe(drawable: Drawable): BitmapMetrics {
    if (drawable is BitmapDrawable) {
        val bitmap = drawable.bitmap
        if (bitmap != null) {
            return measureBitmapMetricsSafe(bitmap)
        }
    }
    val width = drawable.intrinsicWidth.coerceAtLeast(0)
    val height = drawable.intrinsicHeight.coerceAtLeast(0)
    val bytes =
        if (width > 0 && height > 0) {
            val product = width.toLong() * height.toLong() * BYTES_PER_PIXEL_32_BIT.toLong()
            val extraGifBytes =
                if (drawable is CoreGifDrawable && drawable.isAnimated) {
                    drawable.gifBytes.size.toLong()
                } else {
                    0L
                }
            (product + extraGifBytes).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
        } else {
            DEFAULT_FALLBACK_DRAWABLE_BYTE_SIZE
        }
    return BitmapMetrics(width = width, height = height, byteSize = bytes)
}

internal actual fun platformAnimatedGifDecoder(image: PlatformImage): CoreGifDecoder? {
    val drawable = (image as? AndroidPlatformImage.DrawableImage)?.drawable as? CoreGifDrawable
    return if (drawable != null && drawable.isAnimated) {
        GifAnimationPayload(drawable.gifBytes, drawable.gifSampleSize).createDecoder()
    } else {
        null
    }
}
