@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.core.gifdecoder

import com.bumptech.glide.core.WasmPlatformImage
import com.bumptech.glide.core.WasmPlatformImageResource
import com.bumptech.glide.core.awaitJsPromise
import com.bumptech.glide.core.jsCreateImageBitmap
import com.bumptech.glide.core.jsCreateImageData
import com.bumptech.glide.core.jsHasCreateImageBitmap
import com.bumptech.glide.core.jsHasImageData
import com.bumptech.glide.core.jsImageBitmapClose
import com.bumptech.glide.core.jsNewUint8ClampedArray
import com.bumptech.glide.core.jsUint8ClampedArraySet
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import kotlin.js.ExperimentalWasmJsInterop

/**
 * WebAssembly pixel adapter converting [CoreGifDecoder]'s platform-independent [GifFrameBuffer]
 * (packed ARGB_8888 `IntArray`) into [WasmPlatformImage]s and [WasmPlatformImageResource]s.
 *
 * Supports both synchronous pixel-buffer-backed [WasmPlatformImage] creation (working in both
 * browsers and headless Node.js without DOM APIs) and browser `ImageData` -> `createImageBitmap`
 * GPU texture upload via [toImageBitmapPlatformImage].
 */
public object WasmGifImageAdapter {
    private const val BYTES_PER_PIXEL = 4
    private const val GREEN_OFFSET = 1
    private const val BLUE_OFFSET = 2
    private const val ALPHA_OFFSET = 3
    private const val SHIFT_ALPHA = 24
    private const val SHIFT_RED = 16
    private const val SHIFT_GREEN = 8
    private const val CHANNEL_MASK = 0xFF
    private const val ALPHA_OPAQUE = 0xFF

    /**
     * Converts [frame] into a pixel-buffer-backed [WasmPlatformImage] synchronously.
     *
     * @throws IllegalArgumentException if [frame] has non-positive dimensions or insufficient pixel
     *   count for `width * height`.
     */
    public fun toPlatformImage(frame: GifFrameBuffer): WasmPlatformImage =
        WasmPlatformImage.fromPixels(
            width = frame.width,
            height = frame.height,
            pixels = frame.pixels,
            hasAlpha = frame.hasAlpha,
        )

    /**
     * Converts [frame] into a [WasmPlatformImageResource] with an optional [onRecycle] callback.
     */
    public fun toResource(
        frame: GifFrameBuffer,
        onRecycle: ((WasmPlatformImage) -> Unit)? = null,
    ): WasmPlatformImageResource = WasmPlatformImageResource(toPlatformImage(frame), onRecycle)

    /**
     * Decodes the current frame from [decoder] via [CoreGifDecoder.getNextFrame] and adapts it into
     * a pixel-buffer-backed [WasmPlatformImage], or returns `null` if no frame is available.
     */
    public fun decodeNextFrame(decoder: CoreGifDecoder): WasmPlatformImage? {
        val frame = decoder.getNextFrame() ?: return null
        return toPlatformImage(frame)
    }

    /**
     * Parses [gifBytes] with [CoreGifHeaderParser] and [CoreGifDecoder], decodes the first frame,
     * and adapts it into a pixel-buffer-backed [WasmPlatformImage], or returns `null` if [gifBytes]
     * is not a valid GIF with at least one decodable frame.
     */
    public fun decodeFirstFrame(
        gifBytes: ByteArray,
        arrayPool: CoreLruArrayPool = CoreLruArrayPool(),
    ): WasmPlatformImage? {
        val header =
            if (gifBytes.isEmpty()) null else CoreGifHeaderParser().setData(gifBytes).parseHeader()
        if (header == null || header.status != CoreGifDecoder.STATUS_OK || header.frameCount <= 0) {
            return null
        }
        val decoder = CoreGifDecoder(header, gifBytes, sampleSize = 1, arrayPool = arrayPool)
        return try {
            decoder.advance()
            decodeNextFrame(decoder)
        } finally {
            decoder.clear()
        }
    }

    /**
     * Converts [frame]'s packed ARGB_8888 pixels into an RGBA `Uint8ClampedArray`, wraps it in a
     * browser `ImageData`, and uploads it into a GPU-backed `ImageBitmap` via
     * `createImageBitmap(imageData)`.
     *
     * @throws IllegalArgumentException if [frame] has invalid dimensions or insufficient pixels.
     * @throws UnsupportedOperationException if `ImageData` or `createImageBitmap` is unavailable in
     *   the current runtime.
     */
    public suspend fun toImageBitmapPlatformImage(frame: GifFrameBuffer): WasmPlatformImage {
        val width = frame.width
        val height = frame.height
        require(width > 0 && height > 0) {
            "GifFrameBuffer dimensions must be positive: ${width}x$height"
        }
        val pixelCount = width.toLong() * height.toLong()
        require(pixelCount <= Int.MAX_VALUE / BYTES_PER_PIXEL) {
            "GifFrameBuffer pixel count overflows RGBA byte buffer: " +
                "${width}x$height ($pixelCount pixels)"
        }
        require(frame.pixels.size.toLong() >= pixelCount) {
            "GifFrameBuffer pixel buffer too small: ${frame.pixels.size} < $pixelCount"
        }
        if (!jsHasImageData() || !jsHasCreateImageBitmap()) {
            throw UnsupportedOperationException(
                "Browser ImageData and createImageBitmap APIs are required to upload GIF frames " +
                    "to ImageBitmap."
            )
        }

        val byteCount = (pixelCount * BYTES_PER_PIXEL.toLong()).toInt()
        val rgba = jsNewUint8ClampedArray(byteCount)
        val pixels = frame.pixels
        val hasAlpha = frame.hasAlpha
        var dst = 0
        for (i in 0 until pixelCount.toInt()) {
            val argb = pixels[i]
            val r = (argb ushr SHIFT_RED) and CHANNEL_MASK
            val g = (argb ushr SHIFT_GREEN) and CHANNEL_MASK
            val b = argb and CHANNEL_MASK
            val a = if (hasAlpha) (argb ushr SHIFT_ALPHA) and CHANNEL_MASK else ALPHA_OPAQUE
            jsUint8ClampedArraySet(rgba, dst, r)
            jsUint8ClampedArraySet(rgba, dst + GREEN_OFFSET, g)
            jsUint8ClampedArraySet(rgba, dst + BLUE_OFFSET, b)
            jsUint8ClampedArraySet(rgba, dst + ALPHA_OFFSET, a)
            dst += BYTES_PER_PIXEL
        }

        val imageData = jsCreateImageData(rgba, width, height)
        val bitmap =
            checkNotNull(
                awaitJsPromise(jsCreateImageBitmap(imageData), onDiscarded = ::jsImageBitmapClose)
            ) {
                "createImageBitmap(imageData) resolved to null"
            }
        return WasmPlatformImage.fromImageBitmap(bitmap, hasAlpha = hasAlpha)
    }
}

/** Convenience extension converting this [GifFrameBuffer] into a [WasmPlatformImage]. */
public fun GifFrameBuffer.toWasmPlatformImage(): WasmPlatformImage =
    WasmGifImageAdapter.toPlatformImage(this)
