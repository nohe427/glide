package com.bumptech.glide.core.load.resource.bitmap

import com.bumptech.glide.core.load.CoreImageHeaderParser
import com.bumptech.glide.core.load.CoreImageHeaderParser.Companion.UNKNOWN_ORIENTATION
import com.bumptech.glide.core.load.CoreImageType
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.util.CoreLogger
import okio.BufferedSource
import okio.IOException

/**
 * Multiplatform parser for sniffing image formats (JPEG, GIF, PNG, WebP, AVIF, HEIF), EXIF
 * orientations, and JPEG Multi-Picture Format (MPF) APP2 metadata (Ultra HDR Gainmap).
 *
 * Preserves exact byte-level semantics of
 * `com.bumptech.glide.load.resource.bitmap.DefaultImageHeaderParser` with zero `java.io`,
 * `java.nio`, or `android.util.Log` dependencies.
 */
@Suppress("TooManyFunctions")
public class CoreDefaultImageHeaderParser : CoreImageHeaderParser {
    override fun getType(data: ByteArray): CoreImageType = getType(ByteArrayReader(data))

    override fun getType(source: BufferedSource): CoreImageType =
        getType(BufferedSourceReader(source))

    override fun getOrientation(data: ByteArray, arrayPool: CoreLruArrayPool): Int =
        getOrientation(ByteArrayReader(data), arrayPool)

    override fun getOrientation(source: BufferedSource, arrayPool: CoreLruArrayPool): Int =
        getOrientation(BufferedSourceReader(source), arrayPool)

    override fun hasJpegMpf(data: ByteArray, arrayPool: CoreLruArrayPool): Boolean =
        hasJpegMpf(ByteArrayReader(data), arrayPool)

    override fun hasJpegMpf(source: BufferedSource, arrayPool: CoreLruArrayPool): Boolean =
        hasJpegMpf(BufferedSourceReader(source), arrayPool)

    private fun hasJpegMpf(reader: HeaderByteReader, arrayPool: CoreLruArrayPool): Boolean {
        return try {
            var found = false
            if (getType(reader) == CoreImageType.JPEG) {
                var app2SegmentLength = moveToApp2SegmentAndGetLength(reader)
                while (app2SegmentLength > 0 && !found) {
                    val app2Data = arrayPool.getByteArray(app2SegmentLength)
                    try {
                        found = hasJpegMpfPreamble(reader, app2Data, app2SegmentLength)
                    } finally {
                        arrayPool.put(app2Data)
                    }
                    if (!found) {
                        app2SegmentLength = moveToApp2SegmentAndGetLength(reader)
                    }
                }
                if (!found && CoreLogger.isLoggable(TAG, CoreLogger.VERBOSE)) {
                    CoreLogger.v(
                        TAG,
                        "hasMpf: Failed to parse APP2 segment length, or no APP2 segment with" +
                            " MPF metadata found",
                    )
                }
            }
            found
        } catch (_: HeaderByteReader.EndOfFileException) {
            false
        }
    }

    @Suppress("ReturnCount")
    private fun getType(reader: HeaderByteReader): CoreImageType {
        return try {
            val firstTwoBytes = reader.getUInt16()
            // JPEG.
            if (firstTwoBytes == EXIF_MAGIC_NUMBER) {
                return CoreImageType.JPEG
            }

            val firstThreeBytes = (firstTwoBytes shl BITS_PER_BYTE) or reader.getUInt8().toInt()
            if (firstThreeBytes == GIF_HEADER) {
                return CoreImageType.GIF
            }

            val firstFourBytes = (firstThreeBytes shl BITS_PER_BYTE) or reader.getUInt8().toInt()
            // PNG.
            if (firstFourBytes == PNG_HEADER) {
                return sniffPng(reader)
            }

            if (firstFourBytes != RIFF_HEADER) {
                // Check for AVIF/HEIF (reads up to 32 bytes). If it is a valid FTYP box,
                // firstFourBytes is the box size.
                return sniffFtyp(reader, boxSize = firstFourBytes)
            }

            sniffWebp(reader)
        } catch (_: HeaderByteReader.EndOfFileException) {
            CoreImageType.UNKNOWN
        }
    }

    private fun sniffPng(reader: HeaderByteReader): CoreImageType {
        reader.skip(PNG_COLOR_TYPE_SKIP_BYTES)
        return try {
            val alpha = reader.getUInt8().toInt()
            // An RGB indexed PNG (color type 3) can also have transparency via tRNS.
            if (alpha >= PNG_ALPHA_COLOR_TYPE_THRESHOLD) {
                CoreImageType.PNG_A
            } else {
                CoreImageType.PNG
            }
        } catch (_: HeaderByteReader.EndOfFileException) {
            CoreImageType.PNG
        }
    }

    @Suppress("ReturnCount")
    private fun sniffWebp(reader: HeaderByteReader): CoreImageType {
        // WebP (reads up to 21 bytes). Bytes 4 - 7 contain length information; skip them.
        reader.skip(RIFF_LENGTH_SKIP_BYTES)
        val thirdFourBytes = (reader.getUInt16() shl BITS_PER_SHORT) or reader.getUInt16()
        if (thirdFourBytes != WEBP_HEADER) {
            return CoreImageType.UNKNOWN
        }
        val fourthFourBytes = (reader.getUInt16() shl BITS_PER_SHORT) or reader.getUInt16()
        if ((fourthFourBytes and VP8_HEADER_MASK) != VP8_HEADER) {
            return CoreImageType.UNKNOWN
        }
        if ((fourthFourBytes and VP8_HEADER_TYPE_MASK) == VP8_HEADER_TYPE_EXTENDED) {
            reader.skip(WEBP_FLAGS_SKIP_BYTES)
            val flags = reader.getUInt8().toInt()
            return when {
                (flags and WEBP_EXTENDED_ANIMATION_FLAG) != 0 -> CoreImageType.ANIMATED_WEBP
                (flags and WEBP_EXTENDED_ALPHA_FLAG) != 0 -> CoreImageType.WEBP_A
                else -> CoreImageType.WEBP
            }
        }
        if ((fourthFourBytes and VP8_HEADER_TYPE_MASK) == VP8_HEADER_TYPE_LOSSLESS) {
            reader.skip(WEBP_FLAGS_SKIP_BYTES)
            val flags = reader.getUInt8().toInt()
            return if ((flags and WEBP_LOSSLESS_ALPHA_FLAG) != 0) {
                CoreImageType.WEBP_A
            } else {
                CoreImageType.WEBP
            }
        }
        return CoreImageType.WEBP
    }

    /**
     * Checks whether the input begins with an ISO BMFF `ftyp` box representing AVIF, animated AVIF,
     * or HEIF.
     */
    @Suppress("ReturnCount", "CyclomaticComplexMethod")
    private fun sniffFtyp(reader: HeaderByteReader, boxSize: Int): CoreImageType {
        val chunkType = (reader.getUInt16() shl BITS_PER_SHORT) or reader.getUInt16()
        if (chunkType != FTYP_HEADER) {
            return CoreImageType.UNKNOWN
        }
        // Major brand.
        var brand = (reader.getUInt16() shl BITS_PER_SHORT) or reader.getUInt16()
        if (brand == AVIS_BRAND) {
            return CoreImageType.ANIMATED_AVIF
        }
        var avifBrandSeen = brand == AVIF_BRAND
        var heifBrandSeen = isHeifBrand(brand)
        // Skip the minor version.
        reader.skip(FTYP_MINOR_VERSION_BYTES)
        // Check the first five minor brands.
        var sizeRemaining = boxSize - FTYP_HEADER_SIZE_BYTES
        if (sizeRemaining % FTYP_BRAND_SIZE_BYTES == 0) {
            var i = 0
            while (i < MAX_FTYP_MINOR_BRANDS && sizeRemaining > 0) {
                brand = (reader.getUInt16() shl BITS_PER_SHORT) or reader.getUInt16()
                if (brand == AVIS_BRAND) {
                    return CoreImageType.ANIMATED_AVIF
                } else if (brand == AVIF_BRAND) {
                    avifBrandSeen = true
                } else if (isHeifBrand(brand)) {
                    heifBrandSeen = true
                }
                ++i
                sizeRemaining -= FTYP_BRAND_SIZE_BYTES
            }
        }
        if (avifBrandSeen) {
            return CoreImageType.AVIF
        }
        if (heifBrandSeen) {
            return CoreImageType.HEIF
        }
        return CoreImageType.UNKNOWN
    }

    @Suppress("ReturnCount")
    private fun getOrientation(reader: HeaderByteReader, arrayPool: CoreLruArrayPool): Int {
        return try {
            val magicNumber = reader.getUInt16()
            if (!handles(magicNumber)) {
                if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                    CoreLogger.d(TAG, "Parser doesn't handle magic number: $magicNumber")
                }
                return UNKNOWN_ORIENTATION
            }
            val exifSegmentLength = moveToExifSegmentAndGetLength(reader)
            if (exifSegmentLength < 0) {
                if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                    CoreLogger.d(
                        TAG,
                        "Failed to parse exif segment length, or exif segment not found",
                    )
                }
                return UNKNOWN_ORIENTATION
            }
            val exifData = arrayPool.getByteArray(exifSegmentLength)
            try {
                parseExifSegment(reader, exifData, exifSegmentLength)
            } finally {
                arrayPool.put(exifData)
            }
        } catch (_: HeaderByteReader.EndOfFileException) {
            UNKNOWN_ORIENTATION
        }
    }

    private fun parseExifSegment(
        reader: HeaderByteReader,
        tempArray: ByteArray,
        exifSegmentLength: Int,
    ): Int {
        val read = reader.read(tempArray, exifSegmentLength)
        if (read != exifSegmentLength) {
            if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                CoreLogger.d(
                    TAG,
                    "Unable to read exif segment data, length: $exifSegmentLength," +
                        " actually read: $read",
                )
            }
            return UNKNOWN_ORIENTATION
        }

        val hasPreamble = hasJpegExifPreamble(tempArray, exifSegmentLength)
        return if (hasPreamble) {
            parseExifSegment(RandomAccessReader(tempArray, exifSegmentLength))
        } else {
            if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                CoreLogger.d(TAG, "Missing jpeg exif preamble")
            }
            UNKNOWN_ORIENTATION
        }
    }

    private fun hasJpegExifPreamble(exifData: ByteArray, exifSegmentLength: Int): Boolean =
        hasMatchingBytes(exifData, exifSegmentLength, JPEG_EXIF_SEGMENT_PREAMBLE_BYTES)

    private fun hasJpegMpfPreamble(
        reader: HeaderByteReader,
        tempArray: ByteArray,
        app2SegmentLength: Int,
    ): Boolean {
        val read = reader.read(tempArray, app2SegmentLength)
        if (read != app2SegmentLength) {
            if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                CoreLogger.d(
                    TAG,
                    "Unable to read APP2 segment data, length: $app2SegmentLength," +
                        " actually read: $read",
                )
            }
            return false
        }
        return hasMatchingBytes(tempArray, app2SegmentLength, JPEG_MPF_SEGMENT_PREAMBLE_BYTES)
    }

    private fun hasMatchingBytes(
        bytes: ByteArray,
        byteLength: Int,
        bytesToMatch: ByteArray,
    ): Boolean {
        var result = byteLength > bytesToMatch.size
        if (result) {
            for (i in bytesToMatch.indices) {
                if (bytes[i] != bytesToMatch[i]) {
                    result = false
                    break
                }
            }
        }
        return result
    }

    private fun moveToExifSegmentAndGetLength(reader: HeaderByteReader): Int =
        moveToSegmentAndGetLength(reader, EXIF_SEGMENT_TYPE)

    private fun moveToApp2SegmentAndGetLength(reader: HeaderByteReader): Int =
        moveToSegmentAndGetLength(reader, APP2_SEGMENT_TYPE)

    @Suppress("ReturnCount")
    private fun moveToSegmentAndGetLength(
        reader: HeaderByteReader,
        requestedSegmentType: Int,
    ): Int {
        while (true) {
            val segmentId = reader.getUInt8().toInt()
            if (segmentId != SEGMENT_START_ID) {
                if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                    CoreLogger.d(TAG, "Unknown segmentId=$segmentId")
                }
                return -1
            }

            val segmentType = reader.getUInt8().toInt()
            if (segmentType == SEGMENT_SOS) {
                return -1
            } else if (segmentType == MARKER_EOI) {
                if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                    CoreLogger.d(TAG, "Found MARKER_EOI in $requestedSegmentType segment")
                }
                return -1
            }

            val segmentLength = reader.getUInt16()
            // A segment includes the 2 bytes that specify its length.
            val segmentContentsLength = segmentLength - SEGMENT_LENGTH_FIELD_BYTES
            if (segmentType != requestedSegmentType) {
                val skipped = reader.skip(segmentContentsLength.toLong())
                if (skipped != segmentContentsLength.toLong()) {
                    if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                        CoreLogger.d(
                            TAG,
                            "Unable to skip enough data, type: $segmentType, wanted to skip:" +
                                " $segmentContentsLength, but actually skipped: $skipped",
                        )
                    }
                    return -1
                }
            } else {
                return segmentContentsLength
            }
        }
    }

    private class RandomAccessReader(private val data: ByteArray, val length: Int) {
        private var isBigEndian: Boolean = true

        fun order(bigEndian: Boolean) {
            isBigEndian = bigEndian
        }

        fun getInt32(offset: Int): Int {
            if (!isAvailable(offset, INT_BYTE_SIZE)) {
                return -1
            }
            val b0 = data[offset].toInt() and BYTE_MASK
            val b1 = data[offset + 1].toInt() and BYTE_MASK
            val b2 = data[offset + 2].toInt() and BYTE_MASK
            val b3 = data[offset + 3].toInt() and BYTE_MASK
            return if (isBigEndian) {
                (b0 shl SHIFT_24) or (b1 shl SHIFT_16) or (b2 shl SHIFT_8) or b3
            } else {
                b0 or (b1 shl SHIFT_8) or (b2 shl SHIFT_16) or (b3 shl SHIFT_24)
            }
        }

        fun getInt16(offset: Int): Short {
            if (!isAvailable(offset, SHORT_BYTE_SIZE)) {
                return -1
            }
            val b0 = data[offset].toInt() and BYTE_MASK
            val b1 = data[offset + 1].toInt() and BYTE_MASK
            val value = if (isBigEndian) (b0 shl SHIFT_8) or b1 else b0 or (b1 shl SHIFT_8)
            return value.toShort()
        }

        private fun isAvailable(offset: Int, byteSize: Int): Boolean =
            offset >= 0 && length - offset >= byteSize
    }

    private interface HeaderByteReader {
        fun getUInt8(): Short

        fun getUInt16(): Int

        fun read(buffer: ByteArray, byteCount: Int): Int

        fun skip(total: Long): Long

        class EndOfFileException : IOException("Unexpectedly reached end of a file")
    }

    private class ByteArrayReader(private val data: ByteArray) : HeaderByteReader {
        private var pos: Int = 0

        override fun getUInt8(): Short {
            if (pos >= data.size) {
                throw HeaderByteReader.EndOfFileException()
            }
            return (data[pos++].toInt() and BYTE_MASK).toShort()
        }

        override fun getUInt16(): Int = (getUInt8().toInt() shl BITS_PER_BYTE) or getUInt8().toInt()

        override fun read(buffer: ByteArray, byteCount: Int): Int {
            val toRead = minOf(byteCount, data.size - pos)
            if (toRead <= 0) {
                return -1
            }
            data.copyInto(
                destination = buffer,
                destinationOffset = 0,
                startIndex = pos,
                endIndex = pos + toRead,
            )
            pos += toRead
            return toRead
        }

        override fun skip(total: Long): Long {
            if (total <= 0L) {
                return 0L
            }
            val toSkip = minOf((data.size - pos).toLong(), total).toInt()
            pos += toSkip
            return toSkip.toLong()
        }
    }

    private class BufferedSourceReader(source: BufferedSource) : HeaderByteReader {
        private val peeked: BufferedSource = source.peek()

        override fun getUInt8(): Short {
            if (!peeked.request(1L)) {
                throw HeaderByteReader.EndOfFileException()
            }
            return (peeked.readByte().toInt() and BYTE_MASK).toShort()
        }

        override fun getUInt16(): Int = (getUInt8().toInt() shl BITS_PER_BYTE) or getUInt8().toInt()

        override fun read(buffer: ByteArray, byteCount: Int): Int {
            var numBytesRead = 0
            var lastReadResult = 0
            while (numBytesRead < byteCount) {
                lastReadResult = peeked.read(buffer, numBytesRead, byteCount - numBytesRead)
                if (lastReadResult == -1) {
                    break
                }
                numBytesRead += lastReadResult
            }
            if (numBytesRead == 0 && lastReadResult == -1) {
                throw HeaderByteReader.EndOfFileException()
            }
            return numBytesRead
        }

        override fun skip(total: Long): Long {
            if (total <= 0L) {
                return 0L
            }
            var remaining = total
            while (remaining > 0L) {
                if (!peeked.request(1L)) {
                    break
                }
                val available = peeked.buffer.size
                val toSkip = minOf(available, remaining)
                peeked.skip(toSkip)
                remaining -= toSkip
            }
            return total - remaining
        }
    }

    public companion object {
        private const val TAG = "DfltImageHeaderParser"

        private const val GIF_HEADER = 0x474946
        private const val PNG_HEADER = 0x89504E47.toInt()
        internal const val EXIF_MAGIC_NUMBER: Int = 0xFFD8

        // "MM"
        private const val MOTOROLA_TIFF_MAGIC_NUMBER = 0x4D4D

        // "II"
        private const val INTEL_TIFF_MAGIC_NUMBER = 0x4949
        private const val JPEG_EXIF_SEGMENT_PREAMBLE = "Exif\u0000\u0000"
        internal val JPEG_EXIF_SEGMENT_PREAMBLE_BYTES: ByteArray =
            JPEG_EXIF_SEGMENT_PREAMBLE.encodeToByteArray()
        private const val JPEG_MPF_SEGMENT_PREAMBLE = "MPF"
        internal val JPEG_MPF_SEGMENT_PREAMBLE_BYTES: ByteArray =
            JPEG_MPF_SEGMENT_PREAMBLE.encodeToByteArray()

        private const val SEGMENT_SOS = 0xDA
        private const val MARKER_EOI = 0xD9
        internal const val SEGMENT_START_ID: Int = 0xFF
        internal const val EXIF_SEGMENT_TYPE: Int = 0xE1
        internal const val APP2_SEGMENT_TYPE: Int = 0xE2
        private const val ORIENTATION_TAG_TYPE = 0x0112
        private val BYTES_PER_FORMAT = intArrayOf(0, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8)

        // WebP-related
        // "RIFF"
        private const val RIFF_HEADER = 0x52494646

        // "WEBP"
        private const val WEBP_HEADER = 0x57454250

        // "VP8\0"
        private const val VP8_HEADER = 0x56503800
        private const val VP8_HEADER_MASK = 0xFFFFFF00.toInt()
        private const val VP8_HEADER_TYPE_MASK = 0x000000FF

        // 'X'
        private const val VP8_HEADER_TYPE_EXTENDED = 0x00000058

        // 'L'
        private const val VP8_HEADER_TYPE_LOSSLESS = 0x0000004C
        private const val WEBP_EXTENDED_ANIMATION_FLAG = 1 shl 1
        private const val WEBP_EXTENDED_ALPHA_FLAG = 1 shl 4
        private const val WEBP_LOSSLESS_ALPHA_FLAG = 1 shl 3

        // AVIF-related
        // "ftyp"
        private const val FTYP_HEADER = 0x66747970

        // "avif"
        private const val AVIF_BRAND = 0x61766966

        // "avis"
        private const val AVIS_BRAND = 0x61766973

        // HEIF-related
        private const val HEIC_BRAND = 0x68656963
        private const val HEIX_BRAND = 0x68656978
        private const val HEVC_BRAND = 0x68657663
        private const val HEVX_BRAND = 0x68657678
        private const val MIF1_BRAND = 0x6d696631
        private const val MSF1_BRAND = 0x6d736631

        private const val BYTE_MASK = 0xFF
        private const val BITS_PER_BYTE = 8
        private const val BITS_PER_SHORT = 16
        private const val SHIFT_8 = 8
        private const val SHIFT_16 = 16
        private const val SHIFT_24 = 24
        private const val SHORT_BYTE_SIZE = 2
        private const val INT_BYTE_SIZE = 4
        private const val PNG_COLOR_TYPE_SKIP_BYTES = 21L
        private const val PNG_ALPHA_COLOR_TYPE_THRESHOLD = 3
        private const val RIFF_LENGTH_SKIP_BYTES = 4L
        private const val WEBP_FLAGS_SKIP_BYTES = 4L
        private const val FTYP_MINOR_VERSION_BYTES = 4L
        private const val FTYP_HEADER_SIZE_BYTES = 16
        private const val FTYP_BRAND_SIZE_BYTES = 4
        private const val MAX_FTYP_MINOR_BRANDS = 5
        private const val SEGMENT_LENGTH_FIELD_BYTES = 2
        private const val TIFF_FIRST_IFD_OFFSET_DELTA = 4
        private const val IFD_ENTRY_SIZE_BYTES = 12
        private const val IFD_TAG_COUNT_BYTES = 2
        private const val TAG_FORMAT_OFFSET = 2
        private const val TAG_COMPONENT_COUNT_OFFSET = 4
        private const val TAG_VALUE_OFFSET = 8
        private const val MIN_TIFF_FORMAT_CODE = 1
        private const val MAX_TIFF_FORMAT_CODE = 12
        private const val MAX_ORIENTATION_BYTE_COUNT = 4

        private fun isHeifBrand(brand: Int): Boolean =
            brand == HEIC_BRAND ||
                brand == HEIX_BRAND ||
                brand == HEVC_BRAND ||
                brand == HEVX_BRAND ||
                brand == MIF1_BRAND ||
                brand == MSF1_BRAND

        private fun handles(imageMagicNumber: Int): Boolean =
            (imageMagicNumber and EXIF_MAGIC_NUMBER) == EXIF_MAGIC_NUMBER ||
                imageMagicNumber == MOTOROLA_TIFF_MAGIC_NUMBER ||
                imageMagicNumber == INTEL_TIFF_MAGIC_NUMBER

        private fun calcTagOffset(ifdOffset: Int, tagIndex: Int): Int =
            ifdOffset + IFD_TAG_COUNT_BYTES + IFD_ENTRY_SIZE_BYTES * tagIndex

        private fun parseExifSegment(segmentData: RandomAccessReader): Int {
            val headerOffsetSize = JPEG_EXIF_SEGMENT_PREAMBLE.length

            val byteOrderIdentifier = segmentData.getInt16(headerOffsetSize).toInt()
            val isBigEndian =
                when (byteOrderIdentifier) {
                    MOTOROLA_TIFF_MAGIC_NUMBER -> true
                    INTEL_TIFF_MAGIC_NUMBER -> false
                    else -> {
                        if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                            CoreLogger.d(TAG, "Unknown endianness = $byteOrderIdentifier")
                        }
                        true
                    }
                }

            segmentData.order(isBigEndian)

            val firstIfdOffset =
                segmentData.getInt32(headerOffsetSize + TIFF_FIRST_IFD_OFFSET_DELTA) +
                    headerOffsetSize
            val tagCount = segmentData.getInt16(firstIfdOffset).toInt()
            for (i in 0 until tagCount) {
                val orientation =
                    parseOrientationTag(segmentData, calcTagOffset(firstIfdOffset, i), i)
                if (orientation != UNKNOWN_ORIENTATION) {
                    return orientation
                }
            }

            return UNKNOWN_ORIENTATION
        }

        @Suppress("CyclomaticComplexMethod", "ReturnCount")
        private fun parseOrientationTag(
            segmentData: RandomAccessReader,
            tagOffset: Int,
            tagIndex: Int,
        ): Int {
            val tagType = segmentData.getInt16(tagOffset).toInt()
            if (tagType != ORIENTATION_TAG_TYPE) {
                return UNKNOWN_ORIENTATION
            }

            val formatCode = segmentData.getInt16(tagOffset + TAG_FORMAT_OFFSET).toInt()
            if (formatCode < MIN_TIFF_FORMAT_CODE || formatCode > MAX_TIFF_FORMAT_CODE) {
                if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                    CoreLogger.d(TAG, "Got invalid format code = $formatCode")
                }
                return UNKNOWN_ORIENTATION
            }

            val componentCount = segmentData.getInt32(tagOffset + TAG_COMPONENT_COUNT_OFFSET)
            if (componentCount < 0) {
                if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                    CoreLogger.d(TAG, "Negative tiff component count")
                }
                return UNKNOWN_ORIENTATION
            }

            if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                CoreLogger.d(
                    TAG,
                    "Got tagIndex=$tagIndex tagType=$tagType formatCode=$formatCode" +
                        " componentCount=$componentCount",
                )
            }

            // Preserve exact DefaultImageHeaderParser.java byteCount formula.
            val byteCount = componentCount + BYTES_PER_FORMAT[formatCode]
            if (byteCount > MAX_ORIENTATION_BYTE_COUNT) {
                if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                    CoreLogger.d(
                        TAG,
                        "Got byte count > 4, not orientation, continuing," +
                            " formatCode=$formatCode",
                    )
                }
                return UNKNOWN_ORIENTATION
            }

            val tagValueOffset = tagOffset + TAG_VALUE_OFFSET
            if (tagValueOffset < 0 || tagValueOffset > segmentData.length) {
                if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                    CoreLogger.d(TAG, "Illegal tagValueOffset=$tagValueOffset tagType=$tagType")
                }
                return UNKNOWN_ORIENTATION
            }

            if (byteCount < 0 || tagValueOffset + byteCount > segmentData.length) {
                if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                    CoreLogger.d(TAG, "Illegal number of bytes for TI tag data tagType=$tagType")
                }
                return UNKNOWN_ORIENTATION
            }

            // Assume componentCount == 1 && formatCode == 3.
            return segmentData.getInt16(tagValueOffset).toInt()
        }
    }
}
