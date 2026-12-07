@file:OptIn(ExperimentalWasmJsInterop::class)
@file:Suppress("TooManyFunctions")

package com.bumptech.glide.compose

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import org.jetbrains.skia.Bitmap as SkiaBitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.ImageInfo

private const val RGBA_BYTES_PER_PIXEL = 4
private const val ALPHA_BYTE_OFFSET = 3
private const val OPAQUE_ALPHA_BYTE = 0xFF.toByte()

private val scratchCanvasState: JsAny = jsCreateScratchCanvasState()

internal fun extractRgbaFromJsImageBitmap(imageBitmap: JsAny, width: Int, height: Int): ByteArray? {
    val pixelCountLong = width.toLong() * height.toLong()
    val maxPixels = Int.MAX_VALUE.toLong() / RGBA_BYTES_PER_PIXEL.toLong()
    val expected =
        if (pixelCountLong in 1L..maxPixels) {
            (pixelCountLong * RGBA_BYTES_PER_PIXEL.toLong()).toInt()
        } else {
            0
        }
    val rgbaData =
        if (expected > 0 && jsPrepareScratchCanvas(scratchCanvasState, width, height)) {
            jsReadScratchCanvasRgba(scratchCanvasState, imageBitmap, width, height)
        } else {
            null
        }
    return if (rgbaData != null && jsTypedArrayLength(rgbaData) >= expected) {
        ByteArray(expected) { index -> jsTypedArrayGet(rgbaData, index).toByte() }
    } else {
        null
    }
}

internal fun releaseWasmScratchCanvas() {
    jsReleaseScratchCanvasState(scratchCanvasState)
}

internal fun hasActiveWasmScratchCanvas(): Boolean = jsHasActiveScratchCanvas(scratchCanvasState)

internal fun activeWasmScratchCanvasKind(): String? = jsActiveScratchCanvasKind(scratchCanvasState)

@Suppress("TooGenericExceptionCaught")
internal fun rgbaBytesToComposeImageBitmap(
    rgbaBytes: ByteArray,
    width: Int,
    height: Int,
    hasAlpha: Boolean,
): ImageBitmap? {
    val pixelCountLong = width.toLong() * height.toLong()
    val expectedBytesLong = pixelCountLong * RGBA_BYTES_PER_PIXEL.toLong()
    val isInvalid =
        width <= 0 ||
            height <= 0 ||
            expectedBytesLong > Int.MAX_VALUE.toLong() ||
            rgbaBytes.size.toLong() < expectedBytesLong
    return if (isInvalid) {
        null
    } else {
        val normalizedBytes =
            if (hasAlpha) {
                rgbaBytes
            } else {
                normalizeOpaqueRgbaAlpha(rgbaBytes, expectedBytesLong.toInt())
            }
        val alphaType = if (hasAlpha) ColorAlphaType.UNPREMUL else ColorAlphaType.OPAQUE
        val imageInfo =
            ImageInfo(
                width = width,
                height = height,
                colorType = ColorType.RGBA_8888,
                alphaType = alphaType,
            )
        installRgbaIntoComposeImageBitmap(imageInfo, normalizedBytes, width * RGBA_BYTES_PER_PIXEL)
    }
}

@Suppress("TooGenericExceptionCaught")
private fun installRgbaIntoComposeImageBitmap(
    imageInfo: ImageInfo,
    rgbaBytes: ByteArray,
    rowBytes: Int,
): ImageBitmap? =
    try {
        val bitmap = SkiaBitmap()
        val installed =
            try {
                bitmap.installPixels(imageInfo, rgbaBytes, rowBytes)
            } catch (t: Throwable) {
                closeSkiaBitmapSafely(bitmap)
                throw t
            }
        if (installed) {
            bitmap.setImmutable()
            bitmap.asComposeImageBitmap()
        } else {
            closeSkiaBitmapSafely(bitmap)
            val skiaImage = SkiaImage.makeRaster(imageInfo, rgbaBytes, rowBytes)
            try {
                skiaImage.toComposeImageBitmap()
            } finally {
                closeSkiaImageSafely(skiaImage)
            }
        }
    } catch (_: Throwable) {
        // Headless environments without Skiko CanvasKit WASM initialized fall back safely.
        null
    }

private fun normalizeOpaqueRgbaAlpha(rgbaBytes: ByteArray, byteCount: Int): ByteArray {
    var needsNormalization = false
    var offset = ALPHA_BYTE_OFFSET
    while (offset < byteCount) {
        if (rgbaBytes[offset] != OPAQUE_ALPHA_BYTE) {
            needsNormalization = true
            break
        }
        offset += RGBA_BYTES_PER_PIXEL
    }
    return if (!needsNormalization) {
        rgbaBytes
    } else {
        val copy = rgbaBytes.copyOf(byteCount)
        var writeOffset = ALPHA_BYTE_OFFSET
        while (writeOffset < byteCount) {
            copy[writeOffset] = OPAQUE_ALPHA_BYTE
            writeOffset += RGBA_BYTES_PER_PIXEL
        }
        copy
    }
}

@Suppress("TooGenericExceptionCaught")
internal fun skiaImageToComposeImageBitmap(
    skiaImage: SkiaImage,
    closeSourceImage: Boolean,
): ImageBitmap? =
    if (skiaImage.isClosed || skiaImage.width <= 0 || skiaImage.height <= 0) {
        if (closeSourceImage) {
            closeSkiaImageSafely(skiaImage)
        }
        null
    } else {
        try {
            skiaImage.toComposeImageBitmap()
        } catch (_: Throwable) {
            null
        } finally {
            if (closeSourceImage) {
                closeSkiaImageSafely(skiaImage)
            }
        }
    }

@Suppress("TooGenericExceptionCaught")
internal fun closeSkiaImageSafely(image: SkiaImage?) {
    if (image != null && !image.isClosed) {
        try {
            image.close()
        } catch (_: Throwable) {
            // Already closed or disposed.
        }
    }
}

@Suppress("TooGenericExceptionCaught")
internal fun closeSkiaBitmapSafely(bitmap: SkiaBitmap?) {
    if (bitmap != null && !bitmap.isClosed) {
        try {
            bitmap.close()
        } catch (_: Throwable) {
            // Already closed or disposed.
        }
    }
}

@Suppress("TooGenericExceptionCaught")
internal fun closeSkiaCodecSafely(codec: Codec?) {
    if (codec != null && !codec.isClosed) {
        try {
            codec.close()
        } catch (_: Throwable) {
            // Already closed or disposed.
        }
    }
}

@Suppress("TooGenericExceptionCaught")
internal fun closeSkiaDataSafely(data: Data?) {
    if (data != null && !data.isClosed) {
        try {
            data.close()
        } catch (_: Throwable) {
            // Already closed or disposed.
        }
    }
}

@Suppress("TooGenericExceptionCaught")
internal fun closeComposeImageBitmapSafely(imageBitmap: ImageBitmap?) {
    if (imageBitmap != null) {
        val skiaBitmap =
            try {
                imageBitmap.asSkiaBitmap()
            } catch (_: Throwable) {
                null
            }
        closeSkiaBitmapSafely(skiaBitmap)
    }
}

@Suppress("TooGenericExceptionCaught")
internal fun isComposeImageBitmapClosed(imageBitmap: ImageBitmap): Boolean =
    try {
        imageBitmap.asSkiaBitmap().isClosed
    } catch (_: Throwable) {
        false
    }

private fun jsCreateScratchCanvasState(): JsAny =
    js("({ canvas: null, ctx: null, kind: null, source: null })")

private fun jsHasActiveScratchCanvas(state: JsAny): Boolean = js("state.canvas != null")

private fun jsActiveScratchCanvasKind(state: JsAny): String? =
    js("state.kind != null ? String(state.kind) : null")

private fun jsReleaseScratchCanvasState(state: JsAny): Unit =
    js(
        """{
            if (state.canvas != null) {
                try {
                    state.canvas.width = 0;
                    state.canvas.height = 0;
                } catch (_e) {}
            }
            state.canvas = null;
            state.ctx = null;
            state.kind = null;
            state.source = null;
        }"""
    )

private fun jsPrepareScratchCanvas(state: JsAny, width: Int, height: Int): Boolean {
    val targetKind = jsAvailableScratchKind()
    if (targetKind == null) {
        jsReleaseScratchCanvasState(state)
        return false
    }
    return if (jsReuseExistingScratchCanvas(state, targetKind, width, height)) {
        true
    } else {
        jsReleaseScratchCanvasState(state)
        jsInitializeScratchCanvas(state, targetKind, width, height)
    }
}

private fun jsAvailableScratchKind(): String? =
    js(
        """{
            if (typeof globalThis.OffscreenCanvas === 'function') {
                return 'offscreen';
            }
            if (typeof globalThis.document !== 'undefined' &&
                globalThis.document !== null &&
                typeof globalThis.document.createElement === 'function') {
                return 'dom';
            }
            return null;
        }"""
    )

private fun jsReuseExistingScratchCanvas(
    state: JsAny,
    kind: String,
    width: Int,
    height: Int,
): Boolean =
    js(
        """{
            const targetSource = kind === 'offscreen'
                ? globalThis.OffscreenCanvas
                : globalThis.document;
            if (state.canvas != null && state.ctx != null &&
                state.kind === kind && state.source === targetSource) {
                state.canvas.width = width;
                state.canvas.height = height;
                return true;
            }
            return false;
        }"""
    )

private fun jsInitializeScratchCanvas(
    state: JsAny,
    kind: String,
    width: Int,
    height: Int,
): Boolean =
    js(
        """{
            try {
                const source = kind === 'offscreen'
                    ? globalThis.OffscreenCanvas
                    : globalThis.document;
                const canvas = kind === 'offscreen'
                    ? new source(width, height)
                    : source.createElement('canvas');
                if (canvas == null || typeof canvas.getContext !== 'function') {
                    return false;
                }
                if (kind === 'dom') {
                    if (canvas.style != null) {
                        canvas.style.display = 'none';
                    }
                    canvas.width = width;
                    canvas.height = height;
                }
                let ctx = null;
                try {
                    ctx = canvas.getContext('2d', { willReadFrequently: true });
                } catch (_e) {
                    ctx = null;
                }
                if (ctx == null) {
                    ctx = canvas.getContext('2d');
                }
                if (ctx == null) {
                    canvas.width = 0;
                    canvas.height = 0;
                    return false;
                }
                state.canvas = canvas;
                state.ctx = ctx;
                state.kind = kind;
                state.source = source;
                return true;
            } catch (_e) {
                return false;
            }
        }"""
    )

private fun jsReadScratchCanvasRgba(
    state: JsAny,
    imageBitmap: JsAny,
    width: Int,
    height: Int,
): JsAny? =
    js(
        """{
            const canvas = state.canvas;
            const ctx = state.ctx;
            if (canvas == null || ctx == null) {
                return null;
            }
            try {
                if (typeof ctx.clearRect === 'function') {
                    ctx.clearRect(0, 0, width, height);
                }
                ctx.drawImage(imageBitmap, 0, 0, width, height);
                const imageData = ctx.getImageData(0, 0, width, height);
                return imageData != null ? imageData.data : null;
            } catch (_e) {
                return null;
            } finally {
                try {
                    canvas.width = 0;
                    canvas.height = 0;
                } catch (_e2) {}
            }
        }"""
    )

private fun jsTypedArrayLength(arr: JsAny): Int = js("arr.length | 0")

private fun jsTypedArrayGet(arr: JsAny, index: Int): Int = js("arr[index] | 0")
