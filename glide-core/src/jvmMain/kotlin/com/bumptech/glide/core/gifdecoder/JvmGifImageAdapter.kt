package com.bumptech.glide.core.gifdecoder

import com.bumptech.glide.core.JvmPlatformImage
import com.bumptech.glide.core.JvmPlatformImageResource
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt

/**
 * JVM pixel adapter converting [CoreGifDecoder]'s platform-independent [GifFrameBuffer] (packed
 * ARGB_8888 `IntArray`) into [BufferedImage]s, [JvmPlatformImage]s, and
 * [JvmPlatformImageResource]s.
 */
public object JvmGifImageAdapter {
    /**
     * Converts [frame] into a newly allocated [BufferedImage] of type [imageType] (defaulting to
     * [BufferedImage.TYPE_INT_ARGB] when [GifFrameBuffer.hasAlpha] is `true`, or
     * [BufferedImage.TYPE_INT_RGB] when opaque).
     *
     * @throws IllegalArgumentException if [frame] has non-positive dimensions or insufficient pixel
     *   count for `width * height`.
     */
    public fun toBufferedImage(
        frame: GifFrameBuffer,
        imageType: Int = defaultImageType(frame),
    ): BufferedImage {
        require(frame.width > 0 && frame.height > 0) {
            "GifFrameBuffer dimensions must be positive: ${frame.width}x${frame.height}"
        }
        val expectedPixels = frame.width.toLong() * frame.height.toLong()
        require(frame.pixels.size.toLong() >= expectedPixels) {
            "GifFrameBuffer pixel buffer too small: ${frame.pixels.size} < $expectedPixels"
        }
        val image = BufferedImage(frame.width, frame.height, imageType)
        if (imageType == BufferedImage.TYPE_INT_ARGB) {
            val dest = (image.raster.dataBuffer as DataBufferInt).data
            System.arraycopy(frame.pixels, 0, dest, 0, expectedPixels.toInt())
        } else {
            image.setRGB(0, 0, frame.width, frame.height, frame.pixels, 0, frame.width)
        }
        return image
    }

    /** Converts [frame] into a [JvmPlatformImage]. */
    public fun toPlatformImage(
        frame: GifFrameBuffer,
        imageType: Int = defaultImageType(frame),
    ): JvmPlatformImage = JvmPlatformImage(toBufferedImage(frame, imageType))

    /** Converts [frame] into a [JvmPlatformImageResource] with an optional [onRecycle] hook. */
    public fun toResource(
        frame: GifFrameBuffer,
        imageType: Int = defaultImageType(frame),
        onRecycle: ((JvmPlatformImage) -> Unit)? = null,
    ): JvmPlatformImageResource =
        JvmPlatformImageResource(toPlatformImage(frame, imageType), onRecycle)

    /**
     * Decodes the current frame from [decoder] via [CoreGifDecoder.getNextFrame] and adapts it into
     * a [JvmPlatformImage], or returns `null` if no frame is available.
     */
    public fun decodeNextFrame(decoder: CoreGifDecoder, imageType: Int? = null): JvmPlatformImage? {
        val frame = decoder.getNextFrame() ?: return null
        return toPlatformImage(frame, imageType ?: defaultImageType(frame))
    }

    private fun defaultImageType(frame: GifFrameBuffer): Int =
        if (frame.hasAlpha) BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB
}

/** Convenience extension converting this [GifFrameBuffer] into a JVM [BufferedImage]. */
public fun GifFrameBuffer.toBufferedImage(
    imageType: Int = if (hasAlpha) BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB
): BufferedImage = JvmGifImageAdapter.toBufferedImage(this, imageType)

/** Convenience extension converting this [GifFrameBuffer] into a [JvmPlatformImage]. */
public fun GifFrameBuffer.toJvmPlatformImage(
    imageType: Int = if (hasAlpha) BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB
): JvmPlatformImage = JvmGifImageAdapter.toPlatformImage(this, imageType)
