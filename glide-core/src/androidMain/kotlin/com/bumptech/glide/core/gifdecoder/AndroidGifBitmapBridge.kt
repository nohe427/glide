package com.bumptech.glide.core.gifdecoder

import android.graphics.Bitmap
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.AndroidPlatformImageResource

/**
 * Android pixel bridge converting [CoreGifDecoder]'s platform-independent [GifFrameBuffer] (packed
 * ARGB_8888 `IntArray`) into Android [Bitmap]s, [AndroidPlatformImage.BitmapImage]s, and
 * [AndroidPlatformImageResource]s.
 */
public object AndroidGifBitmapBridge {
    /**
     * Converts [frame] into a newly allocated Android [Bitmap] with [config] (defaulting to
     * [Bitmap.Config.ARGB_8888]).
     *
     * @throws IllegalArgumentException if [frame] has non-positive dimensions or insufficient pixel
     *   count for `width * height`.
     */
    public fun toBitmap(
        frame: GifFrameBuffer,
        config: Bitmap.Config = Bitmap.Config.ARGB_8888,
    ): Bitmap {
        require(frame.width > 0 && frame.height > 0) {
            "GifFrameBuffer dimensions must be positive: ${frame.width}x${frame.height}"
        }
        val expectedPixels = frame.width.toLong() * frame.height.toLong()
        require(frame.pixels.size.toLong() >= expectedPixels) {
            "GifFrameBuffer pixel buffer too small: ${frame.pixels.size} < $expectedPixels"
        }
        val bitmap = Bitmap.createBitmap(frame.width, frame.height, config)
        bitmap.setPixels(frame.pixels, 0, frame.width, 0, 0, frame.width, frame.height)
        bitmap.setHasAlpha(frame.hasAlpha)
        return bitmap
    }

    /** Converts [frame] into an [AndroidPlatformImage.BitmapImage]. */
    public fun toPlatformImage(
        frame: GifFrameBuffer,
        config: Bitmap.Config = Bitmap.Config.ARGB_8888,
    ): AndroidPlatformImage.BitmapImage = AndroidPlatformImage.BitmapImage(toBitmap(frame, config))

    /**
     * Converts [frame] into an [AndroidPlatformImageResource] with an optional [onRecycle] hook.
     */
    public fun toResource(
        frame: GifFrameBuffer,
        config: Bitmap.Config = Bitmap.Config.ARGB_8888,
        onRecycle: ((AndroidPlatformImage) -> Unit)? = null,
    ): AndroidPlatformImageResource =
        AndroidPlatformImageResource(toPlatformImage(frame, config), onRecycle)
}

/** Convenience extension converting this [GifFrameBuffer] into an Android [Bitmap]. */
public fun GifFrameBuffer.toAndroidBitmap(config: Bitmap.Config = Bitmap.Config.ARGB_8888): Bitmap =
    AndroidGifBitmapBridge.toBitmap(this, config)

/**
 * Convenience extension converting this [GifFrameBuffer] into an
 * [AndroidPlatformImage.BitmapImage].
 */
public fun GifFrameBuffer.toAndroidPlatformImage(
    config: Bitmap.Config = Bitmap.Config.ARGB_8888
): AndroidPlatformImage.BitmapImage = AndroidGifBitmapBridge.toPlatformImage(this, config)
