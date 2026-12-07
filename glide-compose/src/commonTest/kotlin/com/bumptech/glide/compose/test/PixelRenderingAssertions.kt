package com.bumptech.glide.compose.test

import androidx.compose.ui.graphics.ImageBitmap
import com.bumptech.glide.core.PlatformImage
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue

internal object PixelColors {
    const val RED = 0xFFFF0000.toInt()
    const val GREEN = 0xFF00FF00.toInt()
    const val BLUE = 0xFF0000FF.toInt()
    const val YELLOW = 0xFFFFFF00.toInt()
    const val MAGENTA = 0xFFFF00FF.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()
    const val BLACK = 0xFF000000.toInt()
    const val HALF_GRAY = 0xFF7F7F7F.toInt()
    const val HALF_PURPLE = 0xFF7F007F.toInt()
    const val WARM = 0xFFFF8040.toInt()
    const val HALF_GREEN = 0xFF008000.toInt()
    const val CYAN_ACCENT = 0xFF00AAFF.toInt()
    const val EMERALD = 0xFF11AA55.toInt()
}

internal data class NormalizedSample(
    val normX: Float,
    val normY: Float,
    val expectedArgb: Int,
    val label: String,
)

internal fun createQuadrantPlatformImage(width: Int, height: Int): PlatformImage =
    TestPlatformImageFactory.createFromArgbPixels(
        width = width,
        height = height,
        argbPixels =
            IntArray(width * height) { idx ->
                val x = idx % width
                val y = idx / width
                when {
                    x < width / 2 && y < height / 2 -> PixelColors.RED
                    x >= width / 2 && y < height / 2 -> PixelColors.GREEN
                    x < width / 2 && y >= height / 2 -> PixelColors.BLUE
                    else -> PixelColors.YELLOW
                }
            },
    )

internal fun ImageBitmap.readAllPixels(): IntArray {
    val pixels = IntArray(width * height)
    readPixels(pixels)
    return pixels
}

internal fun IntArray.sampleNormalized(bitmap: ImageBitmap, normX: Float, normY: Float): Int {
    val x = (normX * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
    val y = (normY * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
    return this[y * bitmap.width + x]
}

internal fun assertNormalizedSamples(
    bitmap: ImageBitmap,
    samples: List<NormalizedSample>,
    tolerance: Int,
) {
    val pixels = bitmap.readAllPixels()
    for (sample in samples) {
        assertColorNear(
            expectedArgb = sample.expectedArgb,
            actualArgb = pixels.sampleNormalized(bitmap, sample.normX, sample.normY),
            tolerance = tolerance,
            label = sample.label,
        )
    }
}

internal fun assertColorNear(expectedArgb: Int, actualArgb: Int, tolerance: Int, label: String) {
    val expA = (expectedArgb ushr SHIFT_ALPHA) and BYTE_MASK
    val expR = (expectedArgb ushr SHIFT_RED) and BYTE_MASK
    val expG = (expectedArgb ushr SHIFT_GREEN) and BYTE_MASK
    val expB = expectedArgb and BYTE_MASK

    val actA = (actualArgb ushr SHIFT_ALPHA) and BYTE_MASK
    val actR = (actualArgb ushr SHIFT_RED) and BYTE_MASK
    val actG = (actualArgb ushr SHIFT_GREEN) and BYTE_MASK
    val actB = actualArgb and BYTE_MASK

    assertTrue(
        abs(expA - actA) <= tolerance &&
            abs(expR - actR) <= tolerance &&
            abs(expG - actG) <= tolerance &&
            abs(expB - actB) <= tolerance,
        "$label expected ARGB=($expA,$expR,$expG,$expB) within ±$tolerance, " +
            "got ($actA,$actR,$actG,$actB)",
    )
}

internal fun assertPixelsNear(expected: IntArray, actual: IntArray, tolerance: Int, label: String) {
    assertEquals(expected.size, actual.size, "$label size")
    for (index in expected.indices) {
        assertColorNear(
            expectedArgb = expected[index],
            actualArgb = actual[index],
            tolerance = tolerance,
            label = "$label pixel[$index]",
        )
    }
}

internal fun assertExifGridParity(
    reference: ImageBitmap,
    actual: ImageBitmap,
    maxDiff: Double,
    label: String,
) {
    assertEquals(reference.width, actual.width, "$label width")
    assertEquals(reference.height, actual.height, "$label height")
    val refAverages =
        computeGridRgbAverages(reference.readAllPixels(), reference.width, reference.height)
    val actAverages = computeGridRgbAverages(actual.readAllPixels(), actual.width, actual.height)
    for (i in refAverages.indices) {
        val dr = abs(refAverages[i][CH_R] - actAverages[i][CH_R])
        val dg = abs(refAverages[i][CH_G] - actAverages[i][CH_G])
        val db = abs(refAverages[i][CH_B] - actAverages[i][CH_B])
        assertTrue(
            dr <= maxDiff && dg <= maxDiff && db <= maxDiff,
            "$label grid[$i] diff (R=$dr, G=$dg, B=$db) exceeded ±$maxDiff",
        )
    }
}

private fun computeGridRgbAverages(pixels: IntArray, width: Int, height: Int): List<DoubleArray> {
    val out = mutableListOf<DoubleArray>()
    for (gy in 0 until GRID_DIVISIONS) {
        val yStart = (gy * height) / GRID_DIVISIONS
        val yEnd = ((gy + 1) * height) / GRID_DIVISIONS
        for (gx in 0 until GRID_DIVISIONS) {
            val xStart = (gx * width) / GRID_DIVISIONS
            val xEnd = ((gx + 1) * width) / GRID_DIVISIONS
            out.add(averageBoxRgb(pixels, width, xStart, xEnd, yStart, yEnd))
        }
    }
    return out
}

private fun averageBoxRgb(
    pixels: IntArray,
    stride: Int,
    xStart: Int,
    xEnd: Int,
    yStart: Int,
    yEnd: Int,
): DoubleArray {
    var sumR = 0L
    var sumG = 0L
    var sumB = 0L
    var count = 0L
    for (y in yStart until yEnd) {
        for (x in xStart until xEnd) {
            val p = pixels[y * stride + x]
            sumR += (p ushr SHIFT_RED) and BYTE_MASK
            sumG += (p ushr SHIFT_GREEN) and BYTE_MASK
            sumB += p and BYTE_MASK
            count++
        }
    }
    return doubleArrayOf(sumR.toDouble() / count, sumG.toDouble() / count, sumB.toDouble() / count)
}

private const val GRID_DIVISIONS = 4
private const val SHIFT_ALPHA = 24
private const val SHIFT_RED = 16
private const val SHIFT_GREEN = 8
private const val BYTE_MASK = 0xFF
private const val CH_R = 0
private const val CH_G = 1
private const val CH_B = 2
