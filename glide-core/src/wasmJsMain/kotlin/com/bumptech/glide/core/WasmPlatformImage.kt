@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.core

import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.GifAnimationPayload
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.util.CoreLogger
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.reflect.KClass
import kotlinx.coroutines.CancellationException

private const val RGBA_BYTES_PER_PIXEL = 4L
private const val WASM_PLATFORM_IMAGE_TAG = "WasmPlatformImage"

@Suppress("TooGenericExceptionCaught")
internal inline fun <T> runJsInteropChecked(operation: String, block: () -> T): T =
    try {
        block()
    } catch (t: Throwable) {
        if (t is CancellationException || t is Error || t is Exception) {
            throw t
        }
        val detail = t.message?.takeIf { it.isNotEmpty() }
        val message = if (detail != null) "$operation: $detail" else operation
        throw IllegalStateException(message, t)
    }

@Suppress("TooGenericExceptionCaught")
@OptIn(ExperimentalWasmJsInterop::class)
internal fun closeImageBitmapQuietly(bitmap: JsAny) {
    try {
        jsImageBitmapClose(bitmap)
    } catch (t: Throwable) {
        if (t is CancellationException || t is Error) {
            throw t
        }
        if (CoreLogger.isLoggable(WASM_PLATFORM_IMAGE_TAG, CoreLogger.DEBUG)) {
            CoreLogger.d(WASM_PLATFORM_IMAGE_TAG, "Failed closing ImageBitmap", t)
        }
    }
}

/**
 * WebAssembly implementation of [PlatformImage] supporting both browser GPU-backed `ImageBitmap`
 * handles and pure-Kotlin packed ARGB_8888 pixel buffers (for example animated GIF frames from
 * [com.bumptech.glide.core.gifdecoder.CoreGifDecoder] or headless Node.js runs).
 *
 * Dimensions and [byteSize] (`width * height * 4`, overflow-guarded) are measured eagerly at
 * construction time so [com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache] accounts for
 * pixel storage deterministically even after [recycle] releases the underlying `ImageBitmap` via
 * `imageBitmap.close()`.
 */
public class WasmPlatformImage
private constructor(
    measuredWidth: Int,
    measuredHeight: Int,
    /** Whether this image may contain an alpha channel or transparent pixels. */
    public val hasAlpha: Boolean,
    imageBitmap: JsAny?,
    pixels: IntArray?,
    private val animatedGif: GifAnimationPayload? = null,
) : PlatformImage {
    private val storedWidth: Int = measuredWidth.coerceAtLeast(0)
    private val storedHeight: Int = measuredHeight.coerceAtLeast(0)
    private val storedByteSize: Int =
        (calculateRgbaByteSize(storedWidth, storedHeight).toLong() +
                (animatedGif?.bytes?.size?.toLong() ?: 0L))
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()
    private val backedByImageBitmap: Boolean = imageBitmap != null
    private val recycled = AtomicBoolean(false)
    private var imageBitmapRef: JsAny? = imageBitmap
    private var pixelBufferRef: IntArray? = pixels

    override val width: Int
        get() = storedWidth

    override val height: Int
        get() = storedHeight

    override val byteSize: Int
        get() = storedByteSize

    override val isAnimated: Boolean
        get() = animatedGif != null

    internal fun createGifDecoder(): CoreGifDecoder? = animatedGif?.createDecoder()

    /** Returns `true` if [recycle] has already released this image's backing resources. */
    public val isRecycled: Boolean
        get() = recycled.value

    /** Returns `true` if this image wraps a browser `ImageBitmap` handle. */
    public val isImageBitmapBacked: Boolean
        get() = backedByImageBitmap

    /**
     * Returns the packed ARGB_8888 pixel buffer for pixel-backed images, or `null` if this image is
     * backed by a browser `ImageBitmap`.
     *
     * @throws IllegalStateException if this image has already been recycled via [recycle].
     */
    public val pixels: IntArray?
        get() {
            check(!recycled.value) { "WasmPlatformImage has already been recycled" }
            return pixelBufferRef
        }

    /**
     * Returns the underlying JS `ImageBitmap` handle for browser-decoded images, or `null` if this
     * image is pixel-buffer backed.
     *
     * @throws IllegalStateException if this image has already been recycled via [recycle].
     */
    @ExperimentalWasmJsInterop
    public val imageBitmap: JsAny?
        get() {
            check(!recycled.value) { "WasmPlatformImage has already been recycled" }
            return imageBitmapRef
        }

    /**
     * Releases GPU memory by calling `imageBitmap.close()` (for `ImageBitmap`-backed images) and
     * clears internal buffer references.
     *
     * Idempotent: subsequent calls after the first release are no-ops.
     */
    public fun recycle() {
        if (recycled.compareAndSet(false, true)) {
            val bitmap = imageBitmapRef
            imageBitmapRef = null
            pixelBufferRef = null
            if (bitmap != null) {
                closeImageBitmapQuietly(bitmap)
            }
        }
    }

    override fun toString(): String =
        "WasmPlatformImage(width=$width, height=$height, byteSize=$byteSize, " +
            "imageBitmapBacked=$isImageBitmapBacked, recycled=$isRecycled)"

    public companion object {
        /**
         * Creates a [WasmPlatformImage] owning a browser `ImageBitmap` handle.
         *
         * Dimensions are read eagerly from `imageBitmap.width` and `imageBitmap.height`.
         */
        @ExperimentalWasmJsInterop
        @Suppress("TooGenericExceptionCaught")
        public fun fromImageBitmap(
            imageBitmap: JsAny,
            hasAlpha: Boolean = true,
        ): WasmPlatformImage {
            val measuredWidth: Int
            val measuredHeight: Int
            try {
                measuredWidth =
                    runJsInteropChecked("Failed reading ImageBitmap.width") {
                            jsImageBitmapWidth(imageBitmap)
                        }
                        .coerceAtLeast(0)
                measuredHeight =
                    runJsInteropChecked("Failed reading ImageBitmap.height") {
                            jsImageBitmapHeight(imageBitmap)
                        }
                        .coerceAtLeast(0)
            } catch (t: Throwable) {
                closeImageBitmapQuietly(imageBitmap)
                throw t
            }
            return WasmPlatformImage(
                measuredWidth = measuredWidth,
                measuredHeight = measuredHeight,
                hasAlpha = hasAlpha,
                imageBitmap = imageBitmap,
                pixels = null,
            )
        }

        /**
         * Creates a pixel-buffer-backed [WasmPlatformImage] from packed ARGB_8888 [pixels] in
         * row-major order.
         *
         * Copies [pixels] defensively so subsequent caller mutations cannot corrupt cached images.
         *
         * @throws IllegalArgumentException if [width] or [height] is non-positive or [pixels] has
         *   fewer than `width * height` elements.
         */
        public fun fromPixels(
            width: Int,
            height: Int,
            pixels: IntArray,
            hasAlpha: Boolean = true,
        ): WasmPlatformImage =
            createFromPixels(
                width = width,
                height = height,
                pixels = pixels,
                hasAlpha = hasAlpha,
                animatedGif = null,
            )

        internal fun fromPixelsWithAnimation(
            width: Int,
            height: Int,
            pixels: IntArray,
            hasAlpha: Boolean = true,
            animatedGif: GifAnimationPayload?,
        ): WasmPlatformImage =
            createFromPixels(
                width = width,
                height = height,
                pixels = pixels,
                hasAlpha = hasAlpha,
                animatedGif = animatedGif,
            )

        private fun createFromPixels(
            width: Int,
            height: Int,
            pixels: IntArray,
            hasAlpha: Boolean,
            animatedGif: GifAnimationPayload?,
        ): WasmPlatformImage {
            require(width > 0 && height > 0) {
                "WasmPlatformImage dimensions must be positive: ${width}x$height"
            }
            val expectedPixels = width.toLong() * height.toLong()
            require(pixels.size.toLong() >= expectedPixels) {
                "WasmPlatformImage pixel buffer too small: ${pixels.size} < $expectedPixels"
            }
            return WasmPlatformImage(
                measuredWidth = width,
                measuredHeight = height,
                hasAlpha = hasAlpha,
                imageBitmap = null,
                pixels = pixels.copyOf(expectedPixels.toInt()),
                animatedGif = animatedGif,
            )
        }

        /**
         * Computes the RGBA_8888 memory footprint (`width * height * 4`) in bytes, safely guarded
         * against integer overflow and clamped to `[0, Int.MAX_VALUE]`.
         */
        public fun calculateRgbaByteSize(width: Int, height: Int): Int {
            val result =
                if (width <= 0 || height <= 0) {
                    0
                } else {
                    val w = width.toLong()
                    val h = height.toLong()
                    val maxPixels = Int.MAX_VALUE.toLong() / RGBA_BYTES_PER_PIXEL
                    if (w > maxPixels / h) {
                        Int.MAX_VALUE
                    } else {
                        (w * h * RGBA_BYTES_PER_PIXEL).toInt()
                    }
                }
            return result
        }
    }
}

internal actual fun platformAnimatedGifDecoder(image: PlatformImage): CoreGifDecoder? =
    (image as? WasmPlatformImage)?.createGifDecoder()

/**
 * [CoreResource] wrapping a [WasmPlatformImage] with idempotent [recycle] behavior.
 *
 * When [onRecycle] is provided, [recycle] delegates cleanup to [onRecycle]; otherwise it invokes
 * [WasmPlatformImage.recycle] to release GPU memory (`imageBitmap.close()`).
 */
public class WasmPlatformImageResource(
    private val image: WasmPlatformImage,
    private val onRecycle: ((WasmPlatformImage) -> Unit)? = null,
) : CoreResource<WasmPlatformImage> {
    private val recycled = AtomicBoolean(false)

    override val resourceClass: KClass<WasmPlatformImage> = WasmPlatformImage::class

    override fun get(): WasmPlatformImage = image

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
