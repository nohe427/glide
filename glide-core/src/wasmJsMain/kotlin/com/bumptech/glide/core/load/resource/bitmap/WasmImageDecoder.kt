@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.core.load.resource.bitmap

import com.bumptech.glide.core.WasmPlatformImage
import com.bumptech.glide.core.WasmPlatformImageResource
import com.bumptech.glide.core.awaitJsPromise
import com.bumptech.glide.core.jsCreateBlob
import com.bumptech.glide.core.jsCreateImageBitmap
import com.bumptech.glide.core.jsCreateImageBitmapResized
import com.bumptech.glide.core.jsHasBlob
import com.bumptech.glide.core.jsHasCreateImageBitmap
import com.bumptech.glide.core.jsImageBitmapClose
import com.bumptech.glide.core.load.CoreImageHeaderParser
import com.bumptech.glide.core.load.CoreImageHeaderParserUtils
import com.bumptech.glide.core.load.CoreImageType
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreSuspendResourceDecoder
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.toJsUint8Array
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.math.ceil
import kotlin.math.floor
import okio.BufferedSource
import okio.IOException

/**
 * WebAssembly [CoreSuspendResourceDecoder] decoding [BufferedSource] payloads into GPU-backed
 * [WasmPlatformImage] instances via browser `createImageBitmap(blob, options)`.
 *
 * Inspects image headers via [CoreImageHeaderParserUtils] and lightweight container header bounds
 * (PNG IHDR, JPEG SOF, GIF LSD, WebP VP8/VP8L/VP8X) to compute exact [CoreDownsampleStrategy]
 * `resizeWidth` / `resizeHeight` options before calling `createImageBitmap`.
 */
public class WasmImageDecoder(
    private val headerParsersProvider: () -> List<CoreImageHeaderParser> = {
        listOf(CoreDefaultImageHeaderParser())
    },
    private val arrayPool: CoreLruArrayPool = CoreLruArrayPool(),
) : CoreSuspendResourceDecoder<BufferedSource, WasmPlatformImage> {
    public constructor(
        headerParsers: List<CoreImageHeaderParser>,
        arrayPool: CoreLruArrayPool = CoreLruArrayPool(),
    ) : this({ headerParsers }, arrayPool)

    override fun handles(source: BufferedSource, options: CoreOptions): Boolean =
        try {
            !source.peek().exhausted()
        } catch (_: IOException) {
            false
        }

    override suspend fun decodeSuspending(
        source: BufferedSource,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<WasmPlatformImage>? {
        val bytes = source.readByteArray()
        return decodeBytes(
            bytes = bytes,
            width = width,
            height = height,
            options = options,
            headerParsers = headerParsersProvider(),
            arrayPool = arrayPool,
        )
    }

    public companion object {
        /**
         * Decodes encoded image [bytes] into a [WasmPlatformImageResource] using browser
         * `createImageBitmap`.
         *
         * @throws UnsupportedOperationException if `globalThis.createImageBitmap` is unavailable in
         *   the current runtime (for example pure Node.js without DOM polyfills).
         */
        @Suppress("LongParameterList", "ReturnCount")
        public suspend fun decodeBytes(
            bytes: ByteArray,
            width: Int,
            height: Int,
            options: CoreOptions = CoreOptions(),
            headerParsers: List<CoreImageHeaderParser> = listOf(CoreDefaultImageHeaderParser()),
            arrayPool: CoreLruArrayPool = CoreLruArrayPool(),
        ): CoreResource<WasmPlatformImage>? {
            if (bytes.isEmpty()) {
                return null
            }
            if (!jsHasCreateImageBitmap()) {
                throw UnsupportedOperationException(
                    "Browser createImageBitmap API is unavailable in this environment."
                )
            }

            val imageType = CoreImageHeaderParserUtils.getType(headerParsers, bytes)
            val orientation =
                CoreImageHeaderParserUtils.getOrientation(headerParsers, bytes, arrayPool).takeIf {
                    it != CoreImageHeaderParser.UNKNOWN_ORIENTATION
                } ?: 1
            val sourceDimensions = WasmImageHeaderDimensions.parse(bytes)
            val resizeTarget =
                if (sourceDimensions != null) {
                    calculateResizeTarget(
                        sourceWidth = sourceDimensions.width,
                        sourceHeight = sourceDimensions.height,
                        requestedWidth = width,
                        requestedHeight = height,
                        orientation = orientation,
                        options = options,
                    )
                } else {
                    null
                }

            val jsBytes = bytes.toJsUint8Array()
            val decodeSource =
                if (jsHasBlob()) {
                    jsCreateBlob(jsBytes, mimeTypeFor(imageType))
                } else {
                    jsBytes
                }

            val bitmapPromise =
                if (resizeTarget != null) {
                    jsCreateImageBitmapResized(
                        decodeSource,
                        resizeTarget.width,
                        resizeTarget.height,
                    )
                } else {
                    jsCreateImageBitmap(decodeSource)
                }
            val bitmap =
                awaitJsPromise(bitmapPromise, onDiscarded = ::jsImageBitmapClose) ?: return null
            val image =
                WasmPlatformImage.fromImageBitmap(
                    imageBitmap = bitmap,
                    hasAlpha = imageType.hasAlpha || imageType == CoreImageType.UNKNOWN,
                )
            if (image.width <= 0 || image.height <= 0) {
                image.recycle()
                return null
            }
            return WasmPlatformImageResource(image)
        }

        @Suppress("LongParameterList", "ReturnCount")
        internal fun calculateResizeTarget(
            sourceWidth: Int,
            sourceHeight: Int,
            requestedWidth: Int,
            requestedHeight: Int,
            orientation: Int = 1,
            options: CoreOptions = CoreOptions(),
        ): ImageDimensions? {
            if (sourceWidth <= 0 || sourceHeight <= 0) {
                return null
            }
            val rotated = AppleThumbnailSizing.isRotated90Or270(orientation)
            val orientedWidth = if (rotated) sourceHeight else sourceWidth
            val orientedHeight = if (rotated) sourceWidth else sourceHeight

            val hasWidth = isValidRequestedDimension(requestedWidth)
            val hasHeight = isValidRequestedDimension(requestedHeight)
            if (!hasWidth && !hasHeight) {
                return null
            }

            val targetWidth = if (hasWidth) requestedWidth else orientedWidth
            val targetHeight = if (hasHeight) requestedHeight else orientedHeight
            val strategy =
                options.get(CoreDownsampleStrategy.OPTION) ?: CoreDownsampleStrategy.DEFAULT
            val scaleFactor =
                strategy.getScaleFactor(orientedWidth, orientedHeight, targetWidth, targetHeight)
            if (scaleFactor <= 0f || scaleFactor >= 1f) {
                return null
            }

            val rounding =
                strategy.getSampleSizeRounding(
                    orientedWidth,
                    orientedHeight,
                    targetWidth,
                    targetHeight,
                )
            val resizedWidth =
                roundScaledDimension(scaleFactor * orientedWidth, rounding)
                    .coerceIn(1, orientedWidth)
            val resizedHeight =
                roundScaledDimension(scaleFactor * orientedHeight, rounding)
                    .coerceIn(1, orientedHeight)
            return if (resizedWidth < orientedWidth || resizedHeight < orientedHeight) {
                ImageDimensions(resizedWidth, resizedHeight)
            } else {
                null
            }
        }

        private fun isValidRequestedDimension(dimension: Int): Boolean =
            dimension != CoreTarget.SIZE_ORIGINAL && dimension > 0

        private fun roundScaledDimension(scaled: Float, rounding: CoreSampleSizeRounding): Int =
            when (rounding) {
                CoreSampleSizeRounding.MEMORY -> floor(scaled).toInt()
                CoreSampleSizeRounding.QUALITY -> ceil(scaled).toInt()
            }

        private fun mimeTypeFor(type: CoreImageType): String =
            when (type) {
                CoreImageType.JPEG -> "image/jpeg"
                CoreImageType.PNG,
                CoreImageType.PNG_A -> "image/png"
                CoreImageType.GIF -> "image/gif"
                CoreImageType.WEBP,
                CoreImageType.WEBP_A,
                CoreImageType.ANIMATED_WEBP -> "image/webp"
                CoreImageType.AVIF,
                CoreImageType.ANIMATED_AVIF -> "image/avif"
                CoreImageType.HEIF,
                CoreImageType.ANIMATED_HEIF -> "image/heif"
                CoreImageType.RAW,
                CoreImageType.UNKNOWN -> ""
            }

        internal data class ImageDimensions(val width: Int, val height: Int)
    }
}

/**
 * WebAssembly [CoreSuspendResourceDecoder] decoding [ByteArray] payloads into [WasmPlatformImage]
 * via browser `createImageBitmap`.
 */
public class WasmByteArrayImageDecoder(
    private val headerParsersProvider: () -> List<CoreImageHeaderParser> = {
        listOf(CoreDefaultImageHeaderParser())
    },
    private val arrayPool: CoreLruArrayPool = CoreLruArrayPool(),
) : CoreSuspendResourceDecoder<ByteArray, WasmPlatformImage> {
    public constructor(
        headerParsers: List<CoreImageHeaderParser>,
        arrayPool: CoreLruArrayPool = CoreLruArrayPool(),
    ) : this({ headerParsers }, arrayPool)

    override fun handles(source: ByteArray, options: CoreOptions): Boolean = source.isNotEmpty()

    override suspend fun decodeSuspending(
        source: ByteArray,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<WasmPlatformImage>? =
        WasmImageDecoder.decodeBytes(
            bytes = source,
            width = width,
            height = height,
            options = options,
            headerParsers = headerParsersProvider(),
            arrayPool = arrayPool,
        )
}

@Suppress("MagicNumber", "TooManyFunctions")
private object WasmImageHeaderDimensions {
    private const val BYTE_MASK = 0xFF
    private const val SHIFT_8 = 8
    private const val SHIFT_16 = 16
    private const val SHIFT_24 = 24

    private const val PNG_MIN_SIZE = 24
    private const val PNG_WIDTH_OFFSET = 16
    private const val PNG_HEIGHT_OFFSET = 20
    private val PNG_SIGNATURE = intArrayOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    private const val GIF_MIN_SIZE = 10
    private const val GIF_WIDTH_OFFSET = 6
    private const val GIF_HEIGHT_OFFSET = 8

    private const val JPEG_MARKER_PREFIX = 0xFF
    private const val JPEG_SOI_MARKER = 0xD8
    private const val JPEG_EOI_MARKER = 0xD9
    private const val JPEG_SOS_MARKER = 0xDA
    private const val JPEG_RST0_MARKER = 0xD0
    private const val JPEG_RST7_MARKER = 0xD7
    private const val JPEG_TEM_MARKER = 0x01
    private const val JPEG_SOF_HEIGHT_OFFSET = 3
    private const val JPEG_SOF_WIDTH_OFFSET = 5
    private const val JPEG_SOF_MIN_LENGTH = 7
    private const val JPEG_SOF_MIN_SEGMENT_SIZE = 11

    private const val WEBP_MIN_SIZE = 30
    private const val WEBP_CHUNK_OFFSET = 12
    private const val WEBP_VP8_SYNC_OFFSET = 23
    private const val WEBP_VP8_WIDTH_OFFSET = 26
    private const val WEBP_VP8_HEIGHT_OFFSET = 28
    private const val WEBP_VP8_DIM_MASK = 0x3FFF
    private const val WEBP_VP8L_SIG_OFFSET = 20
    private const val WEBP_VP8L_BITS_OFFSET = 21
    private const val WEBP_VP8L_SIGNATURE = 0x2F
    private const val WEBP_VP8L_HEIGHT_SHIFT = 14
    private const val WEBP_VP8X_WIDTH_OFFSET = 24
    private const val WEBP_VP8X_HEIGHT_OFFSET = 27

    fun parse(bytes: ByteArray): WasmImageDecoder.Companion.ImageDimensions? =
        parsePng(bytes) ?: parseGif(bytes) ?: parseJpeg(bytes) ?: parseWebp(bytes)

    @Suppress("ReturnCount")
    private fun parsePng(bytes: ByteArray): WasmImageDecoder.Companion.ImageDimensions? {
        if (bytes.size < PNG_MIN_SIZE) {
            return null
        }
        for (i in PNG_SIGNATURE.indices) {
            if (u8(bytes, i) != PNG_SIGNATURE[i]) {
                return null
            }
        }
        val w = readInt32Be(bytes, PNG_WIDTH_OFFSET)
        val h = readInt32Be(bytes, PNG_HEIGHT_OFFSET)
        return positiveDimensions(w, h)
    }

    private fun parseGif(bytes: ByteArray): WasmImageDecoder.Companion.ImageDimensions? {
        if (bytes.size < GIF_MIN_SIZE || !hasGifSignature(bytes)) {
            return null
        }
        return positiveDimensions(
            readUInt16Le(bytes, GIF_WIDTH_OFFSET),
            readUInt16Le(bytes, GIF_HEIGHT_OFFSET),
        )
    }

    private fun hasGifSignature(bytes: ByteArray): Boolean =
        bytes[0] == 'G'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == '8'.code.toByte() &&
            (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
            bytes[5] == 'a'.code.toByte()

    @Suppress("ReturnCount", "CyclomaticComplexMethod")
    private fun parseJpeg(bytes: ByteArray): WasmImageDecoder.Companion.ImageDimensions? {
        if (
            bytes.size < JPEG_SOF_MIN_SEGMENT_SIZE ||
                u8(bytes, 0) != JPEG_MARKER_PREFIX ||
                u8(bytes, 1) != JPEG_SOI_MARKER
        ) {
            return null
        }
        var offset = 2
        while (offset + 1 < bytes.size) {
            while (offset < bytes.size && u8(bytes, offset) != JPEG_MARKER_PREFIX) {
                offset++
            }
            while (offset < bytes.size && u8(bytes, offset) == JPEG_MARKER_PREFIX) {
                offset++
            }
            if (offset >= bytes.size) {
                return null
            }
            val marker = u8(bytes, offset)
            offset++
            if (marker == JPEG_EOI_MARKER || marker == JPEG_SOS_MARKER) {
                return null
            }
            if (
                marker == JPEG_TEM_MARKER ||
                    marker in JPEG_RST0_MARKER..JPEG_RST7_MARKER ||
                    marker == JPEG_SOI_MARKER
            ) {
                continue
            }
            if (offset + 1 >= bytes.size) {
                return null
            }
            val segmentLength = readUInt16Be(bytes, offset)
            if (segmentLength < 2 || offset + segmentLength > bytes.size) {
                return null
            }
            if (isJpegSofMarker(marker)) {
                if (
                    segmentLength < JPEG_SOF_MIN_LENGTH || offset + JPEG_SOF_MIN_LENGTH > bytes.size
                ) {
                    return null
                }
                val height = readUInt16Be(bytes, offset + JPEG_SOF_HEIGHT_OFFSET)
                val width = readUInt16Be(bytes, offset + JPEG_SOF_WIDTH_OFFSET)
                return positiveDimensions(width, height)
            }
            offset += segmentLength
        }
        return null
    }

    private fun isJpegSofMarker(marker: Int): Boolean =
        marker in 0xC0..0xC3 || marker in 0xC5..0xC7 || marker in 0xC9..0xCB || marker in 0xCD..0xCF

    private fun parseWebp(bytes: ByteArray): WasmImageDecoder.Companion.ImageDimensions? {
        if (bytes.size < WEBP_MIN_SIZE || !hasWebpSignature(bytes)) {
            return null
        }
        val fourCc = readAscii4(bytes, WEBP_CHUNK_OFFSET)
        return when (fourCc) {
            "VP8 " -> parseWebpVp8(bytes)
            "VP8L" -> parseWebpVp8l(bytes)
            "VP8X" -> parseWebpVp8x(bytes)
            else -> null
        }
    }

    private fun hasWebpSignature(bytes: ByteArray): Boolean =
        readAscii4(bytes, 0) == "RIFF" && readAscii4(bytes, 8) == "WEBP"

    private fun parseWebpVp8(bytes: ByteArray): WasmImageDecoder.Companion.ImageDimensions? {
        val validSync =
            u8(bytes, WEBP_VP8_SYNC_OFFSET) == 0x9D &&
                u8(bytes, WEBP_VP8_SYNC_OFFSET + 1) == 0x01 &&
                u8(bytes, WEBP_VP8_SYNC_OFFSET + 2) == 0x2A
        if (!validSync) {
            return null
        }
        val w = readUInt16Le(bytes, WEBP_VP8_WIDTH_OFFSET) and WEBP_VP8_DIM_MASK
        val h = readUInt16Le(bytes, WEBP_VP8_HEIGHT_OFFSET) and WEBP_VP8_DIM_MASK
        return positiveDimensions(w, h)
    }

    private fun parseWebpVp8l(bytes: ByteArray): WasmImageDecoder.Companion.ImageDimensions? {
        if (u8(bytes, WEBP_VP8L_SIG_OFFSET) != WEBP_VP8L_SIGNATURE) {
            return null
        }
        val bits = readInt32Le(bytes, WEBP_VP8L_BITS_OFFSET)
        val w = (bits and WEBP_VP8_DIM_MASK) + 1
        val h = ((bits ushr WEBP_VP8L_HEIGHT_SHIFT) and WEBP_VP8_DIM_MASK) + 1
        return positiveDimensions(w, h)
    }

    private fun parseWebpVp8x(bytes: ByteArray): WasmImageDecoder.Companion.ImageDimensions? {
        val w = readUInt24Le(bytes, WEBP_VP8X_WIDTH_OFFSET) + 1
        val h = readUInt24Le(bytes, WEBP_VP8X_HEIGHT_OFFSET) + 1
        return positiveDimensions(w, h)
    }

    private fun positiveDimensions(w: Int, h: Int): WasmImageDecoder.Companion.ImageDimensions? =
        if (w > 0 && h > 0) WasmImageDecoder.Companion.ImageDimensions(w, h) else null

    private fun readAscii4(bytes: ByteArray, offset: Int): String =
        charArrayOf(
                u8(bytes, offset).toChar(),
                u8(bytes, offset + 1).toChar(),
                u8(bytes, offset + 2).toChar(),
                u8(bytes, offset + 3).toChar(),
            )
            .concatToString()

    private fun u8(bytes: ByteArray, offset: Int): Int = bytes[offset].toInt() and BYTE_MASK

    private fun readUInt16Be(bytes: ByteArray, offset: Int): Int =
        (u8(bytes, offset) shl SHIFT_8) or u8(bytes, offset + 1)

    private fun readUInt16Le(bytes: ByteArray, offset: Int): Int =
        u8(bytes, offset) or (u8(bytes, offset + 1) shl SHIFT_8)

    private fun readUInt24Le(bytes: ByteArray, offset: Int): Int =
        u8(bytes, offset) or
            (u8(bytes, offset + 1) shl SHIFT_8) or
            (u8(bytes, offset + 2) shl SHIFT_16)

    private fun readInt32Be(bytes: ByteArray, offset: Int): Int =
        (u8(bytes, offset) shl SHIFT_24) or
            (u8(bytes, offset + 1) shl SHIFT_16) or
            (u8(bytes, offset + 2) shl SHIFT_8) or
            u8(bytes, offset + 3)

    private fun readInt32Le(bytes: ByteArray, offset: Int): Int =
        u8(bytes, offset) or
            (u8(bytes, offset + 1) shl SHIFT_8) or
            (u8(bytes, offset + 2) shl SHIFT_16) or
            (u8(bytes, offset + 3) shl SHIFT_24)
}
