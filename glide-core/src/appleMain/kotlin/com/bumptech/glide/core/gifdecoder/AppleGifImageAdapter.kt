@file:OptIn(ExperimentalForeignApi::class)

package com.bumptech.glide.core.gifdecoder

import com.bumptech.glide.core.ApplePlatformImage
import com.bumptech.glide.core.ApplePlatformImageResource
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGBitmapContextCreateImage
import platform.CoreGraphics.CGBitmapContextGetBytesPerRow
import platform.CoreGraphics.CGBitmapContextGetData
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.kCGBitmapByteOrder32Big

/**
 * Apple pixel adapter converting [CoreGifDecoder]'s platform-independent [GifFrameBuffer] (packed
 * ARGB_8888 `IntArray`) into CoreGraphics [CGImageRef]s, [ApplePlatformImage]s, and
 * [ApplePlatformImageResource]s via `CGBitmapContextCreate` + `CGBitmapContextCreateImage`.
 *
 * CoreGraphics owns the backing bitmap buffer (allocated via `data = null`), avoiding dangling
 * Kotlin array pointers after `CGContextRelease`. All CoreGraphics handles (`CGColorSpaceRef`,
 * `CGContextRef`, and unowned `CGImageRef` on error) are released in `finally` blocks.
 */
public object AppleGifImageAdapter {
    private const val BITS_PER_COMPONENT = 8UL
    private const val BYTES_PER_PIXEL = 4
    private const val GREEN_OFFSET = 1
    private const val BLUE_OFFSET = 2
    private const val ALPHA_OFFSET = 3
    private const val SHIFT_ALPHA = 24
    private const val SHIFT_RED = 16
    private const val SHIFT_GREEN = 8
    private const val CHANNEL_MASK = 0xFF
    private const val ALPHA_OPAQUE = 0xFF
    private const val PREMULTIPLY_ROUNDING = 127

    /**
     * Converts [frame] into a newly created (+1 retained) CoreGraphics [CGImageRef].
     *
     * Callers are responsible for releasing the returned [CGImageRef] via `CGImageRelease` (or
     * wrapping it in [ApplePlatformImage] / [toPlatformImage]).
     *
     * @throws IllegalArgumentException if [frame] has non-positive dimensions or insufficient pixel
     *   count for `width * height`.
     */
    public fun toCGImage(frame: GifFrameBuffer): CGImageRef {
        val width = frame.width
        val height = frame.height
        require(width > 0 && height > 0) {
            "GifFrameBuffer dimensions must be positive: ${width}x$height"
        }
        val expectedPixels = width.toLong() * height.toLong()
        require(frame.pixels.size.toLong() >= expectedPixels) {
            "GifFrameBuffer pixel buffer too small: ${frame.pixels.size} < $expectedPixels"
        }

        val colorSpace =
            checkNotNull(CGColorSpaceCreateDeviceRGB()) {
                "Failed to allocate DeviceRGB CGColorSpace"
            }
        return try {
            val alphaInfo =
                if (frame.hasAlpha) {
                    CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value
                } else {
                    CGImageAlphaInfo.kCGImageAlphaNoneSkipLast.value
                }
            val bitmapInfo = alphaInfo or kCGBitmapByteOrder32Big
            val context =
                checkNotNull(
                    CGBitmapContextCreate(
                        data = null,
                        width = width.convert(),
                        height = height.convert(),
                        bitsPerComponent = BITS_PER_COMPONENT.convert(),
                        bytesPerRow = 0u,
                        space = colorSpace,
                        bitmapInfo = bitmapInfo,
                    )
                ) {
                    "Failed to allocate CGBitmapContext for ${width}x$height GIF frame"
                }
            try {
                val rawBuffer =
                    checkNotNull(CGBitmapContextGetData(context)) {
                        "CGBitmapContextGetData returned null"
                    }
                val bytesPerRow = CGBitmapContextGetBytesPerRow(context).toInt()
                writeArgbPixelsToRgbaBuffer(
                    pixels = frame.pixels,
                    width = width,
                    height = height,
                    hasAlpha = frame.hasAlpha,
                    dest = rawBuffer.reinterpret(),
                    destBytesPerRow = bytesPerRow,
                )
                checkNotNull(CGBitmapContextCreateImage(context)) {
                    "CGBitmapContextCreateImage returned null"
                }
            } finally {
                CGContextRelease(context)
            }
        } finally {
            CGColorSpaceRelease(colorSpace)
        }
    }

    /** Converts [frame] into an [ApplePlatformImage] owning the created [CGImageRef]. */
    public fun toPlatformImage(frame: GifFrameBuffer): ApplePlatformImage {
        val cgImage = toCGImage(frame)
        var owned = false
        return try {
            ApplePlatformImage(cgImage).also { owned = true }
        } finally {
            if (!owned) {
                CGImageRelease(cgImage)
            }
        }
    }

    /**
     * Converts [frame] into an [ApplePlatformImageResource] with an optional [onRecycle] callback.
     */
    public fun toResource(
        frame: GifFrameBuffer,
        onRecycle: ((ApplePlatformImage) -> Unit)? = null,
    ): ApplePlatformImageResource = ApplePlatformImageResource(toPlatformImage(frame), onRecycle)

    /**
     * Decodes the current frame from [decoder] via [CoreGifDecoder.getNextFrame] and adapts it into
     * an [ApplePlatformImage], or returns `null` if no frame is available.
     */
    public fun decodeNextFrame(decoder: CoreGifDecoder): ApplePlatformImage? {
        val frame = decoder.getNextFrame() ?: return null
        return toPlatformImage(frame)
    }

    @Suppress("LongParameterList", "NestedBlockDepth")
    private fun writeArgbPixelsToRgbaBuffer(
        pixels: IntArray,
        width: Int,
        height: Int,
        hasAlpha: Boolean,
        dest: kotlinx.cinterop.CPointer<ByteVar>,
        destBytesPerRow: Int,
    ) {
        var srcIndex = 0
        for (row in 0 until height) {
            var dstOffset = row * destBytesPerRow
            for (col in 0 until width) {
                val argb = pixels[srcIndex++]
                val r = (argb ushr SHIFT_RED) and CHANNEL_MASK
                val g = (argb ushr SHIFT_GREEN) and CHANNEL_MASK
                val b = argb and CHANNEL_MASK
                if (!hasAlpha) {
                    dest[dstOffset] = r.toByte()
                    dest[dstOffset + GREEN_OFFSET] = g.toByte()
                    dest[dstOffset + BLUE_OFFSET] = b.toByte()
                    dest[dstOffset + ALPHA_OFFSET] = ALPHA_OPAQUE.toByte()
                } else {
                    val a = (argb ushr SHIFT_ALPHA) and CHANNEL_MASK
                    when (a) {
                        ALPHA_OPAQUE -> {
                            dest[dstOffset] = r.toByte()
                            dest[dstOffset + GREEN_OFFSET] = g.toByte()
                            dest[dstOffset + BLUE_OFFSET] = b.toByte()
                            dest[dstOffset + ALPHA_OFFSET] = ALPHA_OPAQUE.toByte()
                        }
                        0 -> {
                            dest[dstOffset] = 0
                            dest[dstOffset + GREEN_OFFSET] = 0
                            dest[dstOffset + BLUE_OFFSET] = 0
                            dest[dstOffset + ALPHA_OFFSET] = 0
                        }
                        else -> {
                            dest[dstOffset] =
                                ((r * a + PREMULTIPLY_ROUNDING) / ALPHA_OPAQUE).toByte()
                            dest[dstOffset + GREEN_OFFSET] =
                                ((g * a + PREMULTIPLY_ROUNDING) / ALPHA_OPAQUE).toByte()
                            dest[dstOffset + BLUE_OFFSET] =
                                ((b * a + PREMULTIPLY_ROUNDING) / ALPHA_OPAQUE).toByte()
                            dest[dstOffset + ALPHA_OFFSET] = a.toByte()
                        }
                    }
                }
                dstOffset += BYTES_PER_PIXEL
            }
        }
    }
}

/** Convenience extension converting this [GifFrameBuffer] into an [ApplePlatformImage]. */
public fun GifFrameBuffer.toApplePlatformImage(): ApplePlatformImage =
    AppleGifImageAdapter.toPlatformImage(this)
