@file:OptIn(ExperimentalTestApi::class, ExperimentalGlideComposeApi::class)

package com.bumptech.glide.samples.equivalence.gallery

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.compose.GlideImage as KmpGlideImage
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage as LegacyGlideImage
import com.bumptech.glide.samples.equivalence.EquivalenceColors
import com.bumptech.glide.samples.equivalence.EquivalenceFixtures
import com.bumptech.glide.samples.equivalence.EquivalenceGlide
import com.bumptech.glide.samples.equivalence.EquivalencePixels
import com.bumptech.glide.samples.equivalence.EquivalencePixels.toPixelBuffer
import com.bumptech.glide.samples.equivalence.PixelBuffer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Side-by-side Robolectric parity tests comparing `ContentScale.Fit`, `ContentScale.Crop`, and
 * `ContentScale.Inside` rendering between `:integration:compose` and `:glide-compose`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GalleryContentScaleParityTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @AfterTest
    fun tearDown() {
        EquivalenceGlide.tearDownLegacyGlide(context)
    }

    @Test
    fun contentScale_fitCropAndInside_onLargerWideImage_renderMatchingPixels() = runComposeUiTest {
        val wideBytes = EquivalenceFixtures.createQuadrantPngBytes(WIDE_SRC_W, WIDE_SRC_H)
        verifyScaleParityForImage(wideBytes, "wide") {
            val fitBuffer = onNodeWithTag("kmp_Fit").captureToImage().toPixelBuffer()
            val cropBuffer = onNodeWithTag("kmp_Crop").captureToImage().toPixelBuffer()
            val insideBuffer = onNodeWithTag("kmp_Inside").captureToImage().toPixelBuffer()
            assertLetterboxMagentaAndCenterQuadrants(fitBuffer, "wide Fit")
            assertLetterboxMagentaAndCenterQuadrants(insideBuffer, "wide Inside")
            assertCroppedFillsEntireBox(cropBuffer, "wide Crop")
        }
    }

    @Test
    fun contentScale_fitVsInside_onSmallerImage_upscalesFitAndKeepsInsideUnscaled() =
        runComposeUiTest {
            val smallBytes = EquivalenceFixtures.createQuadrantPngBytes(SMALL_SRC_W, SMALL_SRC_H)
            verifyScaleParityForImage(smallBytes, "small") {
                val fitBuffer = onNodeWithTag("kmp_Fit").captureToImage().toPixelBuffer()
                val insideBuffer = onNodeWithTag("kmp_Inside").captureToImage().toPixelBuffer()
                EquivalencePixels.assertColorNear(
                    expectedArgb = EquivalenceColors.RED,
                    actualArgb =
                        EquivalencePixels.sampleNormalized(fitBuffer, NORM_EDGE_LEFT, NORM_Q1_Y),
                    tolerance = GALLERY_PIXEL_TOLERANCE,
                    label = "Fit upscales horizontally to edge",
                )
                EquivalencePixels.assertColorNear(
                    expectedArgb = EquivalenceColors.MAGENTA,
                    actualArgb =
                        EquivalencePixels.sampleNormalized(insideBuffer, NORM_EDGE_LEFT, NORM_HALF),
                    tolerance = GALLERY_PIXEL_TOLERANCE,
                    label = "Inside keeps left margin magenta without upscaling",
                )
            }
        }

    private fun ComposeUiTest.verifyScaleParityForImage(
        imageBytes: ByteArray,
        labelPrefix: String,
        extraAssertions: ComposeUiTest.() -> Unit,
    ) {
        EquivalenceGlide.initLegacyGlide(context)
        val core =
            EquivalenceGlide.createKmpGlideCore(
                context,
                EquivalenceGlide.createKmpHttpClient(emptyMap()),
            )
        val kmpManager = GlideRequestManager(core)
        val legacyReady = AtomicInteger(0)
        var kmpReady by mutableIntStateOf(0)
        val scales = listOf(ContentScale.Fit, ContentScale.Crop, ContentScale.Inside)

        try {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(GALLERY_DENSITY_ONE)) {
                    Column {
                        for (scale in scales) {
                            SideBySideScaleRow(
                                model = imageBytes,
                                contentScale = scale,
                                kmpManager = kmpManager,
                                onLegacyReady = { legacyReady.incrementAndGet() },
                                onKmpReady = { kmpReady++ },
                            )
                        }
                    }
                }
            }
            waitUntil(timeoutMillis = GALLERY_WAIT_TIMEOUT_MS) {
                EquivalenceGlide.drainMainLooper()
                legacyReady.get() == scales.size && kmpReady == scales.size
            }
            waitForIdle()
            for (scale in scales) {
                val name = scaleName(scale)
                assertScaleBufferParity(
                    scale = scale,
                    labelPrefix = labelPrefix,
                    legacyBuffer = onNodeWithTag("legacy_$name").captureToImage().toPixelBuffer(),
                    kmpBuffer = onNodeWithTag("kmp_$name").captureToImage().toPixelBuffer(),
                )
            }
            extraAssertions()
        } finally {
            core.shutdownAndClearDiskCache()
        }
    }

    private fun assertScaleBufferParity(
        scale: ContentScale,
        labelPrefix: String,
        legacyBuffer: PixelBuffer,
        kmpBuffer: PixelBuffer,
    ) {
        val name = scaleName(scale)
        if (scale == ContentScale.Crop) {
            // Legacy optionalCenterCrop() pre-crops on an Android Bitmap via Java's
            // `(int)(dx + 0.5f)` cast, shifting negative center offsets (e.g. -31 vs -32) and
            // bilinear seam pixels vs Compose float ContentScale.Crop.
            EquivalencePixels.assertBitmapParity(
                expected = legacyBuffer,
                actual = kmpBuffer,
                maxChannelDiff = GALLERY_PIXEL_TOLERANCE,
                minMatchingFraction = CROP_MIN_MATCH_FRACTION,
                label = "$labelPrefix $name parity",
            )
            assertCroppedFillsEntireBox(legacyBuffer, "$labelPrefix legacy $name")
            assertCroppedFillsEntireBox(kmpBuffer, "$labelPrefix kmp $name")
        } else {
            EquivalencePixels.assertBitmapParity(
                expected = legacyBuffer,
                actual = kmpBuffer,
                maxChannelDiff = GALLERY_PIXEL_TOLERANCE,
                label = "$labelPrefix $name parity",
            )
        }
    }

    @Composable
    private fun SideBySideScaleRow(
        model: ByteArray,
        contentScale: ContentScale,
        kmpManager: GlideRequestManager,
        onLegacyReady: () -> Unit,
        onKmpReady: () -> Unit,
    ) {
        val prefix = scaleName(contentScale)
        Row {
            Box(
                modifier =
                    Modifier.size(BOX_SIZE_DP.dp)
                        .background(Color.Magenta)
                        .testTag("legacy_$prefix")
            ) {
                LegacyGlideImage(
                    model = model,
                    contentDescription = "legacy $prefix",
                    contentScale = contentScale,
                    modifier = Modifier.matchParentSize(),
                ) { builder ->
                    builder.addListener(legacyOutcomeListener(onReady = onLegacyReady))
                }
            }
            Box(
                modifier =
                    Modifier.size(BOX_SIZE_DP.dp).background(Color.Magenta).testTag("kmp_$prefix")
            ) {
                KmpGlideImage(
                    model = model,
                    contentDescription = "kmp $prefix",
                    contentScale = contentScale,
                    modifier = Modifier.matchParentSize(),
                    requestManager = kmpManager,
                    onSuccess = { onKmpReady() },
                )
            }
        }
    }

    private fun assertLetterboxMagentaAndCenterQuadrants(buffer: PixelBuffer, label: String) {
        EquivalencePixels.assertColorNear(
            expectedArgb = EquivalenceColors.MAGENTA,
            actualArgb = EquivalencePixels.sampleNormalized(buffer, NORM_HALF, NORM_TOP_BAR),
            tolerance = GALLERY_PIXEL_TOLERANCE,
            label = "$label top letterbox",
        )
        EquivalencePixels.assertColorNear(
            expectedArgb = EquivalenceColors.MAGENTA,
            actualArgb = EquivalencePixels.sampleNormalized(buffer, NORM_HALF, NORM_BOTTOM_BAR),
            tolerance = GALLERY_PIXEL_TOLERANCE,
            label = "$label bottom letterbox",
        )
        EquivalencePixels.assertColorNear(
            expectedArgb = EquivalenceColors.RED,
            actualArgb = EquivalencePixels.sampleNormalized(buffer, NORM_Q1_X, NORM_MID_TOP),
            tolerance = GALLERY_PIXEL_TOLERANCE,
            label = "$label top-left quadrant",
        )
        EquivalencePixels.assertColorNear(
            expectedArgb = EquivalenceColors.YELLOW,
            actualArgb = EquivalencePixels.sampleNormalized(buffer, NORM_Q2_X, NORM_MID_BOTTOM),
            tolerance = GALLERY_PIXEL_TOLERANCE,
            label = "$label bottom-right quadrant",
        )
    }

    private fun assertCroppedFillsEntireBox(buffer: PixelBuffer, label: String) {
        EquivalencePixels.assertColorNear(
            expectedArgb = EquivalenceColors.RED,
            actualArgb = EquivalencePixels.sampleNormalized(buffer, NORM_Q1_X, NORM_TOP_BAR),
            tolerance = GALLERY_PIXEL_TOLERANCE,
            label = "$label top-left fills box without magenta",
        )
        EquivalencePixels.assertColorNear(
            expectedArgb = EquivalenceColors.YELLOW,
            actualArgb = EquivalencePixels.sampleNormalized(buffer, NORM_Q2_X, NORM_BOTTOM_BAR),
            tolerance = GALLERY_PIXEL_TOLERANCE,
            label = "$label bottom-right fills box without magenta",
        )
    }

    private fun scaleName(scale: ContentScale): String =
        when (scale) {
            ContentScale.Fit -> "Fit"
            ContentScale.Crop -> "Crop"
            ContentScale.Inside -> "Inside"
            else -> scale.toString()
        }

    private companion object {
        private const val WIDE_SRC_W = 128
        private const val WIDE_SRC_H = 64
        private const val SMALL_SRC_W = 32
        private const val SMALL_SRC_H = 16
        private const val BOX_SIZE_DP = 64
        private const val CROP_MIN_MATCH_FRACTION = 0.90
        private const val NORM_TOP_BAR = 0.10f
        private const val NORM_BOTTOM_BAR = 0.90f
        private const val NORM_MID_TOP = 0.40f
        private const val NORM_MID_BOTTOM = 0.60f
        private const val NORM_Q1_X = 0.25f
        private const val NORM_Q2_X = 0.75f
        private const val NORM_Q1_Y = 0.35f
        private const val NORM_EDGE_LEFT = 0.12f
        private const val NORM_HALF = 0.50f
    }
}
