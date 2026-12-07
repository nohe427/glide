package com.bumptech.glide.samples.kmpflickr.api

import kotlin.math.abs

/**
 * Pure-KMP RGBA PNG encoder and deterministic fixture artwork renderer used by the offline
 * `MockEngine` so thumbnail, medium, and full-res URLs serve valid encoded PNG bytes with distinct
 * resolutions, photo palettes, and size-tier markers on all KMP targets.
 */
@Suppress("TooManyFunctions")
internal object OfflinePngEncoder {
    private const val PNG_SIG_LEN = 8
    private const val IHDR_LEN = 13
    private const val CHUNK_OVERHEAD = 12
    private const val BYTES_PER_PIXEL_RGBA = 4
    private const val PNG_BIT_DEPTH_8: Byte = 8
    private const val PNG_COLOR_TYPE_RGBA: Byte = 6
    private const val PNG_COMPRESSION_DEFLATE: Byte = 0
    private const val PNG_FILTER_ADAPTIVE: Byte = 0
    private const val PNG_INTERLACE_NONE: Byte = 0

    private const val ZLIB_CMF: Byte = 0x78
    private const val ZLIB_FLG: Byte = 0x01
    private const val MAX_DEFLATE_BLOCK_SIZE = 65_535
    private const val DEFLATE_BLOCK_HEADER_SIZE = 5
    private const val DEFLATE_FINAL_BLOCK: Byte = 0x01
    private const val DEFLATE_NON_FINAL_BLOCK: Byte = 0x00

    private const val CRC_POLY = 0xEDB88320.toInt()
    private const val CRC_BITS_PER_BYTE = 8
    private const val CRC_TABLE_SIZE = 256
    private const val ADLER_MOD = 65_521L
    private const val INT_BYTES = 4
    private const val WORD_BITS = 16
    private const val BYTE_MASK = 0xFF
    private const val WORD_MASK = 0xFFFF
    private const val SHIFT_8 = 8
    private const val SHIFT_16 = 16
    private const val SHIFT_24 = 24
    private const val ALPHA_OPAQUE = 0xFF

    private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    private val CRC_TABLE =
        IntArray(CRC_TABLE_SIZE) { index ->
            var crc = index
            repeat(CRC_BITS_PER_BYTE) {
                crc =
                    if ((crc and 1) != 0) {
                        (crc ushr 1) xor CRC_POLY
                    } else {
                        crc ushr 1
                    }
            }
            crc
        }

    fun renderPhotoPng(
        width: Int,
        height: Int,
        primaryRgb: Int,
        secondaryRgb: Int,
        tierMarkerArgb: Int,
        seed: Int,
    ): ByteArray {
        val pixels = IntArray(width * height)
        val markerSize = maxOf(2, minOf(width, height) / MARKER_DIVISOR)
        val centerX = width / 2
        val centerY = height / 2
        val emblemRadius = maxOf(2, minOf(width, height) / EMBLEM_DIVISOR)
        val horizonY = height * HORIZON_NUMERATOR / HORIZON_DENOMINATOR

        for (y in 0 until height) {
            for (x in 0 until width) {
                val argb =
                    computePixelArgb(
                        x = x,
                        y = y,
                        width = width,
                        height = height,
                        markerSize = markerSize,
                        centerX = centerX,
                        centerY = centerY,
                        emblemRadius = emblemRadius,
                        horizonY = horizonY,
                        primaryRgb = primaryRgb,
                        secondaryRgb = secondaryRgb,
                        tierMarkerArgb = tierMarkerArgb,
                        seed = seed,
                    )
                pixels[y * width + x] = argb
            }
        }
        return encodeRgbaPng(width, height, pixels)
    }

    @Suppress("LongParameterList")
    private fun computePixelArgb(
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        markerSize: Int,
        centerX: Int,
        centerY: Int,
        emblemRadius: Int,
        horizonY: Int,
        primaryRgb: Int,
        secondaryRgb: Int,
        tierMarkerArgb: Int,
        seed: Int,
    ): Int =
        when {
            (x < markerSize && y < markerSize) || isBorderPixel(x, y, width, height) ->
                tierMarkerArgb
            abs(x - centerX) + abs(y - centerY) <= emblemRadius ->
                mixRgbToOpaqueArgb(secondaryRgb, WHITE_RGB, EMBLEM_HIGHLIGHT_NUM, EMBLEM_DENOM)
            else -> {
                val waveOffset = ((x + seed) % WAVE_PERIOD) - WAVE_HALF_PERIOD
                val isBelowHorizon = y >= horizonY + (waveOffset / 2)
                val baseRgb = if (isBelowHorizon) secondaryRgb else primaryRgb
                val blendNum = (y * GRADIENT_MAX_NUM) / maxOf(1, height - 1)
                val accentRgb = if (isBelowHorizon) primaryRgb else WHITE_RGB
                mixRgbToOpaqueArgb(baseRgb, accentRgb, blendNum, GRADIENT_DENOM)
            }
        }

    private fun isBorderPixel(x: Int, y: Int, width: Int, height: Int): Boolean =
        x == 0 || y == 0 || x == width - 1 || y == height - 1

    private fun mixRgbToOpaqueArgb(
        firstRgb: Int,
        secondRgb: Int,
        secondWeight: Int,
        totalWeight: Int,
    ): Int {
        val firstWeight = totalWeight - secondWeight
        val r =
            (((firstRgb ushr SHIFT_16) and BYTE_MASK) * firstWeight +
                ((secondRgb ushr SHIFT_16) and BYTE_MASK) * secondWeight) / totalWeight
        val g =
            (((firstRgb ushr SHIFT_8) and BYTE_MASK) * firstWeight +
                ((secondRgb ushr SHIFT_8) and BYTE_MASK) * secondWeight) / totalWeight
        val b =
            ((firstRgb and BYTE_MASK) * firstWeight + (secondRgb and BYTE_MASK) * secondWeight) /
                totalWeight
        return (ALPHA_OPAQUE shl SHIFT_24) or (r shl SHIFT_16) or (g shl SHIFT_8) or b
    }

    fun encodeRgbaPng(width: Int, height: Int, pixelsArgb: IntArray): ByteArray {
        require(width > 0 && height > 0) { "PNG dimensions must be positive: ${width}x$height" }
        require(pixelsArgb.size == width * height) {
            "Expected ${width * height} pixels, got ${pixelsArgb.size}"
        }

        val rawScanlines = buildScanlineBuffer(width, height, pixelsArgb)
        val zlibStream = wrapInUncompressedZlib(rawScanlines)
        val ihdrData = buildIhdrPayload(width, height)

        val totalSize =
            PNG_SIG_LEN +
                (CHUNK_OVERHEAD + ihdrData.size) +
                (CHUNK_OVERHEAD + zlibStream.size) +
                CHUNK_OVERHEAD
        val out = ByteArray(totalSize)
        var cursor = 0
        PNG_SIGNATURE.copyInto(out, destinationOffset = cursor)
        cursor += PNG_SIG_LEN

        cursor = writeChunk(out, cursor, IHDR_BYTES, ihdrData)
        cursor = writeChunk(out, cursor, IDAT_BYTES, zlibStream)
        writeChunk(out, cursor, IEND_BYTES, EMPTY_BYTES)
        return out
    }

    private fun buildScanlineBuffer(width: Int, height: Int, pixelsArgb: IntArray): ByteArray {
        val stride = 1 + width * BYTES_PER_PIXEL_RGBA
        val raw = ByteArray(height * stride)
        for (y in 0 until height) {
            val rowOffset = y * stride
            raw[rowOffset] = 0
            var pixelOut = rowOffset + 1
            val pixelRow = y * width
            for (x in 0 until width) {
                val argb = pixelsArgb[pixelRow + x]
                raw[pixelOut++] = ((argb ushr SHIFT_16) and BYTE_MASK).toByte()
                raw[pixelOut++] = ((argb ushr SHIFT_8) and BYTE_MASK).toByte()
                raw[pixelOut++] = (argb and BYTE_MASK).toByte()
                raw[pixelOut++] = ((argb ushr SHIFT_24) and BYTE_MASK).toByte()
            }
        }
        return raw
    }

    private fun wrapInUncompressedZlib(raw: ByteArray): ByteArray {
        val blockCount =
            if (raw.isEmpty()) {
                1
            } else {
                (raw.size + MAX_DEFLATE_BLOCK_SIZE - 1) / MAX_DEFLATE_BLOCK_SIZE
            }
        val zlibSize = 2 + (blockCount * DEFLATE_BLOCK_HEADER_SIZE) + raw.size + INT_BYTES
        val out = ByteArray(zlibSize)
        var cursor = 0
        out[cursor++] = ZLIB_CMF
        out[cursor++] = ZLIB_FLG

        var offset = 0
        for (blockIdx in 0 until blockCount) {
            val remaining = raw.size - offset
            val blockLen = minOf(MAX_DEFLATE_BLOCK_SIZE, remaining)
            val isLast = blockIdx == blockCount - 1
            out[cursor++] = if (isLast) DEFLATE_FINAL_BLOCK else DEFLATE_NON_FINAL_BLOCK
            out[cursor++] = (blockLen and BYTE_MASK).toByte()
            out[cursor++] = ((blockLen ushr SHIFT_8) and BYTE_MASK).toByte()
            val nlen = blockLen xor WORD_MASK
            out[cursor++] = (nlen and BYTE_MASK).toByte()
            out[cursor++] = ((nlen ushr SHIFT_8) and BYTE_MASK).toByte()
            if (blockLen > 0) {
                raw.copyInto(
                    destination = out,
                    destinationOffset = cursor,
                    startIndex = offset,
                    endIndex = offset + blockLen,
                )
                cursor += blockLen
                offset += blockLen
            }
        }

        val adler = computeAdler32(raw)
        writeIntBe(out, cursor, adler)
        return out
    }

    private fun buildIhdrPayload(width: Int, height: Int): ByteArray {
        val ihdr = ByteArray(IHDR_LEN)
        writeIntBe(ihdr, 0, width)
        writeIntBe(ihdr, INT_BYTES, height)
        var idx = IHDR_META_OFFSET
        ihdr[idx++] = PNG_BIT_DEPTH_8
        ihdr[idx++] = PNG_COLOR_TYPE_RGBA
        ihdr[idx++] = PNG_COMPRESSION_DEFLATE
        ihdr[idx++] = PNG_FILTER_ADAPTIVE
        ihdr[idx] = PNG_INTERLACE_NONE
        return ihdr
    }

    private fun writeChunk(
        out: ByteArray,
        startOffset: Int,
        chunkType: ByteArray,
        data: ByteArray,
    ): Int {
        var cursor = startOffset
        writeIntBe(out, cursor, data.size)
        cursor += INT_BYTES
        chunkType.copyInto(out, destinationOffset = cursor)
        cursor += INT_BYTES
        if (data.isNotEmpty()) {
            data.copyInto(out, destinationOffset = cursor)
            cursor += data.size
        }
        val crc = computeCrc32(chunkType, data)
        writeIntBe(out, cursor, crc)
        return cursor + INT_BYTES
    }

    private fun computeCrc32(chunkType: ByteArray, data: ByteArray): Int {
        var crc = -1
        for (byte in chunkType) {
            val tableIdx = (crc xor (byte.toInt() and BYTE_MASK)) and BYTE_MASK
            crc = (crc ushr CRC_BITS_PER_BYTE) xor CRC_TABLE[tableIdx]
        }
        for (byte in data) {
            val tableIdx = (crc xor (byte.toInt() and BYTE_MASK)) and BYTE_MASK
            crc = (crc ushr CRC_BITS_PER_BYTE) xor CRC_TABLE[tableIdx]
        }
        return crc xor -1
    }

    private fun computeAdler32(data: ByteArray): Int {
        var s1 = 1L
        var s2 = 0L
        for (byte in data) {
            s1 = (s1 + (byte.toInt() and BYTE_MASK)) % ADLER_MOD
            s2 = (s2 + s1) % ADLER_MOD
        }
        return ((s2 shl WORD_BITS) or s1).toInt()
    }

    private fun writeIntBe(target: ByteArray, offset: Int, value: Int) {
        target[offset] = ((value ushr SHIFT_24) and BYTE_MASK).toByte()
        target[offset + 1] = ((value ushr SHIFT_16) and BYTE_MASK).toByte()
        target[offset + 2] = ((value ushr SHIFT_8) and BYTE_MASK).toByte()
        target[offset + INT_BYTES - 1] = (value and BYTE_MASK).toByte()
    }

    private val IHDR_BYTES = "IHDR".encodeToByteArray()
    private val IDAT_BYTES = "IDAT".encodeToByteArray()
    private val IEND_BYTES = "IEND".encodeToByteArray()
    private val EMPTY_BYTES = ByteArray(0)

    private const val IHDR_META_OFFSET = 8
    private const val MARKER_DIVISOR = 6
    private const val EMBLEM_DIVISOR = 5
    private const val HORIZON_NUMERATOR = 3
    private const val HORIZON_DENOMINATOR = 5
    private const val WAVE_PERIOD = 8
    private const val WAVE_HALF_PERIOD = 4
    private const val WHITE_RGB = 0xFFFFFF
    private const val EMBLEM_HIGHLIGHT_NUM = 3
    private const val EMBLEM_DENOM = 10
    private const val GRADIENT_MAX_NUM = 4
    private const val GRADIENT_DENOM = 10
}
