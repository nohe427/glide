package com.bumptech.glide.parity

import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy
import com.bumptech.glide.core.load.resource.bitmap.CoreSampleSizeRounding
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.parity.fixtures.ParityFixtures
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest

/**
 * Cross-platform downsampling parity suite covering all 6 [CoreDownsampleStrategy] implementations
 * (`AT_LEAST`, `AT_MOST`, `FIT_CENTER`, `CENTER_INSIDE`, `CENTER_OUTSIDE`, `NONE`) for both
 * mathematical scale-factor / rounding invariants and real decoded image dimensions through
 * [GlideCore].
 */
internal class DownsampleStrategyParityTest : PlatformParityTestBase() {
    @Test
    fun allSixStrategiesMatchExactScaleFactorAndRoundingAcrossAspectRatios() {
        for (c in SCALE_EXPECTATIONS) {
            val actualScale = c.strategy.getScaleFactor(c.sourceW, c.sourceH, c.targetW, c.targetH)
            assertTrue(
                abs(actualScale - c.expectedScale) <= FLOAT_EPSILON,
                "${c.strategy} (${c.sourceW}x${c.sourceH} -> ${c.targetW}x${c.targetH}): " +
                    "expected scale ${c.expectedScale}, got $actualScale",
            )
            assertEquals(
                c.expectedRounding,
                c.strategy.getSampleSizeRounding(c.sourceW, c.sourceH, c.targetW, c.targetH),
                "${c.strategy} rounding mismatch",
            )
        }
    }

    @Test
    fun decodesExactPowerOfTwoDownsampleAndUpscaleNoOpIdenticallyAcrossAllPlatforms() =
        runTest(timeout = DECODE_TIMEOUT) {
            val glideCore = ParityPlatformHarness.createGlideCore()
            try {
                val landscapeBytes = ParityFixtures.loadExifSample("Landscape_1.jpg")
                val portraitBytes = ParityFixtures.loadExifSample("Portrait_1.jpg")
                val rotatedBytes = ParityFixtures.loadExifSample("Landscape_6.jpg")

                verifyExactDownsampleForAllStrategies(
                    glideCore = glideCore,
                    prefix = "pow2-half",
                    bytes = landscapeBytes,
                    sourceDims = LANDSCAPE_W to LANDSCAPE_H,
                    targetDims = HALF_LANDSCAPE_W to HALF_LANDSCAPE_H,
                    expectedDownsampled = HALF_LANDSCAPE_W to HALF_LANDSCAPE_H,
                )
                verifyExactDownsampleForAllStrategies(
                    glideCore = glideCore,
                    prefix = "pow2-quarter",
                    bytes = portraitBytes,
                    sourceDims = PORTRAIT_W to PORTRAIT_H,
                    targetDims = QUARTER_PORTRAIT_W to QUARTER_PORTRAIT_H,
                    expectedDownsampled = QUARTER_PORTRAIT_W to QUARTER_PORTRAIT_H,
                )
                verifyExactDownsampleForAllStrategies(
                    glideCore = glideCore,
                    prefix = "upscale",
                    bytes = landscapeBytes,
                    sourceDims = LANDSCAPE_W to LANDSCAPE_H,
                    targetDims = UPSCALE_W to UPSCALE_H,
                    expectedDownsampled = LANDSCAPE_W to LANDSCAPE_H,
                )

                val rotatedDims =
                    decodeDimensions(
                        glideCore = glideCore,
                        id = "exif6-fitcenter-half",
                        bytes = rotatedBytes,
                        strategy = CoreDownsampleStrategy.FIT_CENTER,
                        targetW = HALF_LANDSCAPE_W,
                        targetH = HALF_LANDSCAPE_H,
                    )
                assertEquals(
                    HALF_LANDSCAPE_W to HALF_LANDSCAPE_H,
                    rotatedDims,
                    "Landscape_6.jpg EXIF-aware downsample must be 160x120",
                )
            } finally {
                ParityPlatformHarness.shutdown(glideCore)
            }
        }

    @Test
    fun decodesNonPowerOfTwoTargetsWithConsistentStrategyBoundsAcrossAllSixStrategies() =
        runTest(timeout = DECODE_TIMEOUT) {
            val glideCore = ParityPlatformHarness.createGlideCore()
            try {
                val landscapeBytes = ParityFixtures.loadExifSample("Landscape_1.jpg")
                val portraitBytes = ParityFixtures.loadExifSample("Portrait_1.jpg")
                verifyNonPow2Landscape(glideCore, landscapeBytes)
                verifyNonPow2Portrait(glideCore, portraitBytes)
            } finally {
                ParityPlatformHarness.shutdown(glideCore)
            }
        }

    @Test
    fun fitCenterNonDivisiblePrimeRatiosNeverOvershootTargetDueToFloatCeil() =
        runTest(timeout = DECODE_TIMEOUT) {
            val glideCore = ParityPlatformHarness.createGlideCore()
            try {
                for (case in primeFitCenterCases()) {
                    val pngBytes =
                        ParityTestPngEncoder.createSolidPng(
                            width = case.srcW,
                            height = case.srcH,
                            argbColor = SOLID_BLUE_ARGB,
                        )
                    val dims =
                        decodeDimensions(
                            glideCore = glideCore,
                            id = case.id,
                            bytes = pngBytes,
                            strategy = CoreDownsampleStrategy.FIT_CENTER,
                            targetW = case.targetW,
                            targetH = case.targetH,
                        )
                    assertTrue(
                        dims.first <= case.targetW && dims.second <= case.targetH,
                        "${case.id} must not overshoot target (${case.targetW}x${case.targetH}), " +
                            "got $dims on ${ParityPlatformHarness.platform}",
                    )
                    if (!ParityPlatformHarness.usesPowerOfTwoSubsampling) {
                        assertEquals(
                            case.expectedW to case.expectedH,
                            dims,
                            "${case.id} precision mismatch on ${ParityPlatformHarness.platform}",
                        )
                    }
                }
            } finally {
                ParityPlatformHarness.shutdown(glideCore)
            }
        }

    private fun primeFitCenterCases(): List<NonDivisibleFitCenterCase> =
        listOf(
            NonDivisibleFitCenterCase(
                id = "prime-149x100-to-100",
                srcW = PRIME_149,
                srcH = NON_POW2_TARGET,
                targetW = NON_POW2_TARGET,
                targetH = NON_POW2_TARGET,
                expectedW = NON_POW2_TARGET,
                expectedH = FIT_CENTER_149_HEIGHT,
            ),
            NonDivisibleFitCenterCase(
                id = "prime-149x149-to-100",
                srcW = PRIME_149,
                srcH = PRIME_149,
                targetW = NON_POW2_TARGET,
                targetH = NON_POW2_TARGET,
                expectedW = NON_POW2_TARGET,
                expectedH = NON_POW2_TARGET,
            ),
            NonDivisibleFitCenterCase(
                id = "prime-298x149-to-200x100",
                srcW = DOUBLE_PRIME_298,
                srcH = PRIME_149,
                targetW = TARGET_200,
                targetH = NON_POW2_TARGET,
                expectedW = TARGET_200,
                expectedH = NON_POW2_TARGET,
            ),
            NonDivisibleFitCenterCase(
                id = "prime-137x100-to-100",
                srcW = PRIME_137,
                srcH = NON_POW2_TARGET,
                targetW = NON_POW2_TARGET,
                targetH = NON_POW2_TARGET,
                expectedW = NON_POW2_TARGET,
                expectedH = FIT_CENTER_137_HEIGHT,
            ),
        )

    @Suppress("LongParameterList")
    private suspend fun verifyExactDownsampleForAllStrategies(
        glideCore: GlideCore,
        prefix: String,
        bytes: ByteArray,
        sourceDims: Pair<Int, Int>,
        targetDims: Pair<Int, Int>,
        expectedDownsampled: Pair<Int, Int>,
    ) {
        for (strategy in ALL_STRATEGIES) {
            val dims =
                decodeDimensions(
                    glideCore = glideCore,
                    id = "$prefix-$strategy",
                    bytes = bytes,
                    strategy = strategy,
                    targetW = targetDims.first,
                    targetH = targetDims.second,
                )
            val expected =
                if (strategy === CoreDownsampleStrategy.NONE) sourceDims else expectedDownsampled
            assertEquals(expected, dims, "$prefix ($strategy) on ${ParityPlatformHarness.platform}")
        }
    }

    private suspend fun verifyNonPow2Landscape(glideCore: GlideCore, landscapeBytes: ByteArray) {
        val atMost =
            decodeNonPow2(
                glideCore,
                "np2-land-atMost",
                landscapeBytes,
                CoreDownsampleStrategy.AT_MOST,
            )
        val atLeast =
            decodeNonPow2(
                glideCore,
                "np2-land-atLeast",
                landscapeBytes,
                CoreDownsampleStrategy.AT_LEAST,
            )
        val fitCenter =
            decodeNonPow2(
                glideCore,
                "np2-land-fitCenter",
                landscapeBytes,
                CoreDownsampleStrategy.FIT_CENTER,
            )
        val centerInside =
            decodeNonPow2(
                glideCore,
                "np2-land-centerInside",
                landscapeBytes,
                CoreDownsampleStrategy.CENTER_INSIDE,
            )
        val centerOutside =
            decodeNonPow2(
                glideCore,
                "np2-land-centerOutside",
                landscapeBytes,
                CoreDownsampleStrategy.CENTER_OUTSIDE,
            )
        val none =
            decodeNonPow2(glideCore, "np2-land-none", landscapeBytes, CoreDownsampleStrategy.NONE)

        assertEquals(LANDSCAPE_W to LANDSCAPE_H, none)
        assertEquals(fitCenter, centerInside, "CENTER_INSIDE must equal FIT_CENTER downscaling")
        assertEquals(QUARTER_LANDSCAPE_W to QUARTER_LANDSCAPE_H, atMost)
        assertEquals(HALF_LANDSCAPE_W to HALF_LANDSCAPE_H, atLeast)
        assertTrue(atMost.first <= NON_POW2_TARGET && atMost.second <= NON_POW2_TARGET)
        assertTrue(atLeast.first >= NON_POW2_TARGET && atLeast.second >= NON_POW2_TARGET)
        assertTrue(
            centerOutside.first >= fitCenter.first && centerOutside.second >= fitCenter.second,
            "CENTER_OUTSIDE ($centerOutside) must be >= FIT_CENTER ($fitCenter)",
        )
        for (dims in listOf(atMost, atLeast, fitCenter, centerInside, centerOutside)) {
            assertTrue(dims.first > dims.second, "Landscape aspect preserved: $dims")
        }
        if (ParityPlatformHarness.usesPowerOfTwoSubsampling) {
            assertEquals(HALF_LANDSCAPE_W to HALF_LANDSCAPE_H, fitCenter)
            assertEquals(HALF_LANDSCAPE_W to HALF_LANDSCAPE_H, centerOutside)
        } else {
            assertEquals(NON_POW2_TARGET to FIT_CENTER_EXACT_H, fitCenter)
            assertEquals(CENTER_OUTSIDE_EXACT_W to NON_POW2_TARGET, centerOutside)
        }
    }

    private suspend fun verifyNonPow2Portrait(glideCore: GlideCore, portraitBytes: ByteArray) {
        val portraitAtMost =
            decodeNonPow2(
                glideCore,
                "np2-port-atMost",
                portraitBytes,
                CoreDownsampleStrategy.AT_MOST,
            )
        val portraitAtLeast =
            decodeNonPow2(
                glideCore,
                "np2-port-atLeast",
                portraitBytes,
                CoreDownsampleStrategy.AT_LEAST,
            )
        val portraitFitCenter =
            decodeNonPow2(
                glideCore,
                "np2-port-fitCenter",
                portraitBytes,
                CoreDownsampleStrategy.FIT_CENTER,
            )
        val portraitCenterOutside =
            decodeNonPow2(
                glideCore,
                "np2-port-centerOutside",
                portraitBytes,
                CoreDownsampleStrategy.CENTER_OUTSIDE,
            )
        assertEquals(QUARTER_PORTRAIT_W to QUARTER_PORTRAIT_H, portraitAtMost)
        assertEquals(HALF_PORTRAIT_W to HALF_PORTRAIT_H, portraitAtLeast)
        if (!ParityPlatformHarness.usesPowerOfTwoSubsampling) {
            assertEquals(FIT_CENTER_EXACT_H to NON_POW2_TARGET, portraitFitCenter)
            assertEquals(NON_POW2_TARGET to CENTER_OUTSIDE_EXACT_W, portraitCenterOutside)
        }
    }

    private suspend fun decodeNonPow2(
        glideCore: GlideCore,
        id: String,
        bytes: ByteArray,
        strategy: CoreDownsampleStrategy,
    ): Pair<Int, Int> =
        decodeDimensions(
            glideCore = glideCore,
            id = id,
            bytes = bytes,
            strategy = strategy,
            targetW = NON_POW2_TARGET,
            targetH = NON_POW2_TARGET,
        )

    @Suppress("LongParameterList")
    private suspend fun decodeDimensions(
        glideCore: GlideCore,
        id: String,
        bytes: ByteArray,
        strategy: CoreDownsampleStrategy,
        targetW: Int,
        targetH: Int,
    ): Pair<Int, Int> {
        val config =
            RequestConfig.Builder()
                .option(CoreDownsampleStrategy.OPTION, strategy)
                .override(targetW, targetH)
                .build()
        val request =
            ImageRequest.Builder(ParityBytePayload(id, bytes), PlatformImage::class)
                .config(config)
                .build()
        val result = glideCore.execute(request)
        val success =
            assertIs<GlideResult.Success<PlatformImage>>(
                result,
                "Expected Success decoding $id ($strategy) on ${ParityPlatformHarness.platform}",
            )
        return try {
            success.value.width to success.value.height
        } finally {
            success.release()
        }
    }

    private data class NonDivisibleFitCenterCase(
        val id: String,
        val srcW: Int,
        val srcH: Int,
        val targetW: Int,
        val targetH: Int,
        val expectedW: Int,
        val expectedH: Int,
    )

    private data class ScaleExpectation(
        val strategy: CoreDownsampleStrategy,
        val sourceW: Int,
        val sourceH: Int,
        val targetW: Int,
        val targetH: Int,
        val expectedScale: Float,
        val expectedRounding: CoreSampleSizeRounding,
    )

    private companion object {
        private val DECODE_TIMEOUT = 60.seconds
        private const val FLOAT_EPSILON = 1e-5f
        private const val LANDSCAPE_W = 320
        private const val LANDSCAPE_H = 240
        private const val HALF_LANDSCAPE_W = 160
        private const val HALF_LANDSCAPE_H = 120
        private const val QUARTER_LANDSCAPE_W = 80
        private const val QUARTER_LANDSCAPE_H = 60
        private const val PORTRAIT_W = 240
        private const val PORTRAIT_H = 320
        private const val HALF_PORTRAIT_W = 120
        private const val HALF_PORTRAIT_H = 160
        private const val QUARTER_PORTRAIT_W = 60
        private const val QUARTER_PORTRAIT_H = 80
        private const val UPSCALE_W = 640
        private const val UPSCALE_H = 480
        private const val NON_POW2_TARGET = 100
        private const val FIT_CENTER_EXACT_H = 75
        private const val CENTER_OUTSIDE_EXACT_W = 133
        private const val PRIME_149 = 149
        private const val DOUBLE_PRIME_298 = 298
        private const val TARGET_200 = 200
        private const val FIT_CENTER_149_HEIGHT = 67
        private const val PRIME_137 = 137
        private const val FIT_CENTER_137_HEIGHT = 73
        private const val SOLID_BLUE_ARGB = 0xFF1E88E5.toInt()
        private val ALL_STRATEGIES =
            listOf(
                CoreDownsampleStrategy.AT_LEAST,
                CoreDownsampleStrategy.AT_MOST,
                CoreDownsampleStrategy.FIT_CENTER,
                CoreDownsampleStrategy.CENTER_INSIDE,
                CoreDownsampleStrategy.CENTER_OUTSIDE,
                CoreDownsampleStrategy.NONE,
            )
        private val SCALE_EXPECTATIONS =
            listOf(
                ScaleExpectation(
                    CoreDownsampleStrategy.AT_LEAST,
                    320,
                    240,
                    160,
                    120,
                    0.5f,
                    CoreSampleSizeRounding.QUALITY,
                ),
                ScaleExpectation(
                    CoreDownsampleStrategy.AT_MOST,
                    320,
                    240,
                    160,
                    120,
                    0.5f,
                    CoreSampleSizeRounding.MEMORY,
                ),
                ScaleExpectation(
                    CoreDownsampleStrategy.FIT_CENTER,
                    320,
                    240,
                    160,
                    120,
                    0.5f,
                    CoreSampleSizeRounding.QUALITY,
                ),
                ScaleExpectation(
                    CoreDownsampleStrategy.CENTER_INSIDE,
                    320,
                    240,
                    160,
                    120,
                    0.5f,
                    CoreSampleSizeRounding.QUALITY,
                ),
                ScaleExpectation(
                    CoreDownsampleStrategy.CENTER_OUTSIDE,
                    320,
                    240,
                    160,
                    120,
                    0.5f,
                    CoreSampleSizeRounding.QUALITY,
                ),
                ScaleExpectation(
                    CoreDownsampleStrategy.NONE,
                    320,
                    240,
                    160,
                    120,
                    1.0f,
                    CoreSampleSizeRounding.QUALITY,
                ),
                ScaleExpectation(
                    CoreDownsampleStrategy.AT_LEAST,
                    320,
                    240,
                    100,
                    100,
                    0.5f,
                    CoreSampleSizeRounding.QUALITY,
                ),
                ScaleExpectation(
                    CoreDownsampleStrategy.AT_MOST,
                    320,
                    240,
                    100,
                    100,
                    0.25f,
                    CoreSampleSizeRounding.MEMORY,
                ),
                ScaleExpectation(
                    CoreDownsampleStrategy.FIT_CENTER,
                    320,
                    240,
                    100,
                    100,
                    100f / 320f,
                    CoreSampleSizeRounding.QUALITY,
                ),
                ScaleExpectation(
                    CoreDownsampleStrategy.CENTER_INSIDE,
                    320,
                    240,
                    100,
                    100,
                    100f / 320f,
                    CoreSampleSizeRounding.QUALITY,
                ),
                ScaleExpectation(
                    CoreDownsampleStrategy.CENTER_OUTSIDE,
                    320,
                    240,
                    100,
                    100,
                    100f / 240f,
                    CoreSampleSizeRounding.QUALITY,
                ),
                ScaleExpectation(
                    CoreDownsampleStrategy.AT_LEAST,
                    240,
                    320,
                    150,
                    90,
                    1.0f,
                    CoreSampleSizeRounding.QUALITY,
                ),
                ScaleExpectation(
                    CoreDownsampleStrategy.AT_MOST,
                    240,
                    320,
                    150,
                    90,
                    0.25f,
                    CoreSampleSizeRounding.MEMORY,
                ),
                ScaleExpectation(
                    CoreDownsampleStrategy.FIT_CENTER,
                    240,
                    320,
                    150,
                    90,
                    90f / 320f,
                    CoreSampleSizeRounding.QUALITY,
                ),
                ScaleExpectation(
                    CoreDownsampleStrategy.CENTER_OUTSIDE,
                    240,
                    320,
                    150,
                    90,
                    150f / 240f,
                    CoreSampleSizeRounding.QUALITY,
                ),
                ScaleExpectation(
                    CoreDownsampleStrategy.AT_LEAST,
                    200,
                    200,
                    75,
                    150,
                    1.0f,
                    CoreSampleSizeRounding.QUALITY,
                ),
                ScaleExpectation(
                    CoreDownsampleStrategy.AT_MOST,
                    200,
                    200,
                    75,
                    150,
                    0.25f,
                    CoreSampleSizeRounding.MEMORY,
                ),
                ScaleExpectation(
                    CoreDownsampleStrategy.FIT_CENTER,
                    200,
                    200,
                    75,
                    150,
                    75f / 200f,
                    CoreSampleSizeRounding.QUALITY,
                ),
                ScaleExpectation(
                    CoreDownsampleStrategy.CENTER_OUTSIDE,
                    200,
                    200,
                    75,
                    150,
                    150f / 200f,
                    CoreSampleSizeRounding.QUALITY,
                ),
                ScaleExpectation(
                    CoreDownsampleStrategy.AT_LEAST,
                    200,
                    200,
                    400,
                    600,
                    1.0f,
                    CoreSampleSizeRounding.QUALITY,
                ),
                ScaleExpectation(
                    CoreDownsampleStrategy.AT_MOST,
                    200,
                    200,
                    400,
                    600,
                    1.0f,
                    CoreSampleSizeRounding.MEMORY,
                ),
                ScaleExpectation(
                    CoreDownsampleStrategy.CENTER_INSIDE,
                    200,
                    200,
                    400,
                    600,
                    1.0f,
                    CoreSampleSizeRounding.QUALITY,
                ),
                ScaleExpectation(
                    CoreDownsampleStrategy.FIT_CENTER,
                    200,
                    200,
                    400,
                    600,
                    2.0f,
                    CoreSampleSizeRounding.QUALITY,
                ),
                ScaleExpectation(
                    CoreDownsampleStrategy.CENTER_OUTSIDE,
                    200,
                    200,
                    400,
                    600,
                    3.0f,
                    CoreSampleSizeRounding.QUALITY,
                ),
                ScaleExpectation(
                    CoreDownsampleStrategy.NONE,
                    200,
                    200,
                    400,
                    600,
                    1.0f,
                    CoreSampleSizeRounding.QUALITY,
                ),
            )
    }
}
