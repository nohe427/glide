package com.bumptech.glide.parity

import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreImageHeaderParser
import com.bumptech.glide.core.load.CoreImageType
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.resource.bitmap.CoreDefaultImageHeaderParser
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.parity.fixtures.ParityFixtures
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest
import okio.Buffer

/**
 * Cross-platform EXIF orientation parity suite covering all 18 `exifsamples` JPEG fixtures
 * (`Landscape_0..8`, `Portrait_0..8`), `issue387_rotated_jpeg.jpg`, and `short_exif_sample.jpg`.
 *
 * Verifies both header orientation parsing and real pixel-level decoding through each platform's
 * production decoder (`AndroidBitmapDecoder`, `ImageIoResourceDecoder`, `AppleImageIoDecoder`,
 * `WasmImageDecoder`).
 */
internal class ExifOrientationParityTest : PlatformParityTestBase() {
    @Test
    fun parsesExifOrientationAcrossAllTwentyJpegFixtures() {
        val parser = CoreDefaultImageHeaderParser()
        val arrayPool = CoreLruArrayPool()

        assertEquals(TOTAL_BUNDLED_FIXTURES, ParityFixtures.TOTAL_FIXTURE_COUNT)

        for (prefix in listOf("Landscape", "Portrait")) {
            for (orientation in EXIF_MIN_TAG..EXIF_MAX_TAG) {
                val fileName = "${prefix}_$orientation.jpg"
                val bytes = ParityFixtures.loadExifSample(fileName)
                assertEquals(CoreImageType.JPEG, parser.getType(bytes), "$fileName byte array type")
                assertEquals(
                    CoreImageType.JPEG,
                    parser.getType(Buffer().write(bytes)),
                    "$fileName buffered source type",
                )
                assertEquals(
                    orientation,
                    parser.getOrientation(bytes, arrayPool),
                    "$fileName byte array EXIF orientation",
                )
                assertEquals(
                    orientation,
                    parser.getOrientation(Buffer().write(bytes), arrayPool),
                    "$fileName buffered source EXIF orientation",
                )
            }
        }

        val issue387Bytes = ParityFixtures.loadLibraryJpeg("issue387_rotated_jpeg.jpg")
        assertEquals(CoreImageType.JPEG, parser.getType(issue387Bytes))
        assertEquals(
            EXIF_ROTATE_90,
            parser.getOrientation(issue387Bytes, arrayPool),
            "issue387_rotated_jpeg.jpg byte array orientation",
        )
        assertEquals(
            EXIF_ROTATE_90,
            parser.getOrientation(Buffer().write(issue387Bytes), arrayPool),
            "issue387_rotated_jpeg.jpg source orientation",
        )

        val shortExifBytes = ParityFixtures.loadLibraryJpeg("short_exif_sample.jpg")
        assertEquals(CoreImageType.JPEG, parser.getType(shortExifBytes))
        assertEquals(
            CoreImageHeaderParser.UNKNOWN_ORIENTATION,
            parser.getOrientation(shortExifBytes, arrayPool),
            "short_exif_sample.jpg byte array orientation",
        )
        assertEquals(
            CoreImageHeaderParser.UNKNOWN_ORIENTATION,
            parser.getOrientation(Buffer().write(shortExifBytes), arrayPool),
            "short_exif_sample.jpg source orientation",
        )
    }

    @Test
    fun decodesAllLandscapeExifSamplesWithOrientedDimensionsAndPixelParity() =
        runTest(timeout = DECODE_TIMEOUT) {
            val glideCore = ParityPlatformHarness.createGlideCore()
            try {
                val reference = decodeExifSample(glideCore, "Landscape_1.jpg")
                assertEquals(LANDSCAPE_WIDTH, reference.width, "Landscape_1.jpg width")
                assertEquals(LANDSCAPE_HEIGHT, reference.height, "Landscape_1.jpg height")
                assertTrue(reference.width > reference.height, "Landscape_1.jpg must be landscape")
                assertNonBlankPixels(reference, "Landscape_1.jpg")
                assertGridDiscriminatorCatchesWrongTransforms(reference, "Landscape_1.jpg")

                val refQuadrants = computeGridRgbAverages(reference, QUADRANT_GRID, QUADRANT_GRID)
                val refFineGrid = computeGridRgbAverages(reference, FINE_GRID, FINE_GRID)

                for (orientation in EXIF_MIN_TAG..EXIF_MAX_TAG) {
                    val fileName = "Landscape_$orientation.jpg"
                    val decoded = decodeExifSample(glideCore, fileName)
                    assertEquals(LANDSCAPE_WIDTH, decoded.width, "$fileName oriented width")
                    assertEquals(LANDSCAPE_HEIGHT, decoded.height, "$fileName oriented height")
                    assertTrue(decoded.width > decoded.height, "$fileName must decode as landscape")
                    assertGridParity(
                        actual = decoded,
                        refQuadrants = refQuadrants,
                        refFineGrid = refFineGrid,
                        label = fileName,
                    )
                }
            } finally {
                ParityPlatformHarness.shutdown(glideCore)
            }
        }

    @Test
    fun decodesAllPortraitExifSamplesWithOrientedDimensionsAndPixelParity() =
        runTest(timeout = DECODE_TIMEOUT) {
            val glideCore = ParityPlatformHarness.createGlideCore()
            try {
                val reference = decodeExifSample(glideCore, "Portrait_1.jpg")
                assertEquals(PORTRAIT_WIDTH, reference.width, "Portrait_1.jpg width")
                assertEquals(PORTRAIT_HEIGHT, reference.height, "Portrait_1.jpg height")
                assertTrue(reference.height > reference.width, "Portrait_1.jpg must be portrait")
                assertNonBlankPixels(reference, "Portrait_1.jpg")
                assertGridDiscriminatorCatchesWrongTransforms(reference, "Portrait_1.jpg")

                val refQuadrants = computeGridRgbAverages(reference, QUADRANT_GRID, QUADRANT_GRID)
                val refFineGrid = computeGridRgbAverages(reference, FINE_GRID, FINE_GRID)

                for (orientation in EXIF_MIN_TAG..EXIF_MAX_TAG) {
                    val fileName = "Portrait_$orientation.jpg"
                    val decoded = decodeExifSample(glideCore, fileName)
                    assertEquals(PORTRAIT_WIDTH, decoded.width, "$fileName oriented width")
                    assertEquals(PORTRAIT_HEIGHT, decoded.height, "$fileName oriented height")
                    assertTrue(decoded.height > decoded.width, "$fileName must decode as portrait")
                    assertGridParity(
                        actual = decoded,
                        refQuadrants = refQuadrants,
                        refFineGrid = refFineGrid,
                        label = fileName,
                    )
                }
            } finally {
                ParityPlatformHarness.shutdown(glideCore)
            }
        }

    @Test
    fun decodesIssue387RotatedJpegAsPortraitAndShortExifSampleCleanly() =
        runTest(timeout = DECODE_TIMEOUT) {
            val glideCore = ParityPlatformHarness.createGlideCore()
            try {
                // issue387_rotated_jpeg.jpg is raw 4128x2322 with EXIF orientation 6 (90 deg CW).
                // Downsample to stay memory-light while strictly validating post-EXIF portrait
                // aspect ratio and non-blank pixel decoding on every target.
                val issue387Bytes = ParityFixtures.loadLibraryJpeg("issue387_rotated_jpeg.jpg")
                val issue387Config =
                    RequestConfig.Builder()
                        .option(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.AT_MOST)
                        .override(ISSUE387_TARGET_DIM, ISSUE387_TARGET_DIM)
                        .build()
                val issue387 =
                    decodeBytes(
                        glideCore = glideCore,
                        id = "library/issue387_rotated_jpeg.jpg",
                        bytes = issue387Bytes,
                        config = issue387Config,
                    )
                assertTrue(
                    issue387.height > issue387.width,
                    "issue387_rotated_jpeg.jpg must decode as portrait (${issue387.width}x" +
                        "${issue387.height})",
                )
                assertTrue(issue387.width <= ISSUE387_TARGET_DIM)
                assertTrue(issue387.height <= ISSUE387_TARGET_DIM)
                assertNonBlankPixels(issue387, "issue387_rotated_jpeg.jpg")

                val shortExifBytes = ParityFixtures.loadLibraryJpeg("short_exif_sample.jpg")
                val shortExif =
                    decodeBytes(
                        glideCore = glideCore,
                        id = "library/short_exif_sample.jpg",
                        bytes = shortExifBytes,
                        config = RequestConfig.DEFAULT,
                    )
                assertEquals(SHORT_EXIF_WIDTH, shortExif.width, "short_exif_sample.jpg width")
                assertEquals(SHORT_EXIF_HEIGHT, shortExif.height, "short_exif_sample.jpg height")
                assertNonBlankPixels(shortExif, "short_exif_sample.jpg")
            } finally {
                ParityPlatformHarness.shutdown(glideCore)
            }
        }

    private suspend fun decodeExifSample(glideCore: GlideCore, fileName: String): DecodedRgbaImage =
        decodeBytes(
            glideCore = glideCore,
            id = "exifsamples/$fileName",
            bytes = ParityFixtures.loadExifSample(fileName),
            config = RequestConfig.DEFAULT,
        )

    private suspend fun decodeBytes(
        glideCore: GlideCore,
        id: String,
        bytes: ByteArray,
        config: RequestConfig,
    ): DecodedRgbaImage {
        val request =
            ImageRequest.Builder(ParityBytePayload(id, bytes), PlatformImage::class)
                .config(config)
                .build()
        val result = glideCore.execute(request)
        val success =
            assertIs<GlideResult.Success<PlatformImage>>(
                result,
                "Expected Success decoding $id on ${ParityPlatformHarness.platform}, got $result",
            )
        return try {
            ParityPlatformHarness.extractRgbaPixels(success.value)
        } finally {
            success.release()
        }
    }

    private fun assertGridParity(
        actual: DecodedRgbaImage,
        refQuadrants: List<RgbAverage>,
        refFineGrid: List<RgbAverage>,
        label: String,
    ) {
        val actualQuadrants = computeGridRgbAverages(actual, QUADRANT_GRID, QUADRANT_GRID)
        val maxQuadrantDiff = maxChannelDiff(actualQuadrants, refQuadrants)
        assertTrue(
            maxQuadrantDiff <= MAX_CHANNEL_DIFF,
            "$label 2x2 quadrant RGB diff $maxQuadrantDiff exceeded tolerance $MAX_CHANNEL_DIFF " +
                "on ${ParityPlatformHarness.platform}",
        )

        val actualFineGrid = computeGridRgbAverages(actual, FINE_GRID, FINE_GRID)
        val maxFineDiff = maxChannelDiff(actualFineGrid, refFineGrid)
        assertTrue(
            maxFineDiff <= MAX_CHANNEL_DIFF,
            "$label 4x4 grid RGB diff $maxFineDiff exceeded tolerance $MAX_CHANNEL_DIFF " +
                "on ${ParityPlatformHarness.platform}",
        )
    }

    private fun assertGridDiscriminatorCatchesWrongTransforms(
        reference: DecodedRgbaImage,
        label: String,
    ) {
        val refGrid = computeGridRgbAverages(reference, FINE_GRID, FINE_GRID)
        val flippedH = flipHorizontal(reference)
        val flippedV = flipVertical(reference)
        val rotated180 = rotate180(reference)

        assertTrue(
            maxChannelDiff(computeGridRgbAverages(flippedH, FINE_GRID, FINE_GRID), refGrid) >
                MAX_CHANNEL_DIFF,
            "$label 4x4 grid must reject horizontal flip",
        )
        assertTrue(
            maxChannelDiff(computeGridRgbAverages(flippedV, FINE_GRID, FINE_GRID), refGrid) >
                MAX_CHANNEL_DIFF,
            "$label 4x4 grid must reject vertical flip",
        )
        assertTrue(
            maxChannelDiff(computeGridRgbAverages(rotated180, FINE_GRID, FINE_GRID), refGrid) >
                MAX_CHANNEL_DIFF,
            "$label 4x4 grid must reject 180-degree rotation",
        )
    }

    private fun assertNonBlankPixels(image: DecodedRgbaImage, label: String) {
        var minLuma = MAX_BYTE
        var maxLuma = 0
        for (pixel in image.argbPixels) {
            val r = (pixel ushr SHIFT_RED) and BYTE_MASK
            val g = (pixel ushr SHIFT_GREEN) and BYTE_MASK
            val b = pixel and BYTE_MASK
            val luma = (r + g + b) / RGB_CHANNELS
            if (luma < minLuma) minLuma = luma
            if (luma > maxLuma) maxLuma = luma
        }
        assertTrue(
            maxLuma - minLuma >= MIN_DYNAMIC_RANGE,
            "$label appears blank/uniform (luma range $minLuma..$maxLuma) on " +
                "${ParityPlatformHarness.platform}",
        )
    }

    private fun computeGridRgbAverages(
        image: DecodedRgbaImage,
        gridCols: Int,
        gridRows: Int,
    ): List<RgbAverage> {
        val cellWidth = image.width / gridCols
        val cellHeight = image.height / gridRows
        val result = ArrayList<RgbAverage>(gridCols * gridRows)
        for (row in 0 until gridRows) {
            val yStart = row * cellHeight
            val yEnd = if (row == gridRows - 1) image.height else yStart + cellHeight
            for (col in 0 until gridCols) {
                val xStart = col * cellWidth
                val xEnd = if (col == gridCols - 1) image.width else xStart + cellWidth
                var sumR = 0L
                var sumG = 0L
                var sumB = 0L
                var count = 0L
                for (y in yStart until yEnd) {
                    val rowOffset = y * image.width
                    for (x in xStart until xEnd) {
                        val pixel = image.argbPixels[rowOffset + x]
                        sumR += (pixel ushr SHIFT_RED) and BYTE_MASK
                        sumG += (pixel ushr SHIFT_GREEN) and BYTE_MASK
                        sumB += pixel and BYTE_MASK
                        count++
                    }
                }
                result.add(
                    RgbAverage(
                        r = sumR.toDouble() / count,
                        g = sumG.toDouble() / count,
                        b = sumB.toDouble() / count,
                    )
                )
            }
        }
        return result
    }

    private fun maxChannelDiff(a: List<RgbAverage>, b: List<RgbAverage>): Double {
        var maxDiff = 0.0
        for (i in a.indices) {
            val diffR = abs(a[i].r - b[i].r)
            val diffG = abs(a[i].g - b[i].g)
            val diffB = abs(a[i].b - b[i].b)
            maxDiff = maxOf(maxDiff, diffR, diffG, diffB)
        }
        return maxDiff
    }

    private fun flipHorizontal(img: DecodedRgbaImage): DecodedRgbaImage {
        val out = IntArray(img.width * img.height)
        for (y in 0 until img.height) {
            for (x in 0 until img.width) {
                out[y * img.width + (img.width - 1 - x)] = img.pixel(x, y)
            }
        }
        return DecodedRgbaImage(img.width, img.height, out)
    }

    private fun flipVertical(img: DecodedRgbaImage): DecodedRgbaImage {
        val out = IntArray(img.width * img.height)
        for (y in 0 until img.height) {
            for (x in 0 until img.width) {
                out[(img.height - 1 - y) * img.width + x] = img.pixel(x, y)
            }
        }
        return DecodedRgbaImage(img.width, img.height, out)
    }

    private fun rotate180(img: DecodedRgbaImage): DecodedRgbaImage {
        val out = IntArray(img.width * img.height)
        for (y in 0 until img.height) {
            for (x in 0 until img.width) {
                out[(img.height - 1 - y) * img.width + (img.width - 1 - x)] = img.pixel(x, y)
            }
        }
        return DecodedRgbaImage(img.width, img.height, out)
    }

    private data class RgbAverage(val r: Double, val g: Double, val b: Double)

    private companion object {
        private val DECODE_TIMEOUT = 60.seconds
        private const val TOTAL_BUNDLED_FIXTURES = 31
        private const val EXIF_MIN_TAG = 0
        private const val EXIF_MAX_TAG = 8
        private const val EXIF_ROTATE_90 = 6
        private const val LANDSCAPE_WIDTH = 320
        private const val LANDSCAPE_HEIGHT = 240
        private const val PORTRAIT_WIDTH = 240
        private const val PORTRAIT_HEIGHT = 320
        private const val ISSUE387_TARGET_DIM = 256
        private const val SHORT_EXIF_WIDTH = 280
        private const val SHORT_EXIF_HEIGHT = 140
        private const val QUADRANT_GRID = 2
        private const val FINE_GRID = 4
        private const val MAX_CHANNEL_DIFF = 12.0
        private const val MIN_DYNAMIC_RANGE = 32
        private const val SHIFT_RED = 16
        private const val SHIFT_GREEN = 8
        private const val BYTE_MASK = 0xFF
        private const val MAX_BYTE = 255
        private const val RGB_CHANNELS = 3
    }
}
