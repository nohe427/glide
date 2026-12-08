@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.parity

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.AnimatedImagePainter
import com.bumptech.glide.compose.CoreGifFrameSource
import com.bumptech.glide.compose.GlideImage
import com.bumptech.glide.compose.GlideLifecycleState
import com.bumptech.glide.compose.GlideLifecycleStatus
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.parity.fixtures.ParityFixtures
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * End-to-end `:glide-core` + `:glide-compose` cross-platform rendering parity tests verifying that
 * real EXIF JPEGs and GIFs from [ParityFixtures] render accurately through `GlideImage` and
 * `AnimatedImagePainter` on JVM Skiko, Android Robolectric, iOS Simulator, and WasmJs Chromium.
 */
internal class ComposeRenderingParityTest : PlatformParityTestBase() {
    @Test
    fun exifFixturesRenderUprightWithGridParityThroughGlideImage() = runComposeUiTest {
        val glideCore = ParityPlatformHarness.createGlideCore()
        val requestManager = GlideRequestManager(glideCore)
        var loaded = 0
        try {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(DENSITY_ONE)) {
                    ExifParityLayout(requestManager) { loaded++ }
                }
            }
            awaitParityCondition { loaded == EXIF_SAMPLE_COUNT }
            waitForIdle()
            verifyExifRenderedGridParity()
        } finally {
            ParityPlatformHarness.shutdown(glideCore)
        }
    }

    @Test
    fun shortExifJpegPixelsRenderedThroughGlideImageMatchCoreDecodedPixels() = runComposeUiTest {
        val glideCore = ParityPlatformHarness.createGlideCore()
        val requestManager = GlideRequestManager(glideCore)
        val payload =
            ParityBytePayload(
                id = "library/short_exif_sample.jpg",
                bytes = ParityFixtures.loadLibraryJpeg("short_exif_sample.jpg"),
            )
        var loaded = false
        try {
            val rawDecoded = decodeRawImage(glideCore, payload)
            assertEquals(SHORT_EXIF_W, rawDecoded.width)
            assertEquals(SHORT_EXIF_H, rawDecoded.height)

            setContent {
                CompositionLocalProvider(LocalDensity provides Density(DENSITY_ONE)) {
                    GlideImage(
                        model = payload,
                        contentDescription = null,
                        requestManager = requestManager,
                        contentScale = ContentScale.FillBounds,
                        onSuccess = { loaded = true },
                        modifier =
                            Modifier.size(SHORT_EXIF_W.dp, SHORT_EXIF_H.dp).testTag(TAG_SHORT_EXIF),
                    )
                }
            }
            awaitParityCondition { loaded }
            waitForIdle()

            val rendered = onNodeWithTag(TAG_SHORT_EXIF).captureParityNodeToImage()
            assertRenderedPixelsMatchCoreDecoded(rendered, rawDecoded, "short_exif_sample.jpg")
        } finally {
            ParityPlatformHarness.shutdown(glideCore)
        }
    }

    @Test
    fun gifFixturesRenderAndAnimateEndToEndThroughGlideImage() = runComposeUiTest {
        mainClock.autoAdvance = false
        val glideCore = ParityPlatformHarness.createGlideCore()
        val requestManager = GlideRequestManager(glideCore)
        val bgPayload =
            ParityBytePayload(
                id = "compose-gif/transparent_disposal_background.gif",
                bytes = ParityFixtures.loadGif("transparent_disposal_background.gif"),
            )
        val rowPayload =
            ParityBytePayload(
                id = "compose-gif/white_black_row.gif",
                bytes = ParityFixtures.loadGif("white_black_row.gif"),
            )
        var rowLoaded = false
        var showBgGif by mutableStateOf(false)
        var bgLoaded = false
        try {
            setContent {
                GlideImageGifLayout(
                    requestManager = requestManager,
                    rowPayload = rowPayload,
                    bgPayload = bgPayload,
                    showBgGif = showBgGif,
                    onRowSuccess = { rowLoaded = true },
                    onBgSuccess = { bgLoaded = true },
                )
            }

            awaitParityConditionWithManualClock { rowLoaded }
            mainClock.advanceTimeByFrame()
            waitForIdle()
            verifyWhiteBlackRowStripes(TAG_GLIDE_IMAGE_GIF_ROW)

            showBgGif = true
            awaitParityConditionWithManualClock { bgLoaded }
            mainClock.advanceTimeByFrame()
            waitForIdle()
            verifyGlideImageGifFrameTransition()
        } finally {
            ParityPlatformHarness.shutdown(glideCore)
        }
    }

    private suspend fun ComposeUiTest.verifyGlideImageGifFrameTransition() {
        val frame0 = capturePixels(TAG_GLIDE_IMAGE_GIF_BG)
        assertTrue(
            frame0.any { matchesColorNear(it, COLOR_MAGENTA) },
            "GlideImage animated GIF frame 0 must preserve transparent backdrop",
        )

        var frame1 = frame0
        for (step in 1..MAX_GIF_SUB_STEPS) {
            advanceParityGifAnimation(GIF_SUB_STEP_MS)
            val probe = capturePixels(TAG_GLIDE_IMAGE_GIF_BG)
            if (!frame0.contentEquals(probe)) {
                frame1 = probe
                break
            }
        }
        val f0Tl = frame0[0].toUInt().toString(HEX_RADIX)
        val f0Tr = frame0[GIF_BOX_DP - 1].toUInt().toString(HEX_RADIX)
        val f1Tl = frame1[0].toUInt().toString(HEX_RADIX)
        val f1Tr = frame1[GIF_BOX_DP - 1].toUInt().toString(HEX_RADIX)
        assertFalse(
            frame0.contentEquals(frame1),
            "GlideImage animated GIF frame 0 vs frame 1 pixels must differ on " +
                "${ParityPlatformHarness.platform} (f0=[$f0Tl,$f0Tr], f1=[$f1Tl,$f1Tr])",
        )
    }

    @Composable
    @Suppress("LongParameterList")
    private fun GlideImageGifLayout(
        requestManager: GlideRequestManager,
        rowPayload: ParityBytePayload,
        bgPayload: ParityBytePayload,
        showBgGif: Boolean,
        onRowSuccess: () -> Unit,
        onBgSuccess: () -> Unit,
    ) {
        CompositionLocalProvider(LocalDensity provides Density(DENSITY_ONE)) {
            Column {
                GlideImage(
                    model = rowPayload,
                    contentDescription = null,
                    requestManager = requestManager,
                    contentScale = ContentScale.FillBounds,
                    onSuccess = { onRowSuccess() },
                    modifier =
                        Modifier.size(ROW_GIF_NATIVE_W_DP.dp, ROW_GIF_H_DP.dp)
                            .testTag(TAG_GLIDE_IMAGE_GIF_ROW),
                )
                if (showBgGif) {
                    Box(
                        modifier =
                            Modifier.size(GIF_BOX_DP.dp)
                                .background(Color.Magenta)
                                .testTag(TAG_GLIDE_IMAGE_GIF_BG)
                    ) {
                        GlideImage(
                            model = bgPayload,
                            contentDescription = null,
                            requestManager = requestManager,
                            contentScale = ContentScale.FillBounds,
                            onSuccess = { onBgSuccess() },
                            modifier = Modifier.matchParentSize(),
                        )
                    }
                }
            }
        }
    }

    @Test
    fun animatedAndStaticGifParityFixturesRenderAndStepThroughAnimatedImagePainter() =
        runComposeUiTest {
            mainClock.autoAdvance = false
            val bgSource =
                assertNotNull(
                    CoreGifFrameSource.fromBytes(
                        ParityFixtures.loadGif("transparent_disposal_background.gif")
                    )
                )
            val rowSource =
                assertNotNull(
                    CoreGifFrameSource.fromBytes(ParityFixtures.loadGif("white_black_row.gif"))
                )
            val lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED)
            lateinit var bgPainter: AnimatedImagePainter

            setContent {
                CompositionLocalProvider(LocalDensity provides Density(DENSITY_ONE)) {
                    GifParityShowcase(bgSource, rowSource, lifecycleState) { bgPainter = it }
                }
            }

            mainClock.advanceTimeByFrame()
            waitForIdle()
            verifyWhiteBlackRowStripes(TAG_GIF_ROW)
            verifyDisposalBackgroundAnimation(bgPainter, lifecycleState)
        }

    @Composable
    private fun ExifParityLayout(requestManager: GlideRequestManager, onLoaded: () -> Unit) {
        Column {
            Row {
                ParitySampleGlideImage(
                    TAG_L1,
                    "Landscape_1.jpg",
                    EXIF_LONG_DP.dp,
                    EXIF_SHORT_DP.dp,
                    requestManager,
                    onLoaded,
                )
                ParitySampleGlideImage(
                    TAG_L6,
                    "Landscape_6.jpg",
                    EXIF_LONG_DP.dp,
                    EXIF_SHORT_DP.dp,
                    requestManager,
                    onLoaded,
                )
            }
            Row {
                ParitySampleGlideImage(
                    TAG_P1,
                    "Portrait_1.jpg",
                    EXIF_SHORT_DP.dp,
                    EXIF_LONG_DP.dp,
                    requestManager,
                    onLoaded,
                )
                ParitySampleGlideImage(
                    TAG_P6,
                    "Portrait_6.jpg",
                    EXIF_SHORT_DP.dp,
                    EXIF_LONG_DP.dp,
                    requestManager,
                    onLoaded,
                )
                ParitySampleGlideImage(
                    TAG_P8,
                    "Portrait_8.jpg",
                    EXIF_SHORT_DP.dp,
                    EXIF_LONG_DP.dp,
                    requestManager,
                    onLoaded,
                )
            }
        }
    }

    @Composable
    private fun ParitySampleGlideImage(
        tag: String,
        fileName: String,
        width: Dp,
        height: Dp,
        requestManager: GlideRequestManager,
        onLoaded: () -> Unit,
    ) {
        val payload =
            remember(fileName) {
                ParityBytePayload(
                    id = "exifsamples/$fileName",
                    bytes = ParityFixtures.loadExifSample(fileName),
                )
            }
        GlideImage(
            model = payload,
            contentDescription = null,
            requestManager = requestManager,
            contentScale = ContentScale.FillBounds,
            onSuccess = { onLoaded() },
            modifier = Modifier.size(width, height).testTag(tag),
        )
    }

    @Composable
    private fun GifParityShowcase(
        bgSource: CoreGifFrameSource,
        rowSource: CoreGifFrameSource,
        lifecycleState: GlideLifecycleState,
        onBgPainter: (AnimatedImagePainter) -> Unit,
    ) {
        val animScope = rememberCoroutineScope()
        val bgPainter =
            remember(bgSource, lifecycleState) {
                AnimatedImagePainter(
                    frameSource = bgSource,
                    scope = animScope,
                    lifecycleState = lifecycleState,
                    filterQuality = FilterQuality.None,
                )
            }
        onBgPainter(bgPainter)
        val rowPainter =
            remember(rowSource) {
                AnimatedImagePainter(
                    frameSource = rowSource,
                    scope = animScope,
                    lifecycleState = lifecycleState,
                    filterQuality = FilterQuality.None,
                )
            }
        Column {
            Box(
                modifier =
                    Modifier.size(GIF_BOX_DP.dp).background(Color.Magenta).testTag(TAG_GIF_BG)
            ) {
                Image(
                    painter = bgPainter,
                    contentDescription = null,
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.matchParentSize(),
                )
            }
            Image(
                painter = rowPainter,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.size(ROW_GIF_W_DP.dp, ROW_GIF_H_DP.dp).testTag(TAG_GIF_ROW),
            )
        }
    }

    private suspend fun decodeRawImage(
        glideCore: GlideCore,
        payload: ParityBytePayload,
    ): DecodedRgbaImage {
        val request = ImageRequest.Builder(payload, PlatformImage::class).build()
        val result = glideCore.execute(request)
        val success = assertIs<GlideResult.Success<PlatformImage>>(result)
        return try {
            ParityPlatformHarness.extractRgbaPixels(success.value)
        } finally {
            success.release()
        }
    }

    private fun ComposeUiTest.verifyExifRenderedGridParity() {
        val l1 = onNodeWithTag(TAG_L1).captureParityNodeToImage()
        val l6 = onNodeWithTag(TAG_L6).captureParityNodeToImage()
        val p1 = onNodeWithTag(TAG_P1).captureParityNodeToImage()
        val p6 = onNodeWithTag(TAG_P6).captureParityNodeToImage()
        val p8 = onNodeWithTag(TAG_P8).captureParityNodeToImage()

        assertTrue(l6.width > l6.height, "Landscape_6 rendered aspect ratio must be landscape")
        assertTrue(p6.height > p6.width, "Portrait_6 rendered aspect ratio must be portrait")
        assertTrue(p8.height > p8.width, "Portrait_8 rendered aspect ratio must be portrait")

        assertGridParity(l1, l6, "Landscape_6.jpg vs Landscape_1.jpg")
        assertGridParity(p1, p6, "Portrait_6.jpg vs Portrait_1.jpg")
        assertGridParity(p1, p8, "Portrait_8.jpg vs Portrait_1.jpg")
    }

    private fun assertRenderedPixelsMatchCoreDecoded(
        rendered: ImageBitmap,
        rawDecoded: DecodedRgbaImage,
        label: String,
    ) {
        assertEquals(rawDecoded.width, rendered.width, "$label rendered width")
        assertEquals(rawDecoded.height, rendered.height, "$label rendered height")
        val renderedPixels = IntArray(rendered.width * rendered.height)
        rendered.readPixels(renderedPixels)

        var maxChannelDiff = 0
        for (i in renderedPixels.indices) {
            val exp = rawDecoded.argbPixels[i]
            val act = renderedPixels[i]
            val dr =
                abs(((exp ushr SHIFT_RED) and BYTE_MASK) - ((act ushr SHIFT_RED) and BYTE_MASK))
            val dg =
                abs(((exp ushr SHIFT_GREEN) and BYTE_MASK) - ((act ushr SHIFT_GREEN) and BYTE_MASK))
            val db = abs((exp and BYTE_MASK) - (act and BYTE_MASK))
            maxChannelDiff = maxOf(maxChannelDiff, dr, dg, db)
        }
        assertTrue(
            maxChannelDiff <= CORE_TO_COMPOSE_CHROMA_TOLERANCE,
            "$label Compose vs core max channel diff $maxChannelDiff exceeded " +
                "±$CORE_TO_COMPOSE_CHROMA_TOLERANCE on ${ParityPlatformHarness.platform}",
        )
    }

    private fun ComposeUiTest.verifyWhiteBlackRowStripes(tag: String) {
        val rowImg = onNodeWithTag(tag).captureParityNodeToImage()
        val pixels = IntArray(rowImg.width * rowImg.height)
        rowImg.readPixels(pixels)
        val midY = rowImg.height / 2
        val expected = listOf(COLOR_WHITE, COLOR_BLACK, COLOR_WHITE, COLOR_BLACK)
        expected.forEachIndexed { idx, color ->
            val x =
                if (rowImg.width == ROW_GIF_NATIVE_W_DP) {
                    idx
                } else {
                    rowImg.width * (idx * 2 + 1) / ROW_COL_STEPS
                }
            assertRgbNear(color, pixels[midY * rowImg.width + x], "white_black_row col $idx")
        }
    }

    private fun ComposeUiTest.verifyDisposalBackgroundAnimation(
        painter: AnimatedImagePainter,
        lifecycleState: GlideLifecycleState,
    ) {
        assertEquals(0, painter.currentFrameIndex)
        val frame0 = capturePixels(TAG_GIF_BG)
        assertTrue(frame0.any { matchesColorNear(it, COLOR_MAGENTA) }, "Frame 0 reveals backdrop")

        mainClock.advanceTimeBy(GIF_STEP_ADVANCE_MS)
        waitForIdle()
        assertEquals(1, painter.currentFrameIndex)
        val frame1 = capturePixels(TAG_GIF_BG)
        assertFalse(frame0.contentEquals(frame1), "GIF frame 0 vs frame 1 pixels must differ")

        lifecycleState.stop()
        waitForIdle()
        mainClock.advanceTimeBy(GIF_FROZEN_ADVANCE_MS)
        waitForIdle()
        assertEquals(1, painter.currentFrameIndex)
        assertContentEquals(frame1, capturePixels(TAG_GIF_BG), "STOPPED freezes frame 1")
    }

    private fun ComposeUiTest.capturePixels(tag: String): IntArray {
        val img = onNodeWithTag(tag).captureParityNodeToImage()
        return IntArray(img.width * img.height).also { img.readPixels(it) }
    }

    private fun assertGridParity(ref: ImageBitmap, act: ImageBitmap, label: String) {
        assertEquals(ref.width, act.width, "$label width")
        assertEquals(ref.height, act.height, "$label height")
        val refPx = IntArray(ref.width * ref.height).also { ref.readPixels(it) }
        val actPx = IntArray(act.width * act.height).also { act.readPixels(it) }
        val refGrid = computeGridRgbAverages(refPx, ref.width, ref.height)
        val actGrid = computeGridRgbAverages(actPx, act.width, act.height)
        for (i in refGrid.indices) {
            val dr = abs(refGrid[i][CH_R] - actGrid[i][CH_R])
            val dg = abs(refGrid[i][CH_G] - actGrid[i][CH_G])
            val db = abs(refGrid[i][CH_B] - actGrid[i][CH_B])
            assertTrue(
                dr <= EXIF_GRID_TOLERANCE && dg <= EXIF_GRID_TOLERANCE && db <= EXIF_GRID_TOLERANCE,
                "$label grid[$i] diff (R=$dr, G=$dg, B=$db) exceeded ±$EXIF_GRID_TOLERANCE",
            )
        }
    }

    private fun computeGridRgbAverages(
        pixels: IntArray,
        width: Int,
        height: Int,
    ): List<DoubleArray> {
        val out = mutableListOf<DoubleArray>()
        for (gy in 0 until GRID_DIVISIONS) {
            val y0 = (gy * height) / GRID_DIVISIONS
            val y1 = ((gy + 1) * height) / GRID_DIVISIONS
            for (gx in 0 until GRID_DIVISIONS) {
                val x0 = (gx * width) / GRID_DIVISIONS
                val x1 = ((gx + 1) * width) / GRID_DIVISIONS
                out.add(averageRegion(pixels, width, x0, x1, y0, y1))
            }
        }
        return out
    }

    private fun averageRegion(
        pixels: IntArray,
        stride: Int,
        x0: Int,
        x1: Int,
        y0: Int,
        y1: Int,
    ): DoubleArray {
        var sr = 0L
        var sg = 0L
        var sb = 0L
        var n = 0L
        for (y in y0 until y1) {
            for (x in x0 until x1) {
                val p = pixels[y * stride + x]
                sr += (p ushr SHIFT_RED) and BYTE_MASK
                sg += (p ushr SHIFT_GREEN) and BYTE_MASK
                sb += p and BYTE_MASK
                n++
            }
        }
        return doubleArrayOf(sr.toDouble() / n, sg.toDouble() / n, sb.toDouble() / n)
    }

    private fun assertRgbNear(expected: Int, actual: Int, label: String) {
        assertTrue(
            matchesColorNear(actual, expected),
            "$label mismatch on ${ParityPlatformHarness.platform}: expected=" +
                "0x${expected.toUInt().toString(HEX_RADIX)} actual=" +
                "0x${actual.toUInt().toString(HEX_RADIX)}",
        )
    }

    private fun matchesColorNear(actual: Int, expected: Int): Boolean {
        val dr =
            abs(((expected ushr SHIFT_RED) and BYTE_MASK) - ((actual ushr SHIFT_RED) and BYTE_MASK))
        val dg =
            abs(
                ((expected ushr SHIFT_GREEN) and BYTE_MASK) -
                    ((actual ushr SHIFT_GREEN) and BYTE_MASK)
            )
        val db = abs((expected and BYTE_MASK) - (actual and BYTE_MASK))
        return dr <= ALPHA_AA_TOLERANCE && dg <= ALPHA_AA_TOLERANCE && db <= ALPHA_AA_TOLERANCE
    }

    private companion object {
        private const val DENSITY_ONE = 1f
        private const val EXIF_LONG_DP = 128
        private const val EXIF_SHORT_DP = 96
        private const val EXIF_SAMPLE_COUNT = 5
        private const val SHORT_EXIF_W = 280
        private const val SHORT_EXIF_H = 140
        private const val GIF_BOX_DP = 32
        private const val ROW_GIF_NATIVE_W_DP = 8
        private const val ROW_GIF_W_DP = 64
        private const val ROW_GIF_H_DP = 8
        private const val ROW_COL_STEPS = 16
        private const val GIF_STEP_ADVANCE_MS = 112L
        private const val GIF_SUB_STEP_MS = 40L
        private const val MAX_GIF_SUB_STEPS = 4
        private const val GIF_FROZEN_ADVANCE_MS = 500L

        private const val ALPHA_AA_TOLERANCE = 1
        private const val CORE_TO_COMPOSE_CHROMA_TOLERANCE = 4
        private const val EXIF_GRID_TOLERANCE = 12.0
        private const val GRID_DIVISIONS = 4

        private const val COLOR_WHITE = 0xFFFFFFFF.toInt()
        private const val COLOR_BLACK = 0xFF000000.toInt()
        private const val COLOR_MAGENTA = 0xFFFF00FF.toInt()

        private const val TAG_L1 = "parity_l1"
        private const val TAG_L6 = "parity_l6"
        private const val TAG_P1 = "parity_p1"
        private const val TAG_P6 = "parity_p6"
        private const val TAG_P8 = "parity_p8"
        private const val TAG_SHORT_EXIF = "parity_short_exif"
        private const val TAG_GIF_BG = "parity_gif_bg"
        private const val TAG_GIF_ROW = "parity_gif_row"
        private const val TAG_GLIDE_IMAGE_GIF_BG = "parity_glide_image_gif_bg"
        private const val TAG_GLIDE_IMAGE_GIF_ROW = "parity_glide_image_gif_row"

        private const val SHIFT_RED = 16
        private const val SHIFT_GREEN = 8
        private const val BYTE_MASK = 0xFF
        private const val CH_R = 0
        private const val CH_G = 1
        private const val CH_B = 2
        private const val HEX_RADIX = 16
    }
}
