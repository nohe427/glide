package com.bumptech.glide.core

import com.bumptech.glide.core.gifdecoder.CoreGifDecoder

/**
 * Platform-independent contract for a decoded image across Glide KMP targets (Android `Bitmap` /
 * `Drawable`, JVM `BufferedImage`, Apple `CGImage` / `UIImage`, WasmJs `ImageBitmap` /
 * `ImageData`).
 */
public interface PlatformImage {
    /** Intrinsic width of the image in pixels (non-negative). */
    public val width: Int

    /** Intrinsic height of the image in pixels (non-negative). */
    public val height: Int

    /**
     * Approximate memory footprint of this image in bytes used by
     * [com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache].
     *
     * Implementations must return a stable, non-negative value even if underlying platform pixel
     * storage is later recycled or released.
     */
    public val byteSize: Int

    /** Whether this decoded image carries multi-frame animation data. */
    public val isAnimated: Boolean
        get() = false
}

internal expect fun platformAnimatedGifDecoder(image: PlatformImage): CoreGifDecoder?
