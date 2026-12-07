@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.compose

import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.WasmPlatformImage
import com.bumptech.glide.core.gifdecoder.GifFrameBuffer
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.ImageInfo

private const val RGBA_BYTES_PER_PIXEL = 4

internal actual fun PlatformImage.platformToPainter(filterQuality: FilterQuality): Painter =
    when (this) {
        is WasmPlatformImage -> wasmImageToPainter(this, filterQuality)
        else -> EmptyPlatformImagePainter(width, height)
    }

@Suppress("TooGenericExceptionCaught")
internal actual fun gifFrameBufferToImageBitmap(frame: GifFrameBuffer): ImageBitmap? {
    val rgbaBytes = argbPixelsToRgbaBytes(frame.pixels, frame.width, frame.height) ?: return null
    return try {
        rgbaBytesToComposeImageBitmap(
            rgbaBytes = rgbaBytes,
            width = frame.width,
            height = frame.height,
            hasAlpha = frame.hasAlpha,
        )
    } catch (_: Throwable) {
        // Headless Node.js environments without Skiko CanvasKit WASM fall back safely.
        null
    }
}

@Suppress("TooGenericExceptionCaught")
private fun wasmImageToPainter(image: WasmPlatformImage, filterQuality: FilterQuality): Painter {
    val rgbaBytes =
        if (image.isRecycled || image.width <= 0 || image.height <= 0) {
            null
        } else if (image.isImageBitmapBacked) {
            image.imageBitmap?.let { jsBitmap ->
                extractRgbaFromJsImageBitmap(jsBitmap, image.width, image.height)
            }
        } else {
            image.pixels?.let { argbPixels ->
                argbPixelsToRgbaBytes(argbPixels, image.width, image.height)
            }
        }
    val composeBitmap =
        if (rgbaBytes != null) {
            try {
                rgbaBytesToComposeImageBitmap(
                    rgbaBytes = rgbaBytes,
                    width = image.width,
                    height = image.height,
                    hasAlpha = image.hasAlpha,
                )
            } catch (_: Throwable) {
                // Headless Node.js environments without Skiko CanvasKit WASM fall back safely.
                null
            }
        } else {
            null
        }
    return if (composeBitmap != null) {
        BitmapPainter(composeBitmap, filterQuality = filterQuality)
    } else {
        EmptyPlatformImagePainter(image.width, image.height)
    }
}

private fun rgbaBytesToComposeImageBitmap(
    rgbaBytes: ByteArray,
    width: Int,
    height: Int,
    hasAlpha: Boolean,
): ImageBitmap {
    val alphaType = if (hasAlpha) ColorAlphaType.UNPREMUL else ColorAlphaType.OPAQUE
    val imageInfo =
        ImageInfo(
            width = width,
            height = height,
            colorType = ColorType.RGBA_8888,
            alphaType = alphaType,
        )
    return SkiaImage.makeRaster(imageInfo, rgbaBytes, width * RGBA_BYTES_PER_PIXEL)
        .toComposeImageBitmap()
}

private fun extractRgbaFromJsImageBitmap(imageBitmap: JsAny, width: Int, height: Int): ByteArray? {
    val pixelCountLong = width.toLong() * height.toLong()
    val maxPixels = Int.MAX_VALUE.toLong() / RGBA_BYTES_PER_PIXEL.toLong()
    val expected =
        if (pixelCountLong in 1L..maxPixels) {
            (pixelCountLong * RGBA_BYTES_PER_PIXEL.toLong()).toInt()
        } else {
            0
        }
    val rgbaData = if (expected > 0) jsExtractImageBitmapRgba(imageBitmap, width, height) else null
    return if (rgbaData != null && jsTypedArrayLength(rgbaData) >= expected) {
        ByteArray(expected) { index -> jsTypedArrayGet(rgbaData, index).toByte() }
    } else {
        null
    }
}

private fun jsExtractImageBitmapRgba(imageBitmap: JsAny, width: Int, height: Int): JsAny? =
    js(
        """{
            try {
                let canvas = null;
                if (typeof globalThis.OffscreenCanvas === 'function') {
                    canvas = new globalThis.OffscreenCanvas(width, height);
                } else if (typeof globalThis.document !== 'undefined' &&
                    typeof globalThis.document.createElement === 'function') {
                    canvas = globalThis.document.createElement('canvas');
                    canvas.width = width;
                    canvas.height = height;
                }
                if (canvas == null) {
                    return null;
                }
                const ctx = canvas.getContext('2d');
                if (ctx == null) {
                    return null;
                }
                ctx.drawImage(imageBitmap, 0, 0, width, height);
                return ctx.getImageData(0, 0, width, height).data;
            } catch (_e) {
                return null;
            }
        }"""
    )

private fun jsTypedArrayLength(arr: JsAny): Int = js("arr.length | 0")

private fun jsTypedArrayGet(arr: JsAny, index: Int): Int = js("arr[index] | 0")
