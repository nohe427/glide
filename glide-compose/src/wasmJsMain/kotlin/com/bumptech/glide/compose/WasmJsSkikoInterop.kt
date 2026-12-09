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
import kotlin.wasm.unsafe.Pointer
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.wasmMemory
import kotlin.wasm.unsafe.withScopedMemoryAllocator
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
private const val WASM_STAGING_BUFFER_BYTES = 65_536
private const val LONG_BYTE_COUNT = 8
private const val LONG_ALIGN_MASK = LONG_BYTE_COUNT - 1
private const val BYTE_OFFSET_1 = 1
private const val BYTE_OFFSET_2 = 2
private const val BYTE_OFFSET_3 = 3
private const val BYTE_OFFSET_4 = 4
private const val BYTE_OFFSET_5 = 5
private const val BYTE_OFFSET_6 = 6
private const val BYTE_OFFSET_7 = 7
private const val BYTE_SHIFT_1 = 8
private const val BYTE_SHIFT_2 = 16
private const val BYTE_SHIFT_3 = 24
private const val BYTE_SHIFT_4 = 32
private const val BYTE_SHIFT_5 = 40
private const val BYTE_SHIFT_6 = 48
private const val BYTE_SHIFT_7 = 56

private val scratchCanvasState: JsAny = jsCreateScratchCanvasState()

internal fun extractRgbaFromJsImageBitmap(imageBitmap: JsAny, width: Int, height: Int): ByteArray? {
    val pixelCountLong = if (width > 0 && height > 0) width.toLong() * height.toLong() else 0L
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
        copyJsBytesToByteArray(rgbaData, expected)
    } else {
        null
    }
}

@OptIn(UnsafeWasmMemoryApi::class)
private fun copyJsBytesToByteArray(rgbaData: JsAny, expectedBytes: Int): ByteArray {
    val out = ByteArray(expectedBytes)
    val chunkSize = minOf(expectedBytes, WASM_STAGING_BUFFER_BYTES)
    withScopedMemoryAllocator { allocator ->
        val stagingPtr = allocator.allocate(chunkSize)
        val stagingAddress = stagingPtr.address.toInt()
        var offset = 0
        while (offset < expectedBytes) {
            val chunkLen = minOf(chunkSize, expectedBytes - offset)
            jsCopyTypedArrayChunkToWasmMemory(
                arr = rgbaData,
                srcOffset = offset,
                length = chunkLen,
                dstPtr = stagingAddress,
                memory = wasmMemory,
            )
            readLinearMemoryToByteArray(
                src = stagingPtr,
                dst = out,
                dstOffset = offset,
                length = chunkLen,
            )
            offset += chunkLen
        }
    }
    return out
}

@OptIn(UnsafeWasmMemoryApi::class)
private fun readLinearMemoryToByteArray(src: Pointer, dst: ByteArray, dstOffset: Int, length: Int) {
    var i = 0
    val longLimit = length - (length and LONG_ALIGN_MASK)
    while (i < longLimit) {
        val word = (src + i).loadLong()
        val outIdx = dstOffset + i
        dst[outIdx] = word.toByte()
        dst[outIdx + BYTE_OFFSET_1] = (word ushr BYTE_SHIFT_1).toByte()
        dst[outIdx + BYTE_OFFSET_2] = (word ushr BYTE_SHIFT_2).toByte()
        dst[outIdx + BYTE_OFFSET_3] = (word ushr BYTE_SHIFT_3).toByte()
        dst[outIdx + BYTE_OFFSET_4] = (word ushr BYTE_SHIFT_4).toByte()
        dst[outIdx + BYTE_OFFSET_5] = (word ushr BYTE_SHIFT_5).toByte()
        dst[outIdx + BYTE_OFFSET_6] = (word ushr BYTE_SHIFT_6).toByte()
        dst[outIdx + BYTE_OFFSET_7] = (word ushr BYTE_SHIFT_7).toByte()
        i += LONG_BYTE_COUNT
    }
    while (i < length) {
        dst[dstOffset + i] = (src + i).loadByte()
        i++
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
        var writeOffset = offset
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

private fun jsCopyTypedArrayChunkToWasmMemory(
    arr: JsAny,
    srcOffset: Int,
    length: Int,
    dstPtr: Int,
    memory: JsAny,
): Unit =
    js(
        """{
            const dst = new Uint8Array(memory.buffer, dstPtr >>> 0, length);
            const sub = arr.subarray;
            if (typeof sub === 'function') {
                try {
                    dst.set(sub.call(arr, srcOffset, srcOffset + length));
                    return;
                } catch (_e) {}
            }
            for (let i = 0; i < length; i++) {
                dst[i] = arr[srcOffset + i];
            }
        }"""
    )
