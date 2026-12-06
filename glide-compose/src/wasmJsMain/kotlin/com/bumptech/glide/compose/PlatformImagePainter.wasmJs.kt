@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.compose

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.WasmPlatformImage
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.ImageInfo

private const val RGBA_BYTES_PER_PIXEL = 4
private const val SHIFT_ALPHA = 24
private const val SHIFT_RED = 16
private const val SHIFT_GREEN = 8
private const val BYTE_MASK = 0xFF
private const val OFFSET_GREEN = 1
private const val OFFSET_BLUE = 2
private const val OFFSET_ALPHA = 3

public actual fun PlatformImage.toPainter(): Painter =
    when (this) {
        is WasmPlatformImage -> wasmImageToPainter(this)
        else -> EmptyPlatformImagePainter(width, height)
    }

@Suppress("TooGenericExceptionCaught")
private fun wasmImageToPainter(image: WasmPlatformImage): Painter {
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
        BitmapPainter(composeBitmap)
    } else {
        EmptyPlatformImagePainter(image.width, image.height)
    }
}

internal fun argbPixelsToRgbaBytes(pixels: IntArray, width: Int, height: Int): ByteArray? {
    val pixelCountLong = width.toLong() * height.toLong()
    val byteCountLong = pixelCountLong * RGBA_BYTES_PER_PIXEL.toLong()
    if (
        pixelCountLong <= 0L ||
            byteCountLong > Int.MAX_VALUE.toLong() ||
            pixels.size.toLong() < pixelCountLong
    ) {
        return null
    }
    val pixelCount = pixelCountLong.toInt()
    val rgba = ByteArray(byteCountLong.toInt())
    for (i in 0 until pixelCount) {
        val argb = pixels[i]
        val offset = i * RGBA_BYTES_PER_PIXEL
        rgba[offset] = ((argb ushr SHIFT_RED) and BYTE_MASK).toByte()
        rgba[offset + OFFSET_GREEN] = ((argb ushr SHIFT_GREEN) and BYTE_MASK).toByte()
        rgba[offset + OFFSET_BLUE] = (argb and BYTE_MASK).toByte()
        rgba[offset + OFFSET_ALPHA] = ((argb ushr SHIFT_ALPHA) and BYTE_MASK).toByte()
    }
    return rgba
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
