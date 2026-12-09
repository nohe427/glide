@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.core.load.resource.bitmap

import com.bumptech.glide.core.WasmPlatformImage
import com.bumptech.glide.core.jsCreateImageData
import com.bumptech.glide.core.jsHasImageData
import com.bumptech.glide.core.jsNewUint8ClampedArray
import com.bumptech.glide.core.jsUint8ArrayGet
import com.bumptech.glide.core.jsUint8ClampedArraySet
import com.bumptech.glide.core.load.CoreEncodeStrategy
import com.bumptech.glide.core.load.CoreOption
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceEncoder
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.model.CoreDataUrlLoader
import com.bumptech.glide.core.util.CoreLogger
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlinx.coroutines.CancellationException
import okio.BufferedSink
import okio.IOException

/**
 * Internal WebAssembly [CoreResourceEncoder] serializing [WasmPlatformImage] resources to disk
 * cache.
 * - In browser DOM environments (`document.createElement('canvas')`), draws GPU-backed
 *   `ImageBitmap` or pixel-backed `ImageData` onto a scratch 2D `<canvas>` and synchronously
 *   exports PNG (preserving alpha) or JPEG/WebP via `canvas.toDataURL(...)`.
 * - In Web Workers (`OffscreenCanvas`) or headless environments without DOM `<canvas>`, falls back
 *   to a zero-dependency stored-DEFLATE PNG writer for pixel buffers or `OffscreenCanvas` RGBA
 *   readback when PNG is selected or auto-resolved.
 * - Animated GIF [WasmPlatformImage]s are skipped (`false`), matching Android/JVM/Apple encoders so
 *   disk cache never flattens multi-frame animations into a static frame.
 */
internal class WasmPlatformImageEncoder : CoreResourceEncoder<WasmPlatformImage> {
    override fun getEncodeStrategy(options: CoreOptions): CoreEncodeStrategy =
        CoreEncodeStrategy.TRANSFORMED

    @Suppress("ReturnCount")
    override fun encode(
        data: CoreResource<WasmPlatformImage>,
        sink: BufferedSink,
        options: CoreOptions,
    ): Boolean {
        val image = data.get()
        if (image.isAnimated) {
            if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                CoreLogger.d(TAG, "Skipping WasmPlatformImageEncoder for animated GIF image")
            }
            return false
        }
        if (image.isRecycled || image.width <= 0 || image.height <= 0) {
            return false
        }

        val explicitFormat = options.get(COMPRESSION_FORMAT)?.trim()?.lowercase()
        val isExplicitFormat = !explicitFormat.isNullOrEmpty()
        val format = resolveFormat(image.hasAlpha, explicitFormat) ?: return false
        val quality =
            (options.get(COMPRESSION_QUALITY) ?: DEFAULT_COMPRESSION_QUALITY).coerceIn(
                MIN_COMPRESSION_QUALITY,
                MAX_COMPRESSION_QUALITY,
            )

        val pixels = image.pixels
        if (pixels != null) {
            return encodePixels(
                width = image.width,
                height = image.height,
                hasAlpha = image.hasAlpha,
                pixels = pixels,
                format = format,
                isExplicitFormat = isExplicitFormat,
                quality = quality,
                sink = sink,
            )
        }

        val bitmap =
            try {
                image.imageBitmap
            } catch (e: IllegalStateException) {
                logFailure("WasmPlatformImage was recycled before encoding", e)
                return false
            } ?: return false

        return encodeImageBitmap(
            bitmap = bitmap,
            width = image.width,
            height = image.height,
            hasAlpha = image.hasAlpha,
            format = format,
            isExplicitFormat = isExplicitFormat,
            quality = quality,
            sink = sink,
        )
    }

    @Suppress("LongParameterList", "ReturnCount")
    private fun encodePixels(
        width: Int,
        height: Int,
        hasAlpha: Boolean,
        pixels: IntArray,
        format: EncodeFormat,
        isExplicitFormat: Boolean,
        quality: Int,
        sink: BufferedSink,
    ): Boolean {
        val dataUrl =
            guardJsInterop("Failed encoding pixel buffer via canvas") {
                if (jsHasDocumentCanvas() && jsHasImageData()) {
                    val rgba = argbPixelsToRgbaClampedArray(pixels, width, height, hasAlpha)
                    if (rgba != null) {
                        val imageData = jsCreateImageData(rgba, width, height)
                        jsEncodeCanvasToDataUrl(
                            source = imageData,
                            isImageData = true,
                            width = width,
                            height = height,
                            mimeType = format.mimeType,
                            quality = quality.toDouble() / MAX_COMPRESSION_QUALITY.toDouble(),
                        )
                    } else {
                        null
                    }
                } else {
                    null
                }
            }
        if (dataUrl != null && writeDataUrlToSink(dataUrl, sink)) {
            return true
        }
        return if (format == EncodeFormat.PNG || !isExplicitFormat) {
            PureKotlinPngWriter.writeFromArgbPixels(width, height, hasAlpha, pixels, sink)
        } else {
            false
        }
    }

    @Suppress("LongParameterList", "ReturnCount")
    private fun encodeImageBitmap(
        bitmap: JsAny,
        width: Int,
        height: Int,
        hasAlpha: Boolean,
        format: EncodeFormat,
        isExplicitFormat: Boolean,
        quality: Int,
        sink: BufferedSink,
    ): Boolean {
        val dataUrl =
            guardJsInterop("Failed encoding ImageBitmap via canvas") {
                if (jsHasDocumentCanvas()) {
                    jsEncodeCanvasToDataUrl(
                        source = bitmap,
                        isImageData = false,
                        width = width,
                        height = height,
                        mimeType = format.mimeType,
                        quality = quality.toDouble() / MAX_COMPRESSION_QUALITY.toDouble(),
                    )
                } else {
                    null
                }
            }
        if (dataUrl != null && writeDataUrlToSink(dataUrl, sink)) {
            return true
        }
        if (format == EncodeFormat.PNG || !isExplicitFormat) {
            val rgbaBytes =
                guardJsInterop("Failed extracting ImageBitmap pixels via OffscreenCanvas") {
                    if (jsHasOffscreenCanvas()) {
                        jsExtractOffscreenCanvasRgba(bitmap, width, height)
                    } else {
                        null
                    }
                }
            if (rgbaBytes != null) {
                return PureKotlinPngWriter.writeFromRgbaArray(
                    width = width,
                    height = height,
                    hasAlpha = hasAlpha,
                    rgba = rgbaBytes,
                    sink = sink,
                )
            }
        }
        return false
    }

    private fun argbPixelsToRgbaClampedArray(
        pixels: IntArray,
        width: Int,
        height: Int,
        hasAlpha: Boolean,
    ): JsAny? {
        val pixelCount = width.toLong() * height.toLong()
        val maxPixels = Int.MAX_VALUE / RGBA_BYTES_PER_PIXEL
        if (pixelCount <= 0L || pixelCount > maxPixels || pixels.size.toLong() < pixelCount) {
            return null
        }
        return guardJsInterop("Failed allocating RGBA Uint8ClampedArray") {
            val rgba = jsNewUint8ClampedArray((pixelCount * RGBA_BYTES_PER_PIXEL).toInt())
            var dst = 0
            for (i in 0 until pixelCount.toInt()) {
                val argb = pixels[i]
                val r = (argb ushr SHIFT_RED) and BYTE_MASK
                val g = (argb ushr SHIFT_GREEN) and BYTE_MASK
                val b = argb and BYTE_MASK
                val a = if (hasAlpha) (argb ushr SHIFT_ALPHA) and BYTE_MASK else BYTE_MASK
                jsUint8ClampedArraySet(rgba, dst, r)
                jsUint8ClampedArraySet(rgba, dst + GREEN_OFFSET, g)
                jsUint8ClampedArraySet(rgba, dst + BLUE_OFFSET, b)
                jsUint8ClampedArraySet(rgba, dst + ALPHA_OFFSET, a)
                dst += RGBA_BYTES_PER_PIXEL
            }
            rgba
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private inline fun <T> guardJsInterop(operation: String, block: () -> T): T? =
        try {
            block()
        } catch (t: Throwable) {
            if (t is CancellationException || t is Error) {
                throw t
            }
            logFailure(operation, t)
            null
        }

    @Suppress("ReturnCount")
    private fun writeDataUrlToSink(dataUrl: String, sink: BufferedSink): Boolean {
        val bytes =
            try {
                CoreDataUrlLoader.decode(dataUrl)
            } catch (e: IllegalArgumentException) {
                logFailure("Canvas toDataURL returned invalid data URL", e)
                return false
            }
        if (bytes.isEmpty()) {
            return false
        }
        return try {
            sink.write(bytes)
            true
        } catch (e: IOException) {
            logFailure("Failed to write canvas-encoded WasmPlatformImage to sink", e)
            false
        }
    }

    private fun resolveFormat(hasAlpha: Boolean, explicit: String?): EncodeFormat? =
        when {
            explicit.isNullOrEmpty() -> if (hasAlpha) EncodeFormat.PNG else EncodeFormat.JPEG
            explicit == FORMAT_PNG || explicit == MIME_PNG -> EncodeFormat.PNG
            explicit == FORMAT_JPEG || explicit == FORMAT_JPG || explicit == MIME_JPEG ->
                EncodeFormat.JPEG
            explicit == FORMAT_WEBP || explicit == MIME_WEBP -> EncodeFormat.WEBP
            else -> null
        }

    private fun logFailure(message: String, error: Throwable) {
        if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
            CoreLogger.d(TAG, message, error)
        }
    }

    private enum class EncodeFormat(val mimeType: String) {
        PNG(MIME_PNG),
        JPEG(MIME_JPEG),
        WEBP(MIME_WEBP),
    }

    companion object {
        private const val TAG = "WasmPlatformImgEnc"
        private const val FORMAT_PNG = "png"
        private const val FORMAT_JPEG = "jpeg"
        private const val FORMAT_JPG = "jpg"
        private const val FORMAT_WEBP = "webp"
        private const val MIME_PNG = "image/png"
        private const val MIME_JPEG = "image/jpeg"
        private const val MIME_WEBP = "image/webp"
        private const val MIN_COMPRESSION_QUALITY = 0
        private const val DEFAULT_COMPRESSION_QUALITY = 90
        private const val MAX_COMPRESSION_QUALITY = 100
        private const val RGBA_BYTES_PER_PIXEL = 4
        private const val GREEN_OFFSET = 1
        private const val BLUE_OFFSET = 2
        private const val ALPHA_OFFSET = 3
        private const val SHIFT_ALPHA = 24
        private const val SHIFT_RED = 16
        private const val SHIFT_GREEN = 8
        private const val BYTE_MASK = 0xFF

        val COMPRESSION_QUALITY: CoreOption<Int> =
            CoreOption.memory(
                "com.bumptech.glide.load.resource.bitmap.BitmapEncoder.CompressionQuality",
                DEFAULT_COMPRESSION_QUALITY,
            )

        val COMPRESSION_FORMAT: CoreOption<String> =
            CoreOption.memory(
                "com.bumptech.glide.load.resource.bitmap.BitmapEncoder.CompressionFormat"
            )
    }
}

@Suppress("MagicNumber")
private object PureKotlinPngWriter {
    private const val BITS_PER_SAMPLE = 8
    private const val COLOR_TYPE_RGB = 2
    private const val COLOR_TYPE_RGBA = 6
    private const val RGB_BYTES_PER_PIXEL = 3
    private const val RGBA_BYTES_PER_PIXEL = 4
    private const val IHDR_DATA_LENGTH = 13
    private const val ZLIB_HEADER_CMF = 0x78
    private const val ZLIB_HEADER_FLG = 0x01
    private const val ZLIB_HEADER_BYTES = 2L
    private const val DEFLATE_HEADER_BYTES = 5L
    private const val ADLER32_BYTES = 4L
    private const val BLOCK_CAPACITY = 16384
    private const val ADLER_MOD = 65521
    private const val SHIFT_24 = 24
    private const val SHIFT_16 = 16
    private const val SHIFT_8 = 8
    private const val BYTE_MASK = 0xFF
    private const val SHORT_MASK = 0xFFFF
    private const val CRC_BITS_PER_BYTE = 8
    private const val CRC_POLY = 0xEDB88320.toInt()
    private const val CRC_TABLE_SIZE = 256

    private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val IHDR_TYPE =
        byteArrayOf('I'.code.toByte(), 'H'.code.toByte(), 'D'.code.toByte(), 'R'.code.toByte())
    private val IDAT_TYPE =
        byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), 'A'.code.toByte(), 'T'.code.toByte())
    private val IEND_CHUNK =
        byteArrayOf(
            0x00,
            0x00,
            0x00,
            0x00,
            'I'.code.toByte(),
            'E'.code.toByte(),
            'N'.code.toByte(),
            'D'.code.toByte(),
            0xAE.toByte(),
            0x42,
            0x60,
            0x82.toByte(),
        )

    private val CRC_TABLE: IntArray =
        IntArray(CRC_TABLE_SIZE) { n ->
            var c = n
            repeat(CRC_BITS_PER_BYTE) {
                c = if ((c and 1) != 0) CRC_POLY xor (c ushr 1) else c ushr 1
            }
            c
        }

    fun writeFromArgbPixels(
        width: Int,
        height: Int,
        hasAlpha: Boolean,
        pixels: IntArray,
        sink: BufferedSink,
    ): Boolean {
        val pixelCount = width.toLong() * height.toLong()
        if (pixelCount <= 0L || pixels.size.toLong() < pixelCount) {
            return false
        }
        return writePng(width, height, hasAlpha, sink) { writer ->
            var idx = 0
            for (y in 0 until height) {
                writer.pushByte(0)
                for (x in 0 until width) {
                    val argb = pixels[idx++]
                    writer.pushByte((argb ushr SHIFT_16) and BYTE_MASK)
                    writer.pushByte((argb ushr SHIFT_8) and BYTE_MASK)
                    writer.pushByte(argb and BYTE_MASK)
                    if (hasAlpha) {
                        writer.pushByte((argb ushr SHIFT_24) and BYTE_MASK)
                    }
                }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun writeFromRgbaArray(
        width: Int,
        height: Int,
        hasAlpha: Boolean,
        rgba: JsAny,
        sink: BufferedSink,
    ): Boolean {
        val pixelCount = width.toLong() * height.toLong()
        if (pixelCount <= 0L) {
            return false
        }
        return try {
            writePng(width, height, hasAlpha, sink) { writer ->
                var idx = 0
                for (y in 0 until height) {
                    writer.pushByte(0)
                    for (x in 0 until width) {
                        writer.pushByte(jsUint8ArrayGet(rgba, idx))
                        writer.pushByte(jsUint8ArrayGet(rgba, idx + 1))
                        writer.pushByte(jsUint8ArrayGet(rgba, idx + 2))
                        if (hasAlpha) {
                            writer.pushByte(jsUint8ArrayGet(rgba, idx + 3))
                        }
                        idx += RGBA_BYTES_PER_PIXEL
                    }
                }
            }
        } catch (t: Throwable) {
            if (t is CancellationException || t is Error || t is Exception) {
                throw t
            }
            false
        }
    }

    @Suppress("ReturnCount")
    private inline fun writePng(
        width: Int,
        height: Int,
        hasAlpha: Boolean,
        sink: BufferedSink,
        feedScanlines: (StoredZlibChunkWriter) -> Unit,
    ): Boolean {
        val bpp = if (hasAlpha) RGBA_BYTES_PER_PIXEL else RGB_BYTES_PER_PIXEL
        val rowBytes = 1L + width.toLong() * bpp.toLong()
        val totalRawBytes = height.toLong() * rowBytes
        if (totalRawBytes <= 0L) {
            return false
        }
        val numBlocks = (totalRawBytes + BLOCK_CAPACITY - 1L) / BLOCK_CAPACITY
        val idatLength =
            ZLIB_HEADER_BYTES + numBlocks * DEFLATE_HEADER_BYTES + totalRawBytes + ADLER32_BYTES
        if (idatLength > Int.MAX_VALUE.toLong()) {
            return false
        }

        return try {
            sink.write(PNG_SIGNATURE)
            writeIhdrChunk(width, height, hasAlpha, sink)
            val writer = StoredZlibChunkWriter(sink, idatLength.toInt(), totalRawBytes)
            writer.beginIdat()
            feedScanlines(writer)
            writer.finishIdat()
            sink.write(IEND_CHUNK)
            true
        } catch (_: IOException) {
            false
        }
    }

    private fun writeIhdrChunk(width: Int, height: Int, hasAlpha: Boolean, sink: BufferedSink) {
        val data = ByteArray(IHDR_DATA_LENGTH)
        writeIntBeToArray(data, 0, width)
        writeIntBeToArray(data, 4, height)
        data[8] = BITS_PER_SAMPLE.toByte()
        data[9] = (if (hasAlpha) COLOR_TYPE_RGBA else COLOR_TYPE_RGB).toByte()
        data[10] = 0
        data[11] = 0
        data[12] = 0
        sink.writeInt(IHDR_DATA_LENGTH)
        sink.write(IHDR_TYPE)
        sink.write(data)
        var crc = updateCrc32(-1, IHDR_TYPE, 0, IHDR_TYPE.size)
        crc = updateCrc32(crc, data, 0, data.size)
        sink.writeInt(crc xor -1)
    }

    private fun writeIntBeToArray(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value ushr SHIFT_24).toByte()
        target[offset + 1] = (value ushr SHIFT_16).toByte()
        target[offset + 2] = (value ushr SHIFT_8).toByte()
        target[offset + 3] = value.toByte()
    }

    private fun updateCrc32(initialCrc: Int, data: ByteArray, offset: Int, length: Int): Int {
        var crc = initialCrc
        for (i in offset until offset + length) {
            val tableIdx = (crc xor data[i].toInt()) and BYTE_MASK
            crc = CRC_TABLE[tableIdx] xor (crc ushr CRC_BITS_PER_BYTE)
        }
        return crc
    }

    private class StoredZlibChunkWriter(
        private val sink: BufferedSink,
        private val idatLength: Int,
        private val expectedRawBytes: Long,
    ) {
        private val blockBuffer = ByteArray(BLOCK_CAPACITY)
        private val headerScratch = ByteArray(DEFLATE_HEADER_BYTES.toInt())
        private var blockOffset = 0
        private var writtenRawBytes = 0L
        private var crc = -1
        private var s1 = 1
        private var s2 = 0

        fun beginIdat() {
            sink.writeInt(idatLength)
            sink.write(IDAT_TYPE)
            crc = updateCrc32(-1, IDAT_TYPE, 0, IDAT_TYPE.size)
            headerScratch[0] = ZLIB_HEADER_CMF.toByte()
            headerScratch[1] = ZLIB_HEADER_FLG.toByte()
            sink.write(headerScratch, 0, ZLIB_HEADER_BYTES.toInt())
            crc = updateCrc32(crc, headerScratch, 0, ZLIB_HEADER_BYTES.toInt())
        }

        fun pushByte(value: Int) {
            val byteVal = value and BYTE_MASK
            s1 = (s1 + byteVal) % ADLER_MOD
            s2 = (s2 + s1) % ADLER_MOD
            blockBuffer[blockOffset++] = byteVal.toByte()
            writtenRawBytes++
            if (blockOffset == BLOCK_CAPACITY) {
                flushBlock(isFinal = writtenRawBytes == expectedRawBytes)
            }
        }

        fun finishIdat() {
            if (blockOffset > 0) {
                flushBlock(isFinal = true)
            }
            val adler = (s2 shl SHIFT_16) or s1
            writeIntBeToArray(headerScratch, 0, adler)
            sink.write(headerScratch, 0, ADLER32_BYTES.toInt())
            crc = updateCrc32(crc, headerScratch, 0, ADLER32_BYTES.toInt())
            sink.writeInt(crc xor -1)
        }

        private fun flushBlock(isFinal: Boolean) {
            val len = blockOffset
            val nlen = len xor SHORT_MASK
            headerScratch[0] = if (isFinal) 1 else 0
            headerScratch[1] = (len and BYTE_MASK).toByte()
            headerScratch[2] = ((len ushr SHIFT_8) and BYTE_MASK).toByte()
            headerScratch[3] = (nlen and BYTE_MASK).toByte()
            headerScratch[4] = ((nlen ushr SHIFT_8) and BYTE_MASK).toByte()
            sink.write(headerScratch, 0, DEFLATE_HEADER_BYTES.toInt())
            crc = updateCrc32(crc, headerScratch, 0, DEFLATE_HEADER_BYTES.toInt())
            sink.write(blockBuffer, 0, len)
            crc = updateCrc32(crc, blockBuffer, 0, len)
            blockOffset = 0
        }
    }
}

private fun jsHasDocumentCanvas(): Boolean =
    js(
        """{
            try {
                return typeof document !== 'undefined' &&
                    document !== null &&
                    typeof document.createElement === 'function';
            } catch (_e) {
                return false;
            }
        }"""
    )

private fun jsHasOffscreenCanvas(): Boolean =
    js(
        """{
            try {
                return typeof globalThis !== 'undefined' &&
                    typeof globalThis.OffscreenCanvas === 'function';
            } catch (_e) {
                return false;
            }
        }"""
    )

private fun jsEncodeCanvasToDataUrl(
    source: JsAny,
    isImageData: Boolean,
    width: Int,
    height: Int,
    mimeType: String,
    quality: Double,
): String? =
    js(
        """{
            try {
                if (typeof document === 'undefined' || !document ||
                    typeof document.createElement !== 'function') {
                    return null;
                }
                const canvas = document.createElement('canvas');
                if (!canvas || typeof canvas.getContext !== 'function' ||
                    typeof canvas.toDataURL !== 'function') {
                    return null;
                }
                canvas.width = width;
                canvas.height = height;
                const ctx = canvas.getContext('2d');
                if (!ctx) {
                    canvas.width = 0;
                    canvas.height = 0;
                    return null;
                }
                if (isImageData) {
                    if (typeof ctx.putImageData !== 'function') {
                        canvas.width = 0;
                        canvas.height = 0;
                        return null;
                    }
                    ctx.putImageData(source, 0, 0);
                } else {
                    if (typeof ctx.drawImage !== 'function') {
                        canvas.width = 0;
                        canvas.height = 0;
                        return null;
                    }
                    ctx.drawImage(source, 0, 0);
                }
                const url = mimeType === 'image/png'
                    ? canvas.toDataURL(mimeType)
                    : canvas.toDataURL(mimeType, quality);
                canvas.width = 0;
                canvas.height = 0;
                return typeof url === 'string' ? url : null;
            } catch (_e) {
                return null;
            }
        }"""
    )

private fun jsExtractOffscreenCanvasRgba(bitmap: JsAny, width: Int, height: Int): JsAny? =
    js(
        """{
            try {
                if (typeof globalThis === 'undefined' ||
                    typeof globalThis.OffscreenCanvas !== 'function') {
                    return null;
                }
                const canvas = new globalThis.OffscreenCanvas(width, height);
                const ctx = canvas.getContext('2d');
                if (!ctx || typeof ctx.drawImage !== 'function' ||
                    typeof ctx.getImageData !== 'function') {
                    return null;
                }
                ctx.drawImage(bitmap, 0, 0);
                const imageData = ctx.getImageData(0, 0, width, height);
                return imageData && imageData.data ? imageData.data : null;
            } catch (_e) {
                return null;
            }
        }"""
    )
