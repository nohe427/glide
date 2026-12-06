package com.bumptech.glide.core.gifdecoder

/**
 * Platform-independent decoded GIF frame snapshot containing packed ARGB_8888 pixels.
 *
 * Platform adapters (Android `Bitmap`, JVM `BufferedImage`, Apple `CGImage`, WasmJs `ImageData`)
 * wrap this buffer into their native image representation.
 *
 * @property width Width of the decoded frame in pixels.
 * @property height Height of the decoded frame in pixels.
 * @property pixels Packed ARGB_8888 pixels in row-major order (`pixels[y * width + x]`).
 * @property hasAlpha Whether this frame may contain transparent pixels.
 */
public class GifFrameBuffer(
    public val width: Int,
    public val height: Int,
    public val pixels: IntArray,
    public val hasAlpha: Boolean,
) {
    /** Returns the packed ARGB_8888 pixel value at coordinates ([x], [y]). */
    public fun getPixel(x: Int, y: Int): Int {
        require(x in 0 until width) { "x=$x out of bounds for width=$width" }
        require(y in 0 until height) { "y=$y out of bounds for height=$height" }
        return pixels[y * width + x]
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GifFrameBuffer) return false
        return width == other.width &&
            height == other.height &&
            hasAlpha == other.hasAlpha &&
            pixels.contentEquals(other.pixels)
    }

    override fun hashCode(): Int {
        var result = width
        result = HASH_MULTIPLIER * result + height
        result = HASH_MULTIPLIER * result + hasAlpha.hashCode()
        result = HASH_MULTIPLIER * result + pixels.contentHashCode()
        return result
    }

    override fun toString(): String =
        "GifFrameBuffer(width=$width, height=$height, pixels=${pixels.size}, hasAlpha=$hasAlpha)"

    private companion object {
        private const val HASH_MULTIPLIER = 31
    }
}
