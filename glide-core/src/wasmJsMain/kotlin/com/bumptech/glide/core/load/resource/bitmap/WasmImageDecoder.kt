@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.core.load.resource.bitmap

import com.bumptech.glide.core.WasmPlatformImage
import com.bumptech.glide.core.WasmPlatformImageResource
import com.bumptech.glide.core.awaitJsPromise
import com.bumptech.glide.core.closeImageBitmapQuietly
import com.bumptech.glide.core.jsCreateBlob
import com.bumptech.glide.core.jsCreateImageBitmap
import com.bumptech.glide.core.jsCreateImageBitmapResized
import com.bumptech.glide.core.jsHasBlob
import com.bumptech.glide.core.jsHasCreateImageBitmap
import com.bumptech.glide.core.jsImageBitmapHeight
import com.bumptech.glide.core.jsImageBitmapWidth
import com.bumptech.glide.core.load.CoreImageHeaderParser
import com.bumptech.glide.core.load.CoreImageHeaderParserUtils
import com.bumptech.glide.core.load.CoreImageType
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreSuspendResourceDecoder
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.runJsInteropChecked
import com.bumptech.glide.core.toJsUint8Array
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import okio.BufferedSource

/**
 * WebAssembly [CoreSuspendResourceDecoder] decoding [BufferedSource] payloads into GPU-backed
 * [WasmPlatformImage] instances via browser `createImageBitmap(blob, options)`.
 *
 * Inspects image headers via [CoreImageHeaderParserUtils] and lightweight container header bounds
 * (PNG IHDR, JPEG SOF, GIF LSD, WebP VP8/VP8L/VP8X, AVIF/HEIF ISOBMFF `ispe`, TIFF/RAW IFD0) to
 * compute exact [CoreDownsampleStrategy] `resizeWidth` / `resizeHeight` options before calling
 * `createImageBitmap`, with a two-step resized decode fallback when container bounds are
 * unavailable.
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
        CoreMarkupSniffer.handlesNonMarkupSource(source)

    override suspend fun decodeSuspending(
        source: BufferedSource,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<WasmPlatformImage>? {
        val bytes = source.peek().readByteArray()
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
            val hasCreateImageBitmap =
                runJsInteropChecked("Failed checking createImageBitmap availability") {
                    jsHasCreateImageBitmap()
                }
            if (!hasCreateImageBitmap) {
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
            val decodeSource = WasmImageDecodeHelper.createJsDecodeSource(bytes, imageType)
            val bitmap =
                if (
                    WasmImageDecodeHelper.needsTwoStepFallback(
                        sourceDimensions,
                        width,
                        height,
                        options,
                    )
                ) {
                    decodeWithTwoStepResize(
                        decodeSource = decodeSource,
                        requestedWidth = width,
                        requestedHeight = height,
                        options = options,
                    )
                } else {
                    val resizeTarget =
                        computeKnownResizeTarget(
                            sourceDimensions = sourceDimensions,
                            width = width,
                            height = height,
                            orientation = orientation,
                            options = options,
                        )
                    WasmImageDecodeHelper.awaitCreateImageBitmap(decodeSource, resizeTarget)
                } ?: return null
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

        private fun computeKnownResizeTarget(
            sourceDimensions: ImageDimensions?,
            width: Int,
            height: Int,
            orientation: Int,
            options: CoreOptions,
        ): ImageDimensions? =
            sourceDimensions?.let {
                calculateResizeTarget(
                    sourceWidth = it.width,
                    sourceHeight = it.height,
                    requestedWidth = width,
                    requestedHeight = height,
                    orientation = orientation,
                    options = options,
                )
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
            val hasWidth = WasmImageDecodeHelper.isValidRequestedDimension(requestedWidth)
            val hasHeight = WasmImageDecodeHelper.isValidRequestedDimension(requestedHeight)
            if (!hasWidth && !hasHeight) {
                return null
            }
            val targetWidth = if (hasWidth) requestedWidth else orientedWidth
            val targetHeight = if (hasHeight) requestedHeight else orientedHeight
            val strategy =
                options.get(CoreDownsampleStrategy.OPTION) ?: CoreDownsampleStrategy.DEFAULT
            return WasmImageDecodeHelper.computeScaledDimensions(
                orientedWidth = orientedWidth,
                orientedHeight = orientedHeight,
                targetWidth = targetWidth,
                targetHeight = targetHeight,
                strategy = strategy,
            )
        }

        private suspend fun decodeWithTwoStepResize(
            decodeSource: JsAny,
            requestedWidth: Int,
            requestedHeight: Int,
            options: CoreOptions,
        ): JsAny? {
            val fullBitmap =
                WasmImageDecodeHelper.awaitCreateImageBitmap(decodeSource, resizeTarget = null)
                    ?: return null
            var transferOwnershipToCaller = false
            return try {
                val dimensions = WasmImageDecodeHelper.readImageBitmapDimensions(fullBitmap)
                val resizeTarget =
                    calculateResizeTarget(
                        sourceWidth = dimensions.width,
                        sourceHeight = dimensions.height,
                        requestedWidth = requestedWidth,
                        requestedHeight = requestedHeight,
                        orientation = 1,
                        options = options,
                    )
                if (resizeTarget == null) {
                    transferOwnershipToCaller = true
                    fullBitmap
                } else {
                    WasmImageDecodeHelper.awaitCreateImageBitmap(fullBitmap, resizeTarget)
                }
            } finally {
                if (!transferOwnershipToCaller) {
                    closeImageBitmapQuietly(fullBitmap)
                }
            }
        }

        internal fun parseHeaderDimensions(bytes: ByteArray): ImageDimensions? =
            WasmImageHeaderDimensions.parse(bytes)

        internal data class ImageDimensions(val width: Int, val height: Int)
    }
}

private object WasmImageDecodeHelper {
    fun createJsDecodeSource(bytes: ByteArray, imageType: CoreImageType): JsAny =
        runJsInteropChecked("Failed creating JS decode source") {
            val jsBytes = bytes.toJsUint8Array()
            if (jsHasBlob()) jsCreateBlob(jsBytes, mimeTypeFor(imageType)) else jsBytes
        }

    fun readImageBitmapDimensions(bitmap: JsAny): WasmImageDecoder.Companion.ImageDimensions {
        val width =
            runJsInteropChecked("Failed reading ImageBitmap.width") { jsImageBitmapWidth(bitmap) }
        val height =
            runJsInteropChecked("Failed reading ImageBitmap.height") { jsImageBitmapHeight(bitmap) }
        return WasmImageDecoder.Companion.ImageDimensions(width, height)
    }

    fun needsTwoStepFallback(
        sourceDimensions: WasmImageDecoder.Companion.ImageDimensions?,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): Boolean {
        if (sourceDimensions != null) {
            return false
        }
        val strategy = options.get(CoreDownsampleStrategy.OPTION) ?: CoreDownsampleStrategy.DEFAULT
        return strategy !== CoreDownsampleStrategy.NONE &&
            (isValidRequestedDimension(width) || isValidRequestedDimension(height))
    }

    suspend fun awaitCreateImageBitmap(
        decodeSource: JsAny,
        resizeTarget: WasmImageDecoder.Companion.ImageDimensions?,
    ): JsAny? =
        runJsInteropChecked("Failed decoding ImageBitmap") {
            val promise =
                if (resizeTarget != null) {
                    jsCreateImageBitmapResized(
                        decodeSource,
                        resizeTarget.width,
                        resizeTarget.height,
                    )
                } else {
                    jsCreateImageBitmap(decodeSource)
                }
            awaitJsPromise(promise, onDiscarded = ::closeImageBitmapQuietly)
        }

    fun computeScaledDimensions(
        orientedWidth: Int,
        orientedHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
        strategy: CoreDownsampleStrategy,
    ): WasmImageDecoder.Companion.ImageDimensions? {
        val scaleFactor =
            strategy.getScaleFactor(orientedWidth, orientedHeight, targetWidth, targetHeight)
        if (scaleFactor <= 0f || scaleFactor >= 1f) {
            return null
        }
        val resizedWidth = computeResizedAxis(scaleFactor, orientedWidth, targetWidth, strategy)
        val resizedHeight = computeResizedAxis(scaleFactor, orientedHeight, targetHeight, strategy)
        return if (resizedWidth < orientedWidth || resizedHeight < orientedHeight) {
            WasmImageDecoder.Companion.ImageDimensions(resizedWidth, resizedHeight)
        } else {
            null
        }
    }

    private fun computeResizedAxis(
        scaleFactor: Float,
        oriented: Int,
        target: Int,
        strategy: CoreDownsampleStrategy,
    ): Int {
        val maxBound =
            if (AppleThumbnailSizing.isTargetBoundedStrategy(strategy)) {
                minOf(oriented, target)
            } else {
                oriented
            }
        return AppleThumbnailSizing.roundHalfUpDimension(scaleFactor * oriented, maxBound)
    }

    fun isValidRequestedDimension(dimension: Int): Boolean =
        dimension != CoreTarget.SIZE_ORIGINAL && dimension > 0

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

    override fun handles(source: ByteArray, options: CoreOptions): Boolean =
        CoreMarkupSniffer.handlesNonMarkupBytes(source)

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

@Suppress("MagicNumber")
private object WasmImageHeaderDimensions {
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
    private const val FOURCC_RIFF = 0x52494646
    private const val FOURCC_WEBP = 0x57454250
    private const val FOURCC_VP8 = 0x56503820
    private const val FOURCC_VP8L = 0x5650384C
    private const val FOURCC_VP8X = 0x56503858

    fun parse(bytes: ByteArray): WasmImageDecoder.Companion.ImageDimensions? =
        parsePng(bytes)
            ?: parseGif(bytes)
            ?: parseJpeg(bytes)
            ?: parseWebp(bytes)
            ?: IsobmffHeaderDimensions.parse(bytes)
            ?: TiffHeaderDimensions.parse(bytes)

    @Suppress("ReturnCount")
    private fun parsePng(bytes: ByteArray): WasmImageDecoder.Companion.ImageDimensions? {
        if (bytes.size < PNG_MIN_SIZE) {
            return null
        }
        for (i in PNG_SIGNATURE.indices) {
            if (WasmBytes.u8(bytes, i) != PNG_SIGNATURE[i]) {
                return null
            }
        }
        return WasmBytes.positiveDimensions(
            WasmBytes.readInt32Be(bytes, PNG_WIDTH_OFFSET),
            WasmBytes.readInt32Be(bytes, PNG_HEIGHT_OFFSET),
        )
    }

    private fun parseGif(bytes: ByteArray): WasmImageDecoder.Companion.ImageDimensions? {
        if (bytes.size < GIF_MIN_SIZE || !hasGifSignature(bytes)) {
            return null
        }
        return WasmBytes.positiveDimensions(
            WasmBytes.readUInt16Le(bytes, GIF_WIDTH_OFFSET),
            WasmBytes.readUInt16Le(bytes, GIF_HEIGHT_OFFSET),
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
                WasmBytes.u8(bytes, 0) != JPEG_MARKER_PREFIX ||
                WasmBytes.u8(bytes, 1) != JPEG_SOI_MARKER
        ) {
            return null
        }
        var offset = 2
        while (offset + 1 < bytes.size) {
            while (offset < bytes.size && WasmBytes.u8(bytes, offset) != JPEG_MARKER_PREFIX) {
                offset++
            }
            while (offset < bytes.size && WasmBytes.u8(bytes, offset) == JPEG_MARKER_PREFIX) {
                offset++
            }
            if (offset >= bytes.size) {
                return null
            }
            val marker = WasmBytes.u8(bytes, offset)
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
            val segmentLength = WasmBytes.readUInt16Be(bytes, offset)
            if (segmentLength < 2 || offset + segmentLength > bytes.size) {
                return null
            }
            if (isJpegSofMarker(marker)) {
                if (
                    segmentLength < JPEG_SOF_MIN_LENGTH || offset + JPEG_SOF_MIN_LENGTH > bytes.size
                ) {
                    return null
                }
                return WasmBytes.positiveDimensions(
                    WasmBytes.readUInt16Be(bytes, offset + JPEG_SOF_WIDTH_OFFSET),
                    WasmBytes.readUInt16Be(bytes, offset + JPEG_SOF_HEIGHT_OFFSET),
                )
            }
            offset += segmentLength
        }
        return null
    }

    private fun isJpegSofMarker(marker: Int): Boolean =
        marker in 0xC0..0xC3 || marker in 0xC5..0xC7 || marker in 0xC9..0xCB || marker in 0xCD..0xCF

    private fun parseWebp(bytes: ByteArray): WasmImageDecoder.Companion.ImageDimensions? {
        val validWebp =
            bytes.size >= WEBP_MIN_SIZE &&
                WasmBytes.readInt32Be(bytes, 0) == FOURCC_RIFF &&
                WasmBytes.readInt32Be(bytes, 8) == FOURCC_WEBP
        if (!validWebp) {
            return null
        }
        return when (WasmBytes.readInt32Be(bytes, WEBP_CHUNK_OFFSET)) {
            FOURCC_VP8 -> parseWebpVp8(bytes)
            FOURCC_VP8L -> parseWebpVp8l(bytes)
            FOURCC_VP8X -> parseWebpVp8x(bytes)
            else -> null
        }
    }

    private fun parseWebpVp8(bytes: ByteArray): WasmImageDecoder.Companion.ImageDimensions? {
        val validSync =
            WasmBytes.u8(bytes, WEBP_VP8_SYNC_OFFSET) == 0x9D &&
                WasmBytes.u8(bytes, WEBP_VP8_SYNC_OFFSET + 1) == 0x01 &&
                WasmBytes.u8(bytes, WEBP_VP8_SYNC_OFFSET + 2) == 0x2A
        if (!validSync) {
            return null
        }
        val w = WasmBytes.readUInt16Le(bytes, WEBP_VP8_WIDTH_OFFSET) and WEBP_VP8_DIM_MASK
        val h = WasmBytes.readUInt16Le(bytes, WEBP_VP8_HEIGHT_OFFSET) and WEBP_VP8_DIM_MASK
        return WasmBytes.positiveDimensions(w, h)
    }

    private fun parseWebpVp8l(bytes: ByteArray): WasmImageDecoder.Companion.ImageDimensions? {
        if (WasmBytes.u8(bytes, WEBP_VP8L_SIG_OFFSET) != WEBP_VP8L_SIGNATURE) {
            return null
        }
        val bits = WasmBytes.readInt32Le(bytes, WEBP_VP8L_BITS_OFFSET)
        val w = (bits and WEBP_VP8_DIM_MASK) + 1
        val h = ((bits ushr WEBP_VP8L_HEIGHT_SHIFT) and WEBP_VP8_DIM_MASK) + 1
        return WasmBytes.positiveDimensions(w, h)
    }

    private fun parseWebpVp8x(bytes: ByteArray): WasmImageDecoder.Companion.ImageDimensions? {
        val w = WasmBytes.readUInt24Le(bytes, WEBP_VP8X_WIDTH_OFFSET) + 1
        val h = WasmBytes.readUInt24Le(bytes, WEBP_VP8X_HEIGHT_OFFSET) + 1
        return WasmBytes.positiveDimensions(w, h)
    }
}

@Suppress("MagicNumber")
private object IsobmffHeaderDimensions {
    private const val BOX_HEADER_SIZE = 8
    private const val BOX_LARGE_HEADER_SIZE = 16
    private const val FULL_BOX_HEADER_SIZE = 4
    private const val ISPE_PAYLOAD_MIN_SIZE = 12
    private const val FTYP_MIN_SIZE = 16
    private const val BOX_FTYP = 0x66747970
    private const val BOX_META = 0x6D657461
    private const val BOX_PITM = 0x7069746D
    private const val BOX_IPRP = 0x69707270
    private const val BOX_IPCO = 0x6970636F
    private const val BOX_IPMA = 0x69706D61
    private const val BOX_ISPE = 0x69737065
    private const val BOX_IROT = 0x69726F74
    private const val BRAND_AVIF = 0x61766966
    private const val BRAND_AVIS = 0x61766973
    private const val BRAND_HEIC = 0x68656963
    private const val BRAND_HEIX = 0x68656978
    private const val BRAND_HEVC = 0x68657663
    private const val BRAND_HEVX = 0x68657678
    private const val BRAND_HEIS = 0x68656973
    private const val BRAND_HEVS = 0x68657673
    private const val BRAND_HEIM = 0x6865696D
    private const val BRAND_HEVM = 0x6865766D
    private const val BRAND_MIF1 = 0x6D696631
    private const val BRAND_MSF1 = 0x6D736631
    private const val BRAND_MIAF = 0x6D696166
    private const val IPMA_HEADER_SIZE = 8
    private const val IPMA_ENTRY_MASK_15 = 0x7FFF
    private const val IPMA_ENTRY_MASK_7 = 0x7F
    private const val IROT_ANGLE_MASK = 0x03
    private const val IROT_ROTATE_90 = 1
    private const val IROT_ROTATE_270 = 3

    @Suppress("ReturnCount")
    fun parse(bytes: ByteArray): WasmImageDecoder.Companion.ImageDimensions? {
        if (bytes.size < FTYP_MIN_SIZE || WasmBytes.readInt32Be(bytes, 4) != BOX_FTYP) {
            return null
        }
        val ftypRange = nextBoxRange(bytes, 0, bytes.size)
        if (ftypRange < 0L) {
            return null
        }
        val ftypContentStart = (ftypRange ushr WasmBytes.BITS_IN_INT).toInt()
        val ftypEnd = ftypRange.toInt()
        if (!hasImageBrand(bytes, ftypContentStart, ftypEnd)) {
            return null
        }
        var offset = ftypEnd
        while (offset + BOX_HEADER_SIZE <= bytes.size) {
            val range = nextBoxRange(bytes, offset, bytes.size)
            if (range < 0L) {
                break
            }
            val contentStart = (range ushr WasmBytes.BITS_IN_INT).toInt()
            val boxEnd = range.toInt()
            if (WasmBytes.readInt32Be(bytes, offset + 4) == BOX_META) {
                val metaPayloadStart = contentStart + FULL_BOX_HEADER_SIZE
                if (metaPayloadStart <= boxEnd) {
                    parseMeta(bytes, metaPayloadStart, boxEnd)?.let {
                        return it
                    }
                }
            }
            offset = boxEnd
        }
        return null
    }

    @Suppress("ReturnCount")
    private fun hasImageBrand(bytes: ByteArray, contentStart: Int, ftypEnd: Int): Boolean {
        if (contentStart + 8 > ftypEnd) {
            return false
        }
        if (isImageBrand(WasmBytes.readInt32Be(bytes, contentStart))) {
            return true
        }
        var pos = contentStart + 8
        while (pos + 4 <= ftypEnd) {
            if (isImageBrand(WasmBytes.readInt32Be(bytes, pos))) {
                return true
            }
            pos += 4
        }
        return false
    }

    @Suppress("CyclomaticComplexMethod")
    private fun isImageBrand(brand: Int): Boolean =
        when (brand) {
            BRAND_AVIF,
            BRAND_AVIS,
            BRAND_HEIC,
            BRAND_HEIX,
            BRAND_HEVC,
            BRAND_HEVX,
            BRAND_HEIS,
            BRAND_HEVS,
            BRAND_HEIM,
            BRAND_HEVM,
            BRAND_MIF1,
            BRAND_MSF1,
            BRAND_MIAF -> true
            else -> false
        }

    private fun parseMeta(
        bytes: ByteArray,
        metaPayloadStart: Int,
        metaEnd: Int,
    ): WasmImageDecoder.Companion.ImageDimensions? {
        var hasPrimaryItemId = false
        var primaryItemId = -1
        var iprpStart = -1
        var iprpEnd = -1
        var offset = metaPayloadStart
        while (offset + BOX_HEADER_SIZE <= metaEnd) {
            val range = nextBoxRange(bytes, offset, metaEnd)
            if (range < 0L) {
                break
            }
            val contentStart = (range ushr WasmBytes.BITS_IN_INT).toInt()
            val boxEnd = range.toInt()
            when (WasmBytes.readInt32Be(bytes, offset + 4)) {
                BOX_PITM -> {
                    val payloadSize = boxEnd - contentStart
                    val version = if (payloadSize >= 6) WasmBytes.u8(bytes, contentStart) else -1
                    primaryItemId =
                        when {
                            version == 0 ->
                                WasmBytes.readUInt16Be(bytes, contentStart + FULL_BOX_HEADER_SIZE)
                            version > 0 && payloadSize >= 8 ->
                                WasmBytes.readInt32Be(bytes, contentStart + FULL_BOX_HEADER_SIZE)
                            else -> primaryItemId
                        }
                    hasPrimaryItemId = primaryItemId >= 0
                }
                BOX_IPRP -> {
                    iprpStart = contentStart
                    iprpEnd = boxEnd
                }
            }
            offset = boxEnd
        }
        return if (iprpStart >= 0) {
            findIprpAndParseIpco(bytes, iprpStart, iprpEnd, hasPrimaryItemId, primaryItemId)
        } else {
            null
        }
    }

    private fun findIprpAndParseIpco(
        bytes: ByteArray,
        iprpStart: Int,
        iprpEnd: Int,
        hasPrimaryItemId: Boolean,
        primaryItemId: Int,
    ): WasmImageDecoder.Companion.ImageDimensions? {
        var ipcoStart = -1
        var ipcoEnd = -1
        var ipmaStart = -1
        var ipmaEnd = -1
        var offset = iprpStart
        while (offset + BOX_HEADER_SIZE <= iprpEnd) {
            val range = nextBoxRange(bytes, offset, iprpEnd)
            if (range < 0L) {
                break
            }
            val contentStart = (range ushr WasmBytes.BITS_IN_INT).toInt()
            val boxEnd = range.toInt()
            when (WasmBytes.readInt32Be(bytes, offset + 4)) {
                BOX_IPCO -> {
                    ipcoStart = contentStart
                    ipcoEnd = boxEnd
                }
                BOX_IPMA -> {
                    ipmaStart = contentStart
                    ipmaEnd = boxEnd
                }
            }
            offset = boxEnd
        }
        return if (ipcoStart >= 0) {
            parseIpco(
                bytes = bytes,
                ipcoStart = ipcoStart,
                ipcoEnd = ipcoEnd,
                hasPrimaryItemId = hasPrimaryItemId,
                primaryItemId = primaryItemId,
                ipmaStart = ipmaStart,
                ipmaEnd = ipmaEnd,
            )
        } else {
            null
        }
    }

    @Suppress("LongParameterList")
    private fun parseIpco(
        bytes: ByteArray,
        ipcoStart: Int,
        ipcoEnd: Int,
        hasPrimaryItemId: Boolean,
        primaryItemId: Int,
        ipmaStart: Int,
        ipmaEnd: Int,
    ): WasmImageDecoder.Companion.ImageDimensions? {
        val activeIpmaStart = if (hasPrimaryItemId && ipmaStart >= 0) ipmaStart else -1
        var firstDims = 0L
        var firstSwapAxes = false
        var matchedDims = 0L
        var matchedSwapAxes = false
        var propIndex = 1
        var offset = ipcoStart
        while (offset + BOX_HEADER_SIZE <= ipcoEnd) {
            val range = nextBoxRange(bytes, offset, ipcoEnd)
            if (range < 0L) {
                break
            }
            val contentStart = (range ushr WasmBytes.BITS_IN_INT).toInt()
            val boxEnd = range.toInt()
            when (WasmBytes.readInt32Be(bytes, offset + 4)) {
                BOX_ISPE -> {
                    val dims = readIspePacked(bytes, contentStart, boxEnd)
                    if (dims != 0L) {
                        if (firstDims == 0L) firstDims = dims
                        if (
                            isPropertyAssociated(
                                bytes,
                                activeIpmaStart,
                                ipmaEnd,
                                primaryItemId,
                                propIndex,
                            )
                        ) {
                            matchedDims = dims
                        }
                    }
                }
                BOX_IROT -> {
                    val swaps = readIrotSwapsAxes(bytes, contentStart, boxEnd)
                    if (swaps != null) {
                        if (activeIpmaStart < 0) {
                            firstSwapAxes = swaps
                        } else if (
                            isPropertyAssociated(
                                bytes,
                                activeIpmaStart,
                                ipmaEnd,
                                primaryItemId,
                                propIndex,
                            )
                        ) {
                            matchedSwapAxes = swaps
                        }
                    }
                }
            }
            propIndex++
            offset = boxEnd
        }
        return selectIpcoDimensions(firstDims, firstSwapAxes, matchedDims, matchedSwapAxes)
    }

    private fun readIrotSwapsAxes(bytes: ByteArray, contentStart: Int, boxEnd: Int): Boolean? {
        if (boxEnd - contentStart < 1) {
            return null
        }
        val angle = WasmBytes.u8(bytes, contentStart) and IROT_ANGLE_MASK
        return angle == IROT_ROTATE_90 || angle == IROT_ROTATE_270
    }

    private fun readIspePacked(bytes: ByteArray, contentStart: Int, boxEnd: Int): Long {
        if (boxEnd - contentStart < ISPE_PAYLOAD_MIN_SIZE) {
            return 0L
        }
        val w = WasmBytes.readInt32Be(bytes, contentStart + FULL_BOX_HEADER_SIZE)
        val h = WasmBytes.readInt32Be(bytes, contentStart + FULL_BOX_HEADER_SIZE + 4)
        return if (w > 0 && h > 0) {
            (w.toLong() shl WasmBytes.BITS_IN_INT) or (h.toLong() and WasmBytes.UINT32_MASK)
        } else {
            0L
        }
    }

    private fun selectIpcoDimensions(
        firstDims: Long,
        firstSwapAxes: Boolean,
        matchedDims: Long,
        matchedSwapAxes: Boolean,
    ): WasmImageDecoder.Companion.ImageDimensions? {
        val packed = if (matchedDims != 0L) matchedDims else firstDims
        if (packed == 0L) {
            return null
        }
        val swap = if (matchedDims != 0L) matchedSwapAxes else firstSwapAxes
        val w = (packed ushr WasmBytes.BITS_IN_INT).toInt()
        val h = packed.toInt()
        return if (swap) WasmBytes.positiveDimensions(h, w) else WasmBytes.positiveDimensions(w, h)
    }

    @Suppress("ReturnCount", "NestedBlockDepth")
    private fun isPropertyAssociated(
        bytes: ByteArray,
        ipmaStart: Int,
        ipmaEnd: Int,
        targetItemId: Int,
        targetPropertyIndex: Int,
    ): Boolean {
        if (ipmaStart < 0 || ipmaEnd - ipmaStart < IPMA_HEADER_SIZE) {
            return false
        }
        val version = WasmBytes.u8(bytes, ipmaStart)
        val flags = WasmBytes.readUInt24Be(bytes, ipmaStart + 1)
        val largePropIdx = (flags and 1) != 0
        val entryCount = WasmBytes.readUInt32Be(bytes, ipmaStart + FULL_BOX_HEADER_SIZE)
        val itemIdBytes = if (version < 1) 2 else 4
        val propBytes = if (largePropIdx) 2 else 1

        var pos = ipmaStart + IPMA_HEADER_SIZE
        var entry = 0L
        while (entry < entryCount && pos + itemIdBytes + 1 <= ipmaEnd) {
            val itemId =
                if (version < 1) {
                    WasmBytes.readUInt16Be(bytes, pos)
                } else {
                    WasmBytes.readInt32Be(bytes, pos)
                }
            pos += itemIdBytes
            val associationCount = WasmBytes.u8(bytes, pos)
            pos++
            val assocSpan = associationCount * propBytes
            if (pos + assocSpan > ipmaEnd) {
                return false
            }
            if (itemId == targetItemId) {
                for (i in 0 until associationCount) {
                    val propIndex =
                        if (largePropIdx) {
                            WasmBytes.readUInt16Be(bytes, pos + i * 2) and IPMA_ENTRY_MASK_15
                        } else {
                            WasmBytes.u8(bytes, pos + i) and IPMA_ENTRY_MASK_7
                        }
                    if (propIndex == targetPropertyIndex) {
                        return true
                    }
                }
            }
            pos += assocSpan
            entry++
        }
        return false
    }

    @Suppress("ReturnCount")
    private fun nextBoxRange(bytes: ByteArray, offset: Int, limit: Int): Long {
        if (offset + BOX_HEADER_SIZE > limit) {
            return -1L
        }
        val remaining = (limit - offset).toLong()
        val rawSize = WasmBytes.readUInt32Be(bytes, offset)
        val headerSize: Int
        val boxSize: Long
        when {
            rawSize == 1L -> {
                headerSize = BOX_LARGE_HEADER_SIZE
                if (offset + headerSize > limit) {
                    return -1L
                }
                boxSize = WasmBytes.readInt64Be(bytes, offset + BOX_HEADER_SIZE)
            }
            rawSize == 0L -> {
                headerSize = BOX_HEADER_SIZE
                boxSize = remaining
            }
            else -> {
                headerSize = BOX_HEADER_SIZE
                boxSize = rawSize
            }
        }
        if (boxSize < headerSize.toLong() || boxSize > remaining) {
            return -1L
        }
        val contentStart = offset + headerSize
        val boxEnd = offset + boxSize.toInt()
        return if (boxEnd <= offset) {
            -1L
        } else {
            (contentStart.toLong() shl WasmBytes.BITS_IN_INT) or
                (boxEnd.toLong() and WasmBytes.UINT32_MASK)
        }
    }
}

@Suppress("MagicNumber")
private object TiffHeaderDimensions {
    private const val TIFF_MIN_SIZE = 8
    private const val TIFF_LITTLE_ENDIAN = 0x4949
    private const val TIFF_BIG_ENDIAN = 0x4D4D
    private const val TIFF_MAGIC = 42
    private const val TIFF_ENTRY_SIZE = 12
    private const val TIFF_TYPE_SHORT = 3
    private const val TIFF_TYPE_LONG = 4
    private const val TIFF_TAG_NEW_SUBFILE_TYPE = 0x00FE
    private const val TIFF_TAG_IMAGE_WIDTH = 0x0100
    private const val TIFF_TAG_IMAGE_LENGTH = 0x0101

    @Suppress("ReturnCount", "CyclomaticComplexMethod")
    fun parse(bytes: ByteArray): WasmImageDecoder.Companion.ImageDimensions? {
        if (bytes.size < TIFF_MIN_SIZE) {
            return null
        }
        val bigEndian =
            when (WasmBytes.readUInt16Be(bytes, 0)) {
                TIFF_BIG_ENDIAN -> true
                TIFF_LITTLE_ENDIAN -> false
                else -> return null
            }
        if (readUInt16(bytes, 2, bigEndian) != TIFF_MAGIC) {
            return null
        }
        val ifdOffsetLong = readUInt32(bytes, 4, bigEndian)
        if (ifdOffsetLong < TIFF_MIN_SIZE.toLong() || ifdOffsetLong + 2L > bytes.size.toLong()) {
            return null
        }
        val ifdOffset = ifdOffsetLong.toInt()
        val entryCount = readUInt16(bytes, ifdOffset, bigEndian)
        var width = 0
        var height = 0
        var isReducedPreview = false

        var pos = ifdOffset + 2
        for (i in 0 until entryCount) {
            if (pos + TIFF_ENTRY_SIZE > bytes.size) {
                break
            }
            val tag = readUInt16(bytes, pos, bigEndian)
            val type = readUInt16(bytes, pos + 2, bigEndian)
            val count = readUInt32(bytes, pos + 4, bigEndian)
            if (count == 1L) {
                val value =
                    when (type) {
                        TIFF_TYPE_SHORT -> readUInt16(bytes, pos + 8, bigEndian)
                        TIFF_TYPE_LONG -> readInt32(bytes, pos + 8, bigEndian)
                        else -> -1
                    }
                when (tag) {
                    TIFF_TAG_NEW_SUBFILE_TYPE -> if (value > 0) isReducedPreview = true
                    TIFF_TAG_IMAGE_WIDTH -> if (value > 0) width = value
                    TIFF_TAG_IMAGE_LENGTH -> if (value > 0) height = value
                }
            }
            pos += TIFF_ENTRY_SIZE
        }
        return if (isReducedPreview) null else WasmBytes.positiveDimensions(width, height)
    }

    private fun readUInt16(bytes: ByteArray, offset: Int, bigEndian: Boolean): Int =
        if (bigEndian) WasmBytes.readUInt16Be(bytes, offset)
        else WasmBytes.readUInt16Le(bytes, offset)

    private fun readInt32(bytes: ByteArray, offset: Int, bigEndian: Boolean): Int =
        if (bigEndian) WasmBytes.readInt32Be(bytes, offset)
        else WasmBytes.readInt32Le(bytes, offset)

    private fun readUInt32(bytes: ByteArray, offset: Int, bigEndian: Boolean): Long =
        readInt32(bytes, offset, bigEndian).toLong() and WasmBytes.UINT32_MASK
}

@Suppress("MagicNumber")
private object WasmBytes {
    private const val BYTE_MASK = 0xFF
    private const val SHIFT_8 = 8
    private const val SHIFT_16 = 16
    private const val SHIFT_24 = 24
    const val BITS_IN_INT = 32
    const val UINT32_MASK = 0xFFFFFFFFL

    fun positiveDimensions(w: Int, h: Int): WasmImageDecoder.Companion.ImageDimensions? =
        if (w > 0 && h > 0) WasmImageDecoder.Companion.ImageDimensions(w, h) else null

    fun u8(bytes: ByteArray, offset: Int): Int = bytes[offset].toInt() and BYTE_MASK

    fun readUInt16Be(bytes: ByteArray, offset: Int): Int =
        (u8(bytes, offset) shl SHIFT_8) or u8(bytes, offset + 1)

    fun readUInt16Le(bytes: ByteArray, offset: Int): Int =
        u8(bytes, offset) or (u8(bytes, offset + 1) shl SHIFT_8)

    fun readUInt24Be(bytes: ByteArray, offset: Int): Int =
        (u8(bytes, offset) shl SHIFT_16) or
            (u8(bytes, offset + 1) shl SHIFT_8) or
            u8(bytes, offset + 2)

    fun readUInt24Le(bytes: ByteArray, offset: Int): Int =
        u8(bytes, offset) or
            (u8(bytes, offset + 1) shl SHIFT_8) or
            (u8(bytes, offset + 2) shl SHIFT_16)

    fun readUInt32Be(bytes: ByteArray, offset: Int): Long =
        readInt32Be(bytes, offset).toLong() and UINT32_MASK

    fun readInt32Be(bytes: ByteArray, offset: Int): Int =
        (u8(bytes, offset) shl SHIFT_24) or
            (u8(bytes, offset + 1) shl SHIFT_16) or
            (u8(bytes, offset + 2) shl SHIFT_8) or
            u8(bytes, offset + 3)

    fun readInt32Le(bytes: ByteArray, offset: Int): Int =
        u8(bytes, offset) or
            (u8(bytes, offset + 1) shl SHIFT_8) or
            (u8(bytes, offset + 2) shl SHIFT_16) or
            (u8(bytes, offset + 3) shl SHIFT_24)

    fun readInt64Be(bytes: ByteArray, offset: Int): Long =
        (readUInt32Be(bytes, offset) shl BITS_IN_INT) or readUInt32Be(bytes, offset + 4)
}
