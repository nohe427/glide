package com.bumptech.glide.parity

/**
 * Pure multiplatform uncompressed (stored-DEFLATE) RGBA PNG encoder for `commonTest` parity
 * fixtures requiring exact non-divisible pixel dimensions (for example `149x100` or `298x149`).
 */
internal object ParityTestPngEncoder {
    private const val PNG_SIGNATURE_B0 = 0x89
    private const val PNG_SIGNATURE_B1 = 0x50
    private const val PNG_SIGNATURE_B2 = 0x4E
    private const val PNG_SIGNATURE_B3 = 0x47
    private const val PNG_SIGNATURE_B4 = 0x0D
    private const val PNG_SIGNATURE_B5 = 0x0A
    private const val PNG_SIGNATURE_B6 = 0x1A
    private const val PNG_SIGNATURE_B7 = 0x0A
    private const val IHDR_DATA_SIZE = 13
    private const val BIT_DEPTH_8 = 8
    private const val COLOR_TYPE_RGBA = 6
    private const val BYTES_PER_RGBA_PIXEL = 4
    private const val FILTER_NONE = 0
    private const val ZLIB_CMF = 0x78
    private const val ZLIB_FLG = 0x01
    private const val MAX_DEFLATE_BLOCK = 65_535
    private const val ADLER32_BASE = 65_521
    private const val ADLER32_INIT = 1
    private const val CRC32_POLYNOMIAL = 0xEDB88320.toInt()
    private const val BYTE_MASK = 0xFF
    private const val SHIFT_24 = 24
    private const val SHIFT_16 = 16
    private const val SHIFT_8 = 8
    private const val BITS_PER_BYTE = 8
    private const val CHUNK_OVERHEAD = 12
    private const val BLOCK_HEADER_SIZE = 5
    private const val HEADER_BYTES_ZLIB = 2
    private const val ADLER_BYTES = 4

    /**
     * Encodes a solid-color RGBA PNG of exact [width] x [height] pixels from packed [argbColor].
     */
    fun createSolidPng(width: Int, height: Int, argbColor: Int): ByteArray {
        require(width > 0 && height > 0) { "PNG dimensions must be positive: ${width}x$height" }
        val r = ((argbColor ushr SHIFT_16) and BYTE_MASK).toByte()
        val g = ((argbColor ushr SHIFT_8) and BYTE_MASK).toByte()
        val b = (argbColor and BYTE_MASK).toByte()
        val a = ((argbColor ushr SHIFT_24) and BYTE_MASK).toByte()

        val rowBytes = 1 + width * BYTES_PER_RGBA_PIXEL
        val rawImage = ByteArray(rowBytes * height)
        for (y in 0 until height) {
            val rowStart = y * rowBytes
            rawImage[rowStart] = FILTER_NONE.toByte()
            var offset = rowStart + 1
            for (x in 0 until width) {
                rawImage[offset++] = r
                rawImage[offset++] = g
                rawImage[offset++] = b
                rawImage[offset++] = a
            }
        }

        val idatData = compressStoredZlib(rawImage)
        val ihdrData = buildIhdr(width, height)
        val totalSize =
            BITS_PER_BYTE +
                (CHUNK_OVERHEAD + ihdrData.size) +
                (CHUNK_OVERHEAD + idatData.size) +
                CHUNK_OVERHEAD
        val out = ByteArray(totalSize)
        var pos = 0
        pos = writeSignature(out, pos)
        pos = writeChunk(out, pos, "IHDR", ihdrData)
        pos = writeChunk(out, pos, "IDAT", idatData)
        writeChunk(out, pos, "IEND", ByteArray(0))
        return out
    }

    private fun buildIhdr(width: Int, height: Int): ByteArray {
        val data = ByteArray(IHDR_DATA_SIZE)
        writeIntBe(data, 0, width)
        writeIntBe(data, BYTES_PER_RGBA_PIXEL, height)
        data[BITS_PER_BYTE] = BIT_DEPTH_8.toByte()
        data[BITS_PER_BYTE + 1] = COLOR_TYPE_RGBA.toByte()
        data[BITS_PER_BYTE + 2] = 0
        data[BITS_PER_BYTE + 3] = 0
        data[BITS_PER_BYTE + 4] = 0
        return data
    }

    private fun compressStoredZlib(raw: ByteArray): ByteArray {
        val blockCount = maxOf(1, (raw.size + MAX_DEFLATE_BLOCK - 1) / MAX_DEFLATE_BLOCK)
        val totalSize = HEADER_BYTES_ZLIB + blockCount * BLOCK_HEADER_SIZE + raw.size + ADLER_BYTES
        val out = ByteArray(totalSize)
        var pos = 0
        out[pos++] = ZLIB_CMF.toByte()
        out[pos++] = ZLIB_FLG.toByte()

        var remaining = raw.size
        var srcOffset = 0
        var blockIndex = 0
        while (blockIndex < blockCount) {
            val len = minOf(MAX_DEFLATE_BLOCK, remaining)
            val isFinal = blockIndex == blockCount - 1
            out[pos++] = (if (isFinal) 1 else 0).toByte()
            out[pos++] = (len and BYTE_MASK).toByte()
            out[pos++] = ((len ushr SHIFT_8) and BYTE_MASK).toByte()
            val nlen = len.inv() and 0xFFFF
            out[pos++] = (nlen and BYTE_MASK).toByte()
            out[pos++] = ((nlen ushr SHIFT_8) and BYTE_MASK).toByte()
            raw.copyInto(
                destination = out,
                destinationOffset = pos,
                startIndex = srcOffset,
                endIndex = srcOffset + len,
            )
            pos += len
            srcOffset += len
            remaining -= len
            blockIndex++
        }
        writeIntBe(out, pos, adler32(raw))
        return out
    }

    private fun writeSignature(out: ByteArray, start: Int): Int {
        val sig =
            byteArrayOf(
                PNG_SIGNATURE_B0.toByte(),
                PNG_SIGNATURE_B1.toByte(),
                PNG_SIGNATURE_B2.toByte(),
                PNG_SIGNATURE_B3.toByte(),
                PNG_SIGNATURE_B4.toByte(),
                PNG_SIGNATURE_B5.toByte(),
                PNG_SIGNATURE_B6.toByte(),
                PNG_SIGNATURE_B7.toByte(),
            )
        sig.copyInto(out, start)
        return start + sig.size
    }

    private fun writeChunk(out: ByteArray, start: Int, type: String, data: ByteArray): Int {
        var pos = start
        writeIntBe(out, pos, data.size)
        pos += BYTES_PER_RGBA_PIXEL
        val typeStart = pos
        for (i in type.indices) {
            out[pos++] = type[i].code.toByte()
        }
        data.copyInto(out, pos)
        pos += data.size
        val crc = crc32(out, typeStart, BYTES_PER_RGBA_PIXEL + data.size)
        writeIntBe(out, pos, crc)
        return pos + BYTES_PER_RGBA_PIXEL
    }

    private fun writeIntBe(out: ByteArray, offset: Int, value: Int) {
        out[offset] = ((value ushr SHIFT_24) and BYTE_MASK).toByte()
        out[offset + 1] = ((value ushr SHIFT_16) and BYTE_MASK).toByte()
        out[offset + 2] = ((value ushr SHIFT_8) and BYTE_MASK).toByte()
        out[offset + 3] = (value and BYTE_MASK).toByte()
    }

    private fun adler32(bytes: ByteArray): Int {
        var s1 = ADLER32_INIT
        var s2 = 0
        for (b in bytes) {
            s1 = (s1 + (b.toInt() and BYTE_MASK)) % ADLER32_BASE
            s2 = (s2 + s1) % ADLER32_BASE
        }
        return (s2 shl SHIFT_16) or s1
    }

    private fun crc32(bytes: ByteArray, offset: Int, length: Int): Int {
        var crc = -1
        for (i in offset until (offset + length)) {
            crc = crc xor (bytes[i].toInt() and BYTE_MASK)
            repeat(BITS_PER_BYTE) {
                crc =
                    if ((crc and 1) != 0) {
                        (crc ushr 1) xor CRC32_POLYNOMIAL
                    } else {
                        crc ushr 1
                    }
            }
        }
        return crc.inv()
    }
}
