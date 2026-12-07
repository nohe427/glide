@file:OptIn(ExperimentalForeignApi::class)

package com.bumptech.glide.core

import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.gifdecoder.AppleGifImageAdapter
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.DecodedGifFirstFrame
import com.bumptech.glide.core.gifdecoder.GifAnimationPayload
import com.bumptech.glide.core.load.engine.CoreResource
import kotlin.reflect.KClass
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreGraphics.CGImageGetBytesPerRow
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGImageRetain

private const val APPLE_HASH_MULTIPLIER = 31

/**
 * Apple implementation of [PlatformImage] owning a CoreGraphics [CGImageRef] (+1 retain count).
 *
 * Dimensions and [byteSize] are measured eagerly at construction time so
 * [com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache] accounts for pixel storage
 * deterministically even after [recycle] releases the underlying [CGImageRef].
 */
public class ApplePlatformImage
internal constructor(cgImage: CGImageRef, private val animatedGif: GifAnimationPayload?) :
    PlatformImage {
    public constructor(cgImage: CGImageRef) : this(cgImage = cgImage, animatedGif = null)

    private val imageRef: CGImageRef = cgImage
    private val measuredWidth: Int = CGImageGetWidth(cgImage).toInt().coerceAtLeast(0)
    private val measuredHeight: Int = CGImageGetHeight(cgImage).toInt().coerceAtLeast(0)
    private val measuredByteSize: Int =
        (getCgImageByteSize(cgImage).toLong() + (animatedGif?.bytes?.size?.toLong() ?: 0L))
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()
    private val recycled = AtomicBoolean(false)

    override val width: Int
        get() = measuredWidth

    override val height: Int
        get() = measuredHeight

    override val byteSize: Int
        get() = measuredByteSize

    override val isAnimated: Boolean
        get() = animatedGif != null

    internal fun createGifDecoder(): CoreGifDecoder? = animatedGif?.createDecoder()

    /** Returns `true` if [recycle] has already released the underlying [CGImageRef]. */
    public val isRecycled: Boolean
        get() = recycled.value

    /**
     * Returns the underlying [CGImageRef].
     *
     * @throws IllegalStateException if this image has already been recycled via [recycle].
     */
    public val cgImage: CGImageRef
        get() {
            check(!recycled.value) { "ApplePlatformImage has already been recycled" }
            return imageRef
        }

    /**
     * Releases the owned [CGImageRef] via [CGImageRelease].
     *
     * Thread-safe and idempotent: subsequent calls after the first release are no-ops.
     */
    public fun recycle() {
        if (recycled.compareAndSet(false, true)) {
            CGImageRelease(imageRef)
        }
    }

    override fun equals(other: Any?): Boolean =
        other is ApplePlatformImage &&
            imageRef == other.imageRef &&
            animatedGif == other.animatedGif

    override fun hashCode(): Int {
        var result = imageRef.hashCode()
        result = APPLE_HASH_MULTIPLIER * result + (animatedGif?.hashCode() ?: 0)
        return result
    }

    override fun toString(): String =
        "ApplePlatformImage(width=$width, height=$height, byteSize=$byteSize, " +
            "animated=$isAnimated, recycled=$isRecycled)"

    public companion object {
        /**
         * Creates an [ApplePlatformImage] by retaining a borrowed [CGImageRef] via [CGImageRetain],
         * allowing both the caller and the returned [ApplePlatformImage] to release independently.
         */
        public fun retaining(cgImage: CGImageRef): ApplePlatformImage {
            val retained =
                checkNotNull(CGImageRetain(cgImage)) { "CGImageRetain returned null for $cgImage" }
            return ApplePlatformImage(retained)
        }
    }
}

internal actual fun platformAnimatedGifDecoder(image: PlatformImage): CoreGifDecoder? =
    (image as? ApplePlatformImage)?.createGifDecoder()

internal fun createAnimatedAppleGifResource(
    decoded: DecodedGifFirstFrame
): ApplePlatformImageResource {
    val cgImage = AppleGifImageAdapter.toCGImage(decoded.firstFrame)
    decoded.decoder.clear()
    val payload =
        if (decoded.header.frameCount > 1) {
            GifAnimationPayload(decoded.bytes, decoded.sampleSize)
        } else {
            null
        }
    return ApplePlatformImageResource(ApplePlatformImage(cgImage, payload))
}

/**
 * [CoreResource] wrapping an [ApplePlatformImage] with thread-safe idempotent [recycle] behavior.
 *
 * When [onRecycle] is provided, [recycle] delegates cleanup to [onRecycle]; otherwise it invokes
 * [ApplePlatformImage.recycle] to release the owned `CGImageRef`.
 */
public class ApplePlatformImageResource(
    private val image: ApplePlatformImage,
    private val onRecycle: ((ApplePlatformImage) -> Unit)? = null,
) : CoreResource<ApplePlatformImage> {
    private val recycled = AtomicBoolean(false)

    override val resourceClass: KClass<ApplePlatformImage> = ApplePlatformImage::class

    override fun get(): ApplePlatformImage = image

    override val size: Int
        get() = image.byteSize

    override fun recycle() {
        if (!recycled.compareAndSet(false, true)) {
            return
        }
        val callback = onRecycle
        if (callback != null) {
            callback(image)
        } else {
            image.recycle()
        }
    }
}

/**
 * Returns the approximate in-memory pixel storage size of [cgImage] in bytes
 * (`CGImageGetBytesPerRow * CGImageGetHeight`), safely clamped to `[0, Int.MAX_VALUE]`.
 */
public fun getCgImageByteSize(cgImage: CGImageRef): Int {
    val bytesPerRow = CGImageGetBytesPerRow(cgImage).toLong()
    val height = CGImageGetHeight(cgImage).toLong()
    if (bytesPerRow <= 0L || height <= 0L) {
        return 0
    }
    val totalBytes =
        if (bytesPerRow > Long.MAX_VALUE / height) {
            Int.MAX_VALUE.toLong()
        } else {
            bytesPerRow * height
        }
    return totalBytes.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
}

internal expect fun registerApplePlatformTranscoders(registry: CoreRegistry)
