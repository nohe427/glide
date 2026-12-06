package com.bumptech.glide.core.load.resource.bitmap

import com.bumptech.glide.core.load.CoreImageHeaderParser
import com.bumptech.glide.core.load.CoreImageHeaderParserUtils
import com.bumptech.glide.core.load.CoreImageType
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.loadHeaderFixture
import com.bumptech.glide.core.util.CoreLogger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer

@Suppress("TooManyFunctions")
public class CoreDefaultImageHeaderParserTest {
    @Test
    public fun canParsePngType() {
        val data = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        assertBothInputs(data) { parser, bytes, source, _ ->
            assertEquals(CoreImageType.PNG, parser.getType(bytes))
            assertEquals(CoreImageType.PNG, parser.getType(source))
        }
    }

    @Test
    public fun canParsePngWithAlpha() {
        for (colorType in 3..6) {
            val data = generatePngHeaderWithIhdr(colorType)
            assertBothInputs(data) { parser, bytes, source, _ ->
                assertEquals(CoreImageType.PNG_A, parser.getType(bytes))
                assertEquals(CoreImageType.PNG_A, parser.getType(source))
            }
        }
    }

    @Test
    public fun canParsePngWithoutAlpha() {
        for (colorType in 0..2) {
            val data = generatePngHeaderWithIhdr(colorType)
            assertBothInputs(data) { parser, bytes, source, _ ->
                assertEquals(CoreImageType.PNG, parser.getType(bytes))
                assertEquals(CoreImageType.PNG, parser.getType(source))
            }
        }
    }

    @Test
    public fun canParseJpegType() {
        val data = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
        assertBothInputs(data) { parser, bytes, source, _ ->
            assertEquals(CoreImageType.JPEG, parser.getType(bytes))
            assertEquals(CoreImageType.JPEG, parser.getType(source))
        }
    }

    @Test
    public fun canParseGifType() {
        val data = byteArrayOf('G'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte())
        assertBothInputs(data) { parser, bytes, source, _ ->
            assertEquals(CoreImageType.GIF, parser.getType(bytes))
            assertEquals(CoreImageType.GIF, parser.getType(source))
        }
    }

    @Test
    public fun canParseWebpVariants() {
        val losslessAlpha = webpHeader(subtype = 0x4C, flags = 0x2F)
        val losslessNoAlpha = webpHeader(subtype = 0x4C, flags = 0x00)
        val extendedAlpha = webpHeader(subtype = 0x58, flags = 0x10)
        val extendedNoAlpha = webpHeader(subtype = 0x58, flags = 0x00)
        val extendedAnimated = webpHeader(subtype = 0x58, flags = 0x02)
        val extendedAlphaAnimated = webpHeader(subtype = 0x58, flags = 0x12)
        val simpleLossy = webpHeader(subtype = 0x20, flags = 0x00)

        val cases =
            listOf(
                losslessAlpha to CoreImageType.WEBP_A,
                losslessNoAlpha to CoreImageType.WEBP,
                extendedAlpha to CoreImageType.WEBP_A,
                extendedNoAlpha to CoreImageType.WEBP,
                extendedAnimated to CoreImageType.ANIMATED_WEBP,
                extendedAlphaAnimated to CoreImageType.ANIMATED_WEBP,
                simpleLossy to CoreImageType.WEBP,
            )
        for ((data, expected) in cases) {
            assertBothInputs(data) { parser, bytes, source, _ ->
                assertEquals(expected, parser.getType(bytes))
                assertEquals(expected, parser.getType(source))
            }
        }
    }

    @Test
    public fun canParseRealAnimatedWebpFile() {
        val data = loadHeaderFixture("animated_webp.webp")
        assertBothInputs(data) { parser, bytes, source, _ ->
            assertEquals(CoreImageType.ANIMATED_WEBP, parser.getType(bytes))
            assertEquals(CoreImageType.ANIMATED_WEBP, parser.getType(source))
        }
    }

    @Test
    public fun canParseAvifMajorAndMinorBrandsAndAnimatedAvif() {
        val avifMajor = ftypBox(majorBrand = "avif", minorBrands = listOf("mif1", "miaf", "MA1B"))
        assertBothInputs(avifMajor) { parser, bytes, source, _ ->
            assertEquals(CoreImageType.AVIF, parser.getType(bytes))
            assertEquals(CoreImageType.AVIF, parser.getType(source))
        }

        val avisMajor = ftypBox(majorBrand = "avis", minorBrands = listOf("mif1", "miaf", "MA1B"))
        assertBothInputs(avisMajor) { parser, bytes, source, _ ->
            assertEquals(CoreImageType.ANIMATED_AVIF, parser.getType(bytes))
            assertEquals(CoreImageType.ANIMATED_AVIF, parser.getType(source))
        }

        val avifMinor = ftypBox(majorBrand = "mif1", minorBrands = listOf("miaf", "avif", "MA1B"))
        assertBothInputs(avifMinor) { parser, bytes, source, _ ->
            assertEquals(CoreImageType.AVIF, parser.getType(bytes))
            assertEquals(CoreImageType.AVIF, parser.getType(source))
        }

        val avisMinor = ftypBox(majorBrand = "mif1", minorBrands = listOf("miaf", "avif", "avis"))
        assertBothInputs(avisMinor) { parser, bytes, source, _ ->
            assertEquals(CoreImageType.ANIMATED_AVIF, parser.getType(bytes))
            assertEquals(CoreImageType.ANIMATED_AVIF, parser.getType(source))
        }

        val avifAfterFiveMinorBrands =
            ftypBox(
                majorBrand = "mif1",
                minorBrands = listOf("mif1", "miaf", "MA1B", "mif1", "miaf", "avif"),
            )
        assertBothInputs(avifAfterFiveMinorBrands) { parser, bytes, source, _ ->
            assertNotEquals(CoreImageType.AVIF, parser.getType(bytes))
            assertNotEquals(CoreImageType.AVIF, parser.getType(source))
            assertEquals(CoreImageType.HEIF, parser.getType(bytes))
        }
    }

    @Test
    public fun canParseRealAnimatedAvifFile() {
        val data = loadHeaderFixture("animated_avif.avif")
        assertBothInputs(data) { parser, bytes, source, _ ->
            assertEquals(CoreImageType.ANIMATED_AVIF, parser.getType(bytes))
            assertEquals(CoreImageType.ANIMATED_AVIF, parser.getType(source))
        }
    }

    @Test
    public fun canParseHeifMajorAndMinorBrands() {
        val heifMajor = ftypBox(majorBrand = "heic", minorBrands = listOf("mif1", "msf1", "hevc"))
        assertBothInputs(heifMajor) { parser, bytes, source, _ ->
            assertEquals(CoreImageType.HEIF, parser.getType(bytes))
            assertEquals(CoreImageType.HEIF, parser.getType(source))
        }

        val heifMinor = ftypBox(majorBrand = "xxxx", minorBrands = listOf("msf1", "heic", "hevc"))
        assertBothInputs(heifMinor) { parser, bytes, source, _ ->
            assertEquals(CoreImageType.HEIF, parser.getType(bytes))
            assertEquals(CoreImageType.HEIF, parser.getType(source))
        }
    }

    @Test
    public fun returnsUnknownForEmptyAndUnrecognizedHeaders() {
        val unknown = ByteArray(8)
        assertBothInputs(unknown) { parser, bytes, source, _ ->
            assertEquals(CoreImageType.UNKNOWN, parser.getType(bytes))
            assertEquals(CoreImageType.UNKNOWN, parser.getType(source))
        }

        val empty = ByteArray(0)
        assertBothInputs(empty) { parser, bytes, source, _ ->
            assertEquals(CoreImageType.UNKNOWN, parser.getType(bytes))
            assertEquals(CoreImageType.UNKNOWN, parser.getType(source))
        }
    }

    @Test
    public fun parsesAllExifOrientationsInBigAndLittleEndian() {
        for (orientation in 1..8) {
            for (bigEndian in listOf(true, false)) {
                val jpeg = buildJpegWithExifOrientation(orientation, bigEndian)
                assertBothInputs(jpeg) { parser, bytes, source, pool ->
                    assertEquals(CoreImageType.JPEG, parser.getType(bytes))
                    assertEquals(orientation, parser.getOrientation(bytes, pool))
                    assertEquals(orientation, parser.getOrientation(source, pool))
                }
            }
        }
    }

    @Test
    public fun handlesRealJpegFixturesAndPartialReads() {
        val shortExif = loadHeaderFixture("short_exif_sample.jpg")
        assertBothInputs(shortExif) { parser, bytes, source, pool ->
            assertEquals(
                CoreImageHeaderParser.UNKNOWN_ORIENTATION,
                parser.getOrientation(bytes, pool),
            )
            assertEquals(
                CoreImageHeaderParser.UNKNOWN_ORIENTATION,
                parser.getOrientation(source, pool),
            )
        }

        val rotated = loadHeaderFixture("issue387_rotated_jpeg.jpg")
        assertBothInputs(rotated) { parser, bytes, source, pool ->
            assertEquals(6, parser.getOrientation(bytes, pool))
            assertEquals(6, parser.getOrientation(source, pool))
        }

        // Simulate partial reads returning half the requested bytes per read().
        val partialSource = PartialReadSource(Buffer().write(rotated)).buffer()
        val parser = CoreDefaultImageHeaderParser()
        val pool = CoreLruArrayPool()
        assertEquals(6, parser.getOrientation(partialSource, pool))
    }

    @Test
    public fun handlesTruncatedExifSegmentsGracefully() {
        val pool = CoreLruArrayPool()
        val parser = CoreDefaultImageHeaderParser()

        val truncatedExif =
            byteArrayOf(
                0xFF.toByte(),
                0xD8.toByte(),
                CoreDefaultImageHeaderParser.SEGMENT_START_ID.toByte(),
                CoreDefaultImageHeaderParser.EXIF_SEGMENT_TYPE.toByte(),
                0xFF.toByte(),
                0xFF.toByte(),
            )
        assertEquals(
            CoreImageHeaderParser.UNKNOWN_ORIENTATION,
            parser.getOrientation(truncatedExif, pool),
        )
        assertEquals(
            CoreImageHeaderParser.UNKNOWN_ORIENTATION,
            parser.getOrientation(Buffer().write(truncatedExif), pool),
        )

        val truncatedOtherSegment =
            byteArrayOf(
                0xFF.toByte(),
                0xD8.toByte(),
                CoreDefaultImageHeaderParser.SEGMENT_START_ID.toByte(),
                0xE5.toByte(),
                0xFF.toByte(),
                0xFF.toByte(),
            )
        assertEquals(
            CoreImageHeaderParser.UNKNOWN_ORIENTATION,
            parser.getOrientation(truncatedOtherSegment, pool),
        )

        val preambleBytes = CoreDefaultImageHeaderParser.JPEG_EXIF_SEGMENT_PREAMBLE_BYTES
        val truncatedAfterPreamble =
            Buffer()
                .writeShort(CoreDefaultImageHeaderParser.EXIF_MAGIC_NUMBER)
                .writeByte(CoreDefaultImageHeaderParser.SEGMENT_START_ID)
                .writeByte(CoreDefaultImageHeaderParser.EXIF_SEGMENT_TYPE)
                .writeShort(preambleBytes.size + 2 + 1)
                .write(preambleBytes)
                .readByteArray()
        assertEquals(
            CoreImageHeaderParser.UNKNOWN_ORIENTATION,
            parser.getOrientation(truncatedAfterPreamble, pool),
        )

        val paddedShortExif =
            Buffer()
                .writeShort(CoreDefaultImageHeaderParser.EXIF_MAGIC_NUMBER)
                .writeByte(CoreDefaultImageHeaderParser.SEGMENT_START_ID)
                .writeByte(CoreDefaultImageHeaderParser.EXIF_SEGMENT_TYPE)
                .writeShort(preambleBytes.size + 2 + 1)
                .write(preambleBytes)
                .write(ByteArray(3))
                .readByteArray()
        assertEquals(
            CoreImageHeaderParser.UNKNOWN_ORIENTATION,
            parser.getOrientation(paddedShortExif, pool),
        )
    }

    @Test
    public fun detectsJpegMpfOnRealAndSyntheticInputs() {
        val gainmap = loadHeaderFixture("small_gainmap_image.jpg")
        assertBothInputs(gainmap) { parser, bytes, source, pool ->
            assertTrue(parser.hasJpegMpf(bytes, pool))
            assertTrue(parser.hasJpegMpf(source, pool))
        }

        val nonGainmap = loadHeaderFixture("short_exif_sample.jpg")
        assertBothInputs(nonGainmap) { parser, bytes, source, pool ->
            assertFalse(parser.hasJpegMpf(bytes, pool))
            assertFalse(parser.hasJpegMpf(source, pool))
        }

        // Synthetic JPEG with APP2 ICC_PROFILE followed by APP2 MPF segment.
        val syntheticMpf =
            Buffer()
                .writeShort(CoreDefaultImageHeaderParser.EXIF_MAGIC_NUMBER)
                .writeByte(CoreDefaultImageHeaderParser.SEGMENT_START_ID)
                .writeByte(CoreDefaultImageHeaderParser.APP2_SEGMENT_TYPE)
                .writeShort(2 + 8)
                .writeUtf8("ICC_PROF")
                .writeByte(CoreDefaultImageHeaderParser.SEGMENT_START_ID)
                .writeByte(CoreDefaultImageHeaderParser.APP2_SEGMENT_TYPE)
                .writeShort(2 + 4)
                .writeUtf8("MPF\u0000")
                .writeByte(CoreDefaultImageHeaderParser.SEGMENT_START_ID)
                .writeByte(0xD9)
                .readByteArray()
        assertBothInputs(syntheticMpf) { parser, bytes, source, pool ->
            assertTrue(parser.hasJpegMpf(bytes, pool))
            assertTrue(parser.hasJpegMpf(source, pool))
        }

        // Truncated 2-byte JPEG should safely return false.
        val twoByteJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
        assertBothInputs(twoByteJpeg) { parser, bytes, source, pool ->
            assertFalse(parser.hasJpegMpf(bytes, pool))
            assertFalse(parser.hasJpegMpf(source, pool))
        }
    }

    @Test
    public fun parserUtilsPeeksNonDestructivelyAcrossMultipleParsers() {
        val expectedData = byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8)
        val pool = CoreLruArrayPool()

        // getType
        run {
            val fake1 = RecordingImageHeaderParser()
            val fake2 = RecordingImageHeaderParser()
            val parsers = listOf<CoreImageHeaderParser>(fake1, fake2)
            val source = Buffer().write(expectedData)

            assertEquals(CoreImageType.UNKNOWN, CoreImageHeaderParserUtils.getType(parsers, source))
            assertContentEquals(expectedData, fake1.captured)
            assertContentEquals(expectedData, fake2.captured)
            // Caller's BufferedSource must remain completely unconsumed.
            assertContentEquals(expectedData, source.readByteArray())
        }

        // getOrientation
        run {
            val fake1 = RecordingImageHeaderParser()
            val fake2 = RecordingImageHeaderParser()
            val parsers = listOf<CoreImageHeaderParser>(fake1, fake2)
            val source = Buffer().write(expectedData)

            assertEquals(
                CoreImageHeaderParser.UNKNOWN_ORIENTATION,
                CoreImageHeaderParserUtils.getOrientation(parsers, source, pool),
            )
            assertContentEquals(expectedData, fake1.captured)
            assertContentEquals(expectedData, fake2.captured)
            assertContentEquals(expectedData, source.readByteArray())
        }

        // hasJpegMpf
        run {
            val fake1 = RecordingImageHeaderParser()
            val fake2 = RecordingImageHeaderParser()
            val parsers = listOf<CoreImageHeaderParser>(fake1, fake2)
            val source = Buffer().write(expectedData)

            assertFalse(CoreImageHeaderParserUtils.hasJpegMpf(parsers, source, pool))
            assertContentEquals(expectedData, fake1.captured)
            assertContentEquals(expectedData, fake2.captured)
            assertContentEquals(expectedData, source.readByteArray())
        }

        // Null inputs and ByteArray overloads
        val defaultParsers = listOf<CoreImageHeaderParser>(CoreDefaultImageHeaderParser())
        assertEquals(
            CoreImageType.UNKNOWN,
            CoreImageHeaderParserUtils.getType(defaultParsers, null as ByteArray?),
        )
        assertEquals(
            CoreImageType.UNKNOWN,
            CoreImageHeaderParserUtils.getType(defaultParsers, null as BufferedSource?),
        )
        assertEquals(
            CoreImageHeaderParser.UNKNOWN_ORIENTATION,
            CoreImageHeaderParserUtils.getOrientation(defaultParsers, null as ByteArray?, pool),
        )
        val nullSource: BufferedSource? = null
        assertEquals(
            CoreImageHeaderParser.UNKNOWN_ORIENTATION,
            CoreImageHeaderParserUtils.getOrientation(defaultParsers, nullSource, pool),
        )
        assertFalse(CoreImageHeaderParserUtils.hasJpegMpf(defaultParsers, null as ByteArray?, pool))
        assertFalse(
            CoreImageHeaderParserUtils.hasJpegMpf(defaultParsers, null as BufferedSource?, pool)
        )
        assertEquals(5 * 1024 * 1024, CoreImageHeaderParserUtils.MARK_READ_LIMIT)
    }

    @Test
    public fun coreImageTypePropertiesAndCoreLoggerWork() {
        assertTrue(CoreImageType.GIF.hasAlpha)
        assertFalse(CoreImageType.JPEG.hasAlpha)
        assertTrue(CoreImageType.PNG_A.hasAlpha)
        assertFalse(CoreImageType.PNG.hasAlpha)
        assertTrue(CoreImageType.WEBP.isWebp)
        assertTrue(CoreImageType.WEBP_A.isWebp)
        assertTrue(CoreImageType.ANIMATED_WEBP.isWebp)
        assertFalse(CoreImageType.AVIF.isWebp)
        assertFalse(CoreImageType.UNKNOWN.isWebp)

        val entries = mutableListOf<String>()
        try {
            CoreLogger.setBackend(
                object : CoreLogger.Backend {
                    override fun isLoggable(tag: String, level: Int): Boolean = true

                    override fun log(
                        level: Int,
                        tag: String,
                        message: String,
                        throwable: Throwable?,
                    ) {
                        entries.add("$level:$tag:$message")
                    }
                }
            )
            assertTrue(CoreLogger.isLoggable("Test", CoreLogger.DEBUG))
            CoreLogger.d("Test", "hello")
            assertEquals(listOf("${CoreLogger.DEBUG}:Test:hello"), entries)
        } finally {
            CoreLogger.resetBackend()
        }
        assertFalse(CoreLogger.isLoggable("Test", CoreLogger.DEBUG))
    }

    private fun assertBothInputs(
        data: ByteArray,
        assertion:
            (
                parser: CoreDefaultImageHeaderParser,
                bytes: ByteArray,
                source: BufferedSource,
                pool: CoreLruArrayPool,
            ) -> Unit,
    ) {
        val source = Buffer().write(data)
        assertion(CoreDefaultImageHeaderParser(), data, source, CoreLruArrayPool())
        // CoreDefaultImageHeaderParser must never consume the caller's BufferedSource.
        assertContentEquals(data, source.readByteArray())
    }

    private fun generatePngHeaderWithIhdr(colorType: Int): ByteArray {
        val result = PNG_HEADER_WITH_IHDR_CHUNK.copyOf()
        result[result.lastIndex] = colorType.toByte()
        return result
    }

    private fun webpHeader(subtype: Int, flags: Int): ByteArray =
        byteArrayOf(
            0x52,
            0x49,
            0x46,
            0x46,
            0x3c,
            0x50,
            0x00,
            0x00,
            0x57,
            0x45,
            0x42,
            0x50,
            0x56,
            0x50,
            0x38,
            subtype.toByte(),
            0x30,
            0x50,
            0x00,
            0x00,
            flags.toByte(),
            0xef.toByte(),
            0x80.toByte(),
            0x15,
        )

    private fun ftypBox(majorBrand: String, minorBrands: List<String>): ByteArray {
        val boxSize = 16 + minorBrands.size * 4
        val buf = Buffer()
        buf.writeInt(boxSize)
        buf.writeUtf8("ftyp")
        buf.writeUtf8(majorBrand)
        buf.writeInt(0)
        for (minor in minorBrands) {
            buf.writeUtf8(minor)
        }
        return buf.readByteArray()
    }

    private fun buildJpegWithExifOrientation(orientation: Int, bigEndian: Boolean): ByteArray {
        val tiff = Buffer()
        if (bigEndian) {
            tiff.writeUtf8("MM")
            tiff.writeShort(0x002A)
            tiff.writeInt(8) // IFD0 offset
            tiff.writeShort(1) // 1 tag
            tiff.writeShort(0x0112) // Orientation tag
            tiff.writeShort(3) // SHORT format
            tiff.writeInt(1) // count = 1
            tiff.writeShort(orientation)
            tiff.writeShort(0)
        } else {
            tiff.writeUtf8("II")
            tiff.writeShortLe(0x002A)
            tiff.writeIntLe(8) // IFD0 offset
            tiff.writeShortLe(1) // 1 tag
            tiff.writeShortLe(0x0112) // Orientation tag
            tiff.writeShortLe(3) // SHORT format
            tiff.writeIntLe(1) // count = 1
            tiff.writeShortLe(orientation)
            tiff.writeShortLe(0)
        }
        val tiffBytes = tiff.readByteArray()
        val exifPreamble = CoreDefaultImageHeaderParser.JPEG_EXIF_SEGMENT_PREAMBLE_BYTES
        val segmentLength = 2 + exifPreamble.size + tiffBytes.size

        return Buffer()
            .writeShort(CoreDefaultImageHeaderParser.EXIF_MAGIC_NUMBER)
            .writeByte(CoreDefaultImageHeaderParser.SEGMENT_START_ID)
            .writeByte(CoreDefaultImageHeaderParser.EXIF_SEGMENT_TYPE)
            .writeShort(segmentLength)
            .write(exifPreamble)
            .write(tiffBytes)
            .writeByte(CoreDefaultImageHeaderParser.SEGMENT_START_ID)
            .writeByte(0xD9)
            .readByteArray()
    }

    private class RecordingImageHeaderParser : CoreImageHeaderParser {
        var captured: ByteArray? = null

        override fun getType(data: ByteArray): CoreImageType {
            captured = data.copyOf()
            return CoreImageType.UNKNOWN
        }

        override fun getType(source: BufferedSource): CoreImageType {
            captured = source.readByteArray()
            return CoreImageType.UNKNOWN
        }

        override fun getOrientation(data: ByteArray, arrayPool: CoreLruArrayPool): Int {
            captured = data.copyOf()
            return CoreImageHeaderParser.UNKNOWN_ORIENTATION
        }

        override fun getOrientation(source: BufferedSource, arrayPool: CoreLruArrayPool): Int {
            captured = source.readByteArray()
            return CoreImageHeaderParser.UNKNOWN_ORIENTATION
        }

        override fun hasJpegMpf(data: ByteArray, arrayPool: CoreLruArrayPool): Boolean {
            captured = data.copyOf()
            return false
        }

        override fun hasJpegMpf(source: BufferedSource, arrayPool: CoreLruArrayPool): Boolean {
            captured = source.readByteArray()
            return false
        }
    }

    private class PartialReadSource(private val delegate: Source) : Source {
        override fun read(sink: Buffer, byteCount: Long): Long {
            val capped = maxOf(1L, byteCount / 2L)
            return delegate.read(sink, minOf(byteCount, capped))
        }

        override fun timeout(): Timeout = delegate.timeout()

        override fun close() {
            delegate.close()
        }
    }

    private companion object {
        private val PNG_HEADER_WITH_IHDR_CHUNK =
            byteArrayOf(
                0x89.toByte(),
                0x50,
                0x4e,
                0x47,
                0x0d,
                0x0a,
                0x1a,
                0x0a,
                0x00,
                0x00,
                0x00,
                0x0d,
                0x49,
                0x48,
                0x44,
                0x52,
                0x00,
                0x00,
                0x01,
                0x90.toByte(),
                0x00,
                0x00,
                0x01,
                0x2c,
                0x08,
                0x06,
            )
    }
}
