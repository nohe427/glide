@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.compose

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.fixtures.PixelTestFixtures
import com.bumptech.glide.compose.test.GlideComposeTestScope
import com.bumptech.glide.compose.test.NormalizedSample
import com.bumptech.glide.compose.test.PixelColors
import com.bumptech.glide.compose.test.TestPlatformImageFactory
import com.bumptech.glide.compose.test.assertColorNear
import com.bumptech.glide.compose.test.assertExifGridParity
import com.bumptech.glide.compose.test.assertNormalizedSamples
import com.bumptech.glide.compose.test.assertPixelsNear
import com.bumptech.glide.compose.test.awaitUiCondition
import com.bumptech.glide.compose.test.captureNodeToImage
import com.bumptech.glide.compose.test.createQuadrantPlatformImage
import com.bumptech.glide.compose.test.createRealPlatformGlideCore
import com.bumptech.glide.compose.test.isBrowserOrNativePixelEnvironmentAvailable
import com.bumptech.glide.compose.test.readAllPixels
import com.bumptech.glide.compose.test.runGlideComposeTest
import com.bumptech.glide.compose.test.sampleNormalized
import com.bumptech.glide.core.load.CoreDataSource
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import okio.ByteString.Companion.toByteString

/**
 * Cross-platform pixel rendering parity test suite verifying Compose rendering via
 * `captureToImage()` + `ImageBitmap.readPixels()` across Android Robolectric (NATIVE graphics),
 * Desktop JVM (Skiko), iOS Simulator (Retina-normalized coordinates), and WasmJs (Skiko + headless
 * Chromium Canvas).
 */
abstract class PixelRenderingParityTest {
    protected open val isBrowserOrNativeDecodingAvailable: Boolean
        get() = isBrowserOrNativePixelEnvironmentAvailable()

    @Test
    fun contentScaleCropFitFillBoundsAndNoneVerifyGeometryAndClipping() = runGlideComposeTest {
        val quadrantImage = createQuadrantPlatformImage(QUAD_SRC_W, QUAD_SRC_H)
        fakeRequestManager.succeed(MODEL_QUADRANT, quadrantImage, CoreDataSource.LOCAL)

        setContent {
            CompositionLocalProvider(LocalDensity provides Density(DENSITY_ONE)) {
                ContentScaleShowcase()
            }
        }

        advanceUntilRequestIdle()
        verifyCropAndFillBounds()
        verifyFitAndNoneAndClipping()
    }

    @Test
    fun alphaHalfCompositingAndColorFilterTintMatchAcrossTargets() = runGlideComposeTest {
        fakeRequestManager.succeed(
            MODEL_WHITE,
            TestPlatformImageFactory.createSolid(SIZE_32, SIZE_32, PixelColors.WHITE),
            CoreDataSource.LOCAL,
        )
        fakeRequestManager.succeed(
            MODEL_RED,
            TestPlatformImageFactory.createSolid(SIZE_32, SIZE_32, PixelColors.RED),
            CoreDataSource.LOCAL,
        )
        fakeRequestManager.succeed(
            MODEL_WARM,
            TestPlatformImageFactory.createSolid(SIZE_32, SIZE_32, PixelColors.WARM),
            CoreDataSource.LOCAL,
        )

        setContent {
            CompositionLocalProvider(LocalDensity provides Density(DENSITY_ONE)) {
                AlphaAndTintShowcase()
            }
        }

        advanceUntilRequestIdle()
        verifyAlphaAndTintPixels()
    }

    @Test
    fun exifOrientedLandscape6Portrait6AndPortrait8RenderUpright() = runGlideComposeTest {
        if (!isBrowserOrNativeDecodingAvailable) return@runGlideComposeTest

        val realCore = createRealPlatformGlideCore()
        val realRequestManager = GlideRequestManager(realCore)
        var completed = 0
        try {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(DENSITY_ONE)) {
                    ExifSamplesShowcase(realRequestManager) { completed++ }
                }
            }
            awaitUiCondition(timeoutMillis = REAL_DECODE_TIMEOUT_MS) {
                completed == EXIF_SAMPLE_COUNT
            }
            waitForIdle()
            verifyCapturedExifSamples()
        } finally {
            realCore.shutdown()
        }
    }

    @Test
    fun animatedGifStepsFramesWithManualClockAndFreezesWhenStopped() =
        runGlideComposeTest(autoAdvanceClock = false) {
            val animGifSource =
                assertNotNull(
                    CoreGifFrameSource.fromBytes(
                        PixelTestFixtures.load("transparent_disposal_background.gif")
                    )
                )
            val staticGifSource =
                assertNotNull(
                    CoreGifFrameSource.fromBytes(PixelTestFixtures.load("white_black_row.gif"))
                )
            val lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED)
            lateinit var animPainter: AnimatedImagePainter

            setContent {
                CompositionLocalProvider(LocalDensity provides Density(DENSITY_ONE)) {
                    AnimatedGifShowcase(animGifSource, staticGifSource, lifecycleState) {
                        animPainter = it
                    }
                }
            }

            mainClock.advanceTimeByFrame()
            waitForIdle()
            verifyWhiteBlackRowGif()
            verifyAnimatedGifSteppingAndFreeze(animPainter, lifecycleState)
        }

    @Test
    fun crossFadeBlendsHalfwayAtHalfDurationAndSnapsImmediatelyOnMemoryCache() =
        runGlideComposeTest(autoAdvanceClock = false) {
            val blueImage = TestPlatformImageFactory.createSolid(SIZE_32, SIZE_32, PixelColors.BLUE)
            fakeRequestManager.succeed(MODEL_CROSSFADE_ASYNC, blueImage, CoreDataSource.REMOTE)
            fakeRequestManager.succeedFromMemory(MODEL_CROSSFADE_MEM, blueImage)

            setContent {
                CompositionLocalProvider(LocalDensity provides Density(DENSITY_ONE)) {
                    CrossFadeShowcase()
                }
            }

            advanceUntilRequestIdle(maxFrames = 1)
            verifyCrossFadeMemoryAndProgress()
        }

    @Test
    fun dualGlideImageNodesSharingCachedModelSurviveDisposingFirstNode() = runGlideComposeTest {
        val shared = TestPlatformImageFactory.createSolid(SIZE_32, SIZE_32, PixelColors.EMERALD)
        fakeRequestManager.succeedFromMemory(MODEL_SHARED, shared)
        var showFirst by mutableStateOf(true)

        setContent {
            CompositionLocalProvider(LocalDensity provides Density(DENSITY_ONE)) {
                DualSharedRow(
                    model = MODEL_SHARED,
                    showFirst = showFirst,
                    sizeW = SIZE_32.dp,
                    sizeH = SIZE_32.dp,
                )
            }
        }

        advanceUntilRequestIdle()
        verifySampleAtCenter(TAG_SHARED_B, PixelColors.EMERALD, "Node B before Node A disposal")

        showFirst = false
        waitForIdle()
        onNodeWithTag(TAG_SHARED_A).assertDoesNotExist()
        verifySampleAtCenter(TAG_SHARED_B, PixelColors.EMERALD, "Surviving Node B after disposal")
    }

    @Test
    fun dualRealGlideCoreCachedNodesSurviveDisposingFirstNode() = runGlideComposeTest {
        if (!isBrowserOrNativeDecodingAvailable) return@runGlideComposeTest

        val realCore = createRealPlatformGlideCore()
        val realRequestManager = GlideRequestManager(realCore)
        val modelUrl = toJpegDataUrl("Landscape_1.jpg")
        var showFirst by mutableStateOf(true)
        var loadedCount = 0

        try {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(DENSITY_ONE)) {
                    DualSharedRow(
                        model = modelUrl,
                        showFirst = showFirst,
                        sizeW = EXIF_LONG_DP.dp,
                        sizeH = EXIF_SHORT_DP.dp,
                        requestManager = realRequestManager,
                        onSuccess = { loadedCount++ },
                    )
                }
            }

            awaitUiCondition(timeoutMillis = REAL_DECODE_TIMEOUT_MS) { loadedCount == 2 }
            waitForIdle()
            val beforePixels = onNodeWithTag(TAG_SHARED_B).captureNodeToImage().readAllPixels()

            showFirst = false
            waitForIdle()
            onNodeWithTag(TAG_SHARED_A).assertDoesNotExist()

            val afterPixels = onNodeWithTag(TAG_SHARED_B).captureNodeToImage().readAllPixels()
            assertPixelsNear(
                expected = beforePixels,
                actual = afterPixels,
                tolerance = SURVIVING_PIXEL_TOLERANCE,
                label = "Surviving real Node B pixels match",
            )
            assertTrue(
                afterPixels.any { (it and RGB_MASK) != 0 },
                "Surviving Node B must not be blank or black",
            )
        } finally {
            realCore.shutdown()
        }
    }

    @Composable
    private fun ContentScaleShowcase() {
        Column {
            ScaledQuadrantBox(TAG_SCALE_CROP, ContentScale.Crop, SCALE_BOX_DP.dp, SCALE_BOX_DP.dp)
            ScaledQuadrantBox(TAG_SCALE_FIT, ContentScale.Fit, SCALE_BOX_DP.dp, SCALE_BOX_DP.dp)
            ScaledQuadrantBox(
                TAG_SCALE_FILL,
                ContentScale.FillBounds,
                SCALE_BOX_DP.dp,
                SCALE_BOX_DP.dp,
            )
            ScaledQuadrantBox(TAG_SCALE_NONE, ContentScale.None, SCALE_BOX_DP.dp, SCALE_BOX_DP.dp)
            Box(
                modifier =
                    Modifier.size(SCALE_BOX_DP.dp)
                        .background(Color.Magenta)
                        .testTag(TAG_CLIP_BOUNDS)
            ) {
                GlideImage(
                    model = MODEL_QUADRANT,
                    contentDescription = null,
                    contentScale = ContentScale.None,
                    modifier = Modifier.size(CLIP_BOX_W_DP.dp, CLIP_BOX_H_DP.dp),
                )
            }
        }
    }

    @Composable
    private fun ScaledQuadrantBox(tag: String, contentScale: ContentScale, width: Dp, height: Dp) {
        Box(modifier = Modifier.size(width, height).background(Color.Magenta).testTag(tag)) {
            GlideImage(
                model = MODEL_QUADRANT,
                contentDescription = null,
                contentScale = contentScale,
                modifier = Modifier.matchParentSize(),
            )
        }
    }

    @Composable
    private fun AlphaAndTintShowcase() {
        Column {
            Box(
                modifier = Modifier.size(SIZE_32.dp).background(Color.Black).testTag(TAG_ALPHA_BLK)
            ) {
                GlideImage(
                    model = MODEL_WHITE,
                    contentDescription = null,
                    alpha = HALF_ALPHA,
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.matchParentSize(),
                )
            }
            Box(
                modifier = Modifier.size(SIZE_32.dp).background(Color.Blue).testTag(TAG_ALPHA_BLUE)
            ) {
                GlideImage(
                    model = MODEL_RED,
                    contentDescription = null,
                    alpha = HALF_ALPHA,
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.matchParentSize(),
                )
            }
            GlideImage(
                model = MODEL_WHITE,
                contentDescription = null,
                colorFilter = ColorFilter.tint(Color(PixelColors.CYAN_ACCENT)),
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.size(SIZE_32.dp).testTag(TAG_TINT_SRC_IN),
            )
            GlideImage(
                model = MODEL_WARM,
                contentDescription = null,
                colorFilter = ColorFilter.tint(Color.Green, blendMode = BlendMode.Modulate),
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.size(SIZE_32.dp).testTag(TAG_TINT_MODULATE),
            )
        }
    }

    @Composable
    private fun ExifSamplesShowcase(requestManager: GlideRequestManager, onLoaded: () -> Unit) {
        val longDp = EXIF_LONG_DP.dp
        val shortDp = EXIF_SHORT_DP.dp
        Column {
            Row {
                ExifSampleImage(
                    TAG_EXIF_L1,
                    "Landscape_1.jpg",
                    longDp,
                    shortDp,
                    requestManager,
                    onLoaded,
                )
                ExifSampleImage(
                    TAG_EXIF_L6,
                    "Landscape_6.jpg",
                    longDp,
                    shortDp,
                    requestManager,
                    onLoaded,
                )
            }
            Row {
                ExifSampleImage(
                    TAG_EXIF_P1,
                    "Portrait_1.jpg",
                    shortDp,
                    longDp,
                    requestManager,
                    onLoaded,
                )
                ExifSampleImage(
                    TAG_EXIF_P6,
                    "Portrait_6.jpg",
                    shortDp,
                    longDp,
                    requestManager,
                    onLoaded,
                )
                ExifSampleImage(
                    TAG_EXIF_P8,
                    "Portrait_8.jpg",
                    shortDp,
                    longDp,
                    requestManager,
                    onLoaded,
                )
            }
        }
    }

    @Composable
    private fun ExifSampleImage(
        tag: String,
        fileName: String,
        width: Dp,
        height: Dp,
        requestManager: GlideRequestManager,
        onLoaded: () -> Unit,
    ) {
        GlideImage(
            model = toJpegDataUrl(fileName),
            contentDescription = null,
            requestManager = requestManager,
            contentScale = ContentScale.FillBounds,
            onSuccess = { onLoaded() },
            modifier = Modifier.size(width, height).testTag(tag),
        )
    }

    @Composable
    private fun AnimatedGifShowcase(
        animGifSource: CoreGifFrameSource,
        staticGifSource: CoreGifFrameSource,
        lifecycleState: GlideLifecycleState,
        onAnimPainter: (AnimatedImagePainter) -> Unit,
    ) {
        val animScope = rememberCoroutineScope()
        val animPainter =
            remember(animGifSource, lifecycleState) {
                AnimatedImagePainter(
                    frameSource = animGifSource,
                    scope = animScope,
                    lifecycleState = lifecycleState,
                    filterQuality = FilterQuality.None,
                )
            }
        onAnimPainter(animPainter)
        val staticPainter =
            remember(staticGifSource) {
                AnimatedImagePainter(
                    frameSource = staticGifSource,
                    scope = animScope,
                    lifecycleState = lifecycleState,
                    filterQuality = FilterQuality.None,
                )
            }
        Column {
            Box(
                modifier = Modifier.size(SIZE_32.dp).background(Color.Magenta).testTag(TAG_GIF_ANIM)
            ) {
                Image(
                    painter = animPainter,
                    contentDescription = null,
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.matchParentSize(),
                )
            }
            Image(
                painter = staticPainter,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.size(ROW_GIF_W_DP.dp, ROW_GIF_H_DP.dp).testTag(TAG_GIF_ROW),
            )
        }
    }

    @Composable
    private fun CrossFadeShowcase() {
        Column {
            Box(modifier = Modifier.size(SIZE_32.dp).background(Color.Red)) {
                GlideImage(
                    model = MODEL_CROSSFADE_ASYNC,
                    contentDescription = null,
                    transition =
                        CrossFade(
                            durationMillis = CROSSFADE_DURATION_MS,
                            animationSpec = tween(CROSSFADE_DURATION_MS, easing = LinearEasing),
                        ),
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.matchParentSize().testTag(TAG_CROSSFADE_ASYNC),
                )
            }
            Box(modifier = Modifier.size(SIZE_32.dp).background(Color.Red)) {
                GlideImage(
                    model = MODEL_CROSSFADE_MEM,
                    contentDescription = null,
                    transition = CrossFade(durationMillis = CROSSFADE_DURATION_MS),
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.matchParentSize().testTag(TAG_CROSSFADE_MEM),
                )
            }
        }
    }

    @Composable
    private fun DualSharedRow(
        model: Any,
        showFirst: Boolean,
        sizeW: Dp,
        sizeH: Dp,
        requestManager: GlideRequestManager? = LocalGlideRequestManager.current,
        onSuccess: (() -> Unit)? = null,
    ) {
        Row {
            if (showFirst) {
                GlideImage(
                    model = model,
                    contentDescription = null,
                    requestManager = requestManager,
                    contentScale = ContentScale.FillBounds,
                    onSuccess = onSuccess?.let { cb -> { _ -> cb() } },
                    modifier = Modifier.size(sizeW, sizeH).testTag(TAG_SHARED_A),
                )
            }
            GlideImage(
                model = model,
                contentDescription = null,
                requestManager = requestManager,
                contentScale = ContentScale.FillBounds,
                onSuccess = onSuccess?.let { cb -> { _ -> cb() } },
                modifier = Modifier.size(sizeW, sizeH).testTag(TAG_SHARED_B),
            )
        }
    }

    private fun GlideComposeTestScope.verifyCropAndFillBounds() {
        val cropImg = onNodeWithTag(TAG_SCALE_CROP).captureNodeToImage()
        assertNormalizedSamples(
            cropImg,
            listOf(
                NormalizedSample(FRAC_15, FRAC_15, PixelColors.RED, "Crop top-left"),
                NormalizedSample(FRAC_85, FRAC_15, PixelColors.GREEN, "Crop top-right"),
                NormalizedSample(FRAC_15, FRAC_85, PixelColors.BLUE, "Crop bottom-left"),
                NormalizedSample(FRAC_85, FRAC_85, PixelColors.YELLOW, "Crop bottom-right"),
                NormalizedSample(FRAC_05, FRAC_05, PixelColors.RED, "Crop outer edge"),
            ),
            ALPHA_AA_TOLERANCE,
        )

        val fillImg = onNodeWithTag(TAG_SCALE_FILL).captureNodeToImage()
        assertNormalizedSamples(
            fillImg,
            listOf(
                NormalizedSample(FRAC_10, FRAC_10, PixelColors.RED, "FillBounds top-left"),
                NormalizedSample(FRAC_90, FRAC_10, PixelColors.GREEN, "FillBounds top-right"),
                NormalizedSample(FRAC_10, FRAC_90, PixelColors.BLUE, "FillBounds bottom-left"),
                NormalizedSample(FRAC_90, FRAC_90, PixelColors.YELLOW, "FillBounds bottom-right"),
            ),
            ALPHA_AA_TOLERANCE,
        )
    }

    private fun GlideComposeTestScope.verifyFitAndNoneAndClipping() {
        val fitImg = onNodeWithTag(TAG_SCALE_FIT).captureNodeToImage()
        assertNormalizedSamples(
            fitImg,
            listOf(
                NormalizedSample(FRAC_50, FRAC_10, PixelColors.MAGENTA, "Fit top letterbox"),
                NormalizedSample(FRAC_50, FRAC_90, PixelColors.MAGENTA, "Fit bottom letterbox"),
                NormalizedSample(FRAC_25, FRAC_35, PixelColors.RED, "Fit interior top-left"),
                NormalizedSample(FRAC_75, FRAC_65, PixelColors.YELLOW, "Fit interior bottom-right"),
            ),
            ALPHA_AA_TOLERANCE,
        )

        val noneImg = onNodeWithTag(TAG_SCALE_NONE).captureNodeToImage()
        assertNormalizedSamples(
            noneImg,
            listOf(
                NormalizedSample(FRAC_05, FRAC_50, PixelColors.MAGENTA, "None left margin"),
                NormalizedSample(FRAC_95, FRAC_50, PixelColors.MAGENTA, "None right margin"),
                NormalizedSample(FRAC_50, FRAC_10, PixelColors.MAGENTA, "None top margin"),
                NormalizedSample(FRAC_50, FRAC_90, PixelColors.MAGENTA, "None bottom margin"),
                NormalizedSample(FRAC_35, FRAC_40, PixelColors.RED, "None center top-left"),
                NormalizedSample(FRAC_65, FRAC_60, PixelColors.YELLOW, "None center bottom-right"),
            ),
            ALPHA_AA_TOLERANCE,
        )

        val clipImg = onNodeWithTag(TAG_CLIP_BOUNDS).captureNodeToImage()
        assertNormalizedSamples(
            clipImg,
            listOf(
                NormalizedSample(FRAC_60, FRAC_10, PixelColors.MAGENTA, "Clipped right"),
                NormalizedSample(FRAC_20, FRAC_35, PixelColors.MAGENTA, "Clipped bottom"),
            ),
            ALPHA_AA_TOLERANCE,
        )
    }

    private fun GlideComposeTestScope.verifyAlphaAndTintPixels() {
        verifySampleAtCenter(TAG_ALPHA_BLK, PixelColors.HALF_GRAY, "White alpha=0.5f over black")
        verifySampleAtCenter(TAG_ALPHA_BLUE, PixelColors.HALF_PURPLE, "Red alpha=0.5f over blue")
        verifySampleAtCenter(TAG_TINT_SRC_IN, PixelColors.CYAN_ACCENT, "ColorFilter.tint SrcIn")
        verifySampleAtCenter(TAG_TINT_MODULATE, PixelColors.HALF_GREEN, "ColorFilter.tint Modulate")
    }

    private fun GlideComposeTestScope.verifyCapturedExifSamples() {
        val l1Img = onNodeWithTag(TAG_EXIF_L1).captureNodeToImage()
        val l6Img = onNodeWithTag(TAG_EXIF_L6).captureNodeToImage()
        val p1Img = onNodeWithTag(TAG_EXIF_P1).captureNodeToImage()
        val p6Img = onNodeWithTag(TAG_EXIF_P6).captureNodeToImage()
        val p8Img = onNodeWithTag(TAG_EXIF_P8).captureNodeToImage()

        assertTrue(l6Img.width > l6Img.height, "Landscape_6 must render landscape")
        assertTrue(p6Img.height > p6Img.width, "Portrait_6 must render portrait")
        assertTrue(p8Img.height > p8Img.width, "Portrait_8 must render portrait")

        assertExifGridParity(
            reference = l1Img,
            actual = l6Img,
            maxDiff = EXIF_REENCODED_QUADRANT_TOLERANCE,
            label = "Landscape_6.jpg vs Landscape_1.jpg",
        )
        assertExifGridParity(
            reference = p1Img,
            actual = p6Img,
            maxDiff = EXIF_REENCODED_QUADRANT_TOLERANCE,
            label = "Portrait_6.jpg vs Portrait_1.jpg",
        )
        assertExifGridParity(
            reference = p1Img,
            actual = p8Img,
            maxDiff = EXIF_REENCODED_QUADRANT_TOLERANCE,
            label = "Portrait_8.jpg vs Portrait_1.jpg",
        )
    }

    private fun GlideComposeTestScope.verifyWhiteBlackRowGif() {
        val rowImg = onNodeWithTag(TAG_GIF_ROW).captureNodeToImage()
        val rowPixels = rowImg.readAllPixels()
        val centerY = rowImg.height / 2
        val expectedCols =
            listOf(PixelColors.WHITE, PixelColors.BLACK, PixelColors.WHITE, PixelColors.BLACK)
        expectedCols.forEachIndexed { idx, expectedColor ->
            val x = rowImg.width * (idx * 2 + 1) / ROW_COL_STEPS
            assertColorNear(
                expectedColor,
                rowPixels[centerY * rowImg.width + x],
                ALPHA_AA_TOLERANCE,
                "white_black_row col $idx",
            )
        }
    }

    private fun GlideComposeTestScope.verifyAnimatedGifSteppingAndFreeze(
        animPainter: AnimatedImagePainter,
        lifecycleState: GlideLifecycleState,
    ) {
        assertEquals(0, animPainter.currentFrameIndex, "Initial GIF frame must be 0")
        val frame0Pixels = onNodeWithTag(TAG_GIF_ANIM).captureNodeToImage().readAllPixels()

        mainClock.advanceTimeBy(MIN_DELAY_STEP_MS)
        waitForIdle()
        assertEquals(0, animPainter.currentFrameIndex, "MIN_FRAME_DELAY_MS step stays frame 0")

        mainClock.advanceTimeBy(GIF_STEP_ADVANCE_MS)
        waitForIdle()
        assertEquals(1, animPainter.currentFrameIndex, "GIF must advance to frame 1")
        val frame1Pixels = onNodeWithTag(TAG_GIF_ANIM).captureNodeToImage().readAllPixels()
        assertFalse(frame0Pixels.contentEquals(frame1Pixels), "Frame 0 vs frame 1 pixels differ")

        lifecycleState.stop()
        waitForIdle()
        mainClock.advanceTimeBy(GIF_FROZEN_ADVANCE_MS)
        waitForIdle()
        assertEquals(1, animPainter.currentFrameIndex, "STOPPED lifecycle freezes frame")
        val frozenPixels = onNodeWithTag(TAG_GIF_ANIM).captureNodeToImage().readAllPixels()
        assertContentEquals(frame1Pixels, frozenPixels, "Frozen GIF pixels stay at frame 1")
    }

    private fun GlideComposeTestScope.verifyCrossFadeMemoryAndProgress() {
        verifySampleAtCenter(TAG_CROSSFADE_MEM, PixelColors.BLUE, "MEMORY_CACHE CrossFade alpha=1f")
        verifySampleAtCenter(TAG_CROSSFADE_ASYNC, PixelColors.RED, "Async CrossFade t=0 alpha=0f")

        mainClock.advanceTimeBy(CROSSFADE_HALF_MS)
        waitForIdle()
        verifySampleAtCenter(
            TAG_CROSSFADE_ASYNC,
            PixelColors.HALF_PURPLE,
            "CrossFade t=0.5*duration",
        )

        mainClock.advanceTimeBy(CROSSFADE_FINISH_MS)
        waitForIdle()
        verifySampleAtCenter(TAG_CROSSFADE_ASYNC, PixelColors.BLUE, "Completed CrossFade alpha=1f")
    }

    protected fun GlideComposeTestScope.verifySampleAtCenter(
        tag: String,
        expectedArgb: Int,
        label: String,
    ) {
        val img = onNodeWithTag(tag).captureNodeToImage()
        assertColorNear(
            expectedArgb,
            img.readAllPixels().sampleNormalized(img, FRAC_50, FRAC_50),
            ALPHA_AA_TOLERANCE,
            label,
        )
    }

    private fun toJpegDataUrl(fileName: String): String =
        "data:image/jpeg;base64,${PixelTestFixtures.load(fileName).toByteString().base64()}"

    companion object {
        internal const val DENSITY_ONE = 1f
        internal const val QUAD_SRC_W = 32
        internal const val QUAD_SRC_H = 16
        internal const val SCALE_BOX_DP = 40
        internal const val CLIP_BOX_W_DP = 16
        internal const val CLIP_BOX_H_DP = 8
        internal const val SIZE_32 = 32
        internal const val ROW_GIF_W_DP = 64
        internal const val ROW_GIF_H_DP = 8
        internal const val ROW_COL_STEPS = 16
        internal const val EXIF_LONG_DP = 128
        internal const val EXIF_SHORT_DP = 96
        internal const val EXIF_SAMPLE_COUNT = 5
        internal const val REAL_DECODE_TIMEOUT_MS = 20_000L

        // Matches CircleCropTest.java:102-118 (9e6619f ±1 edge alpha rounding tolerance).
        internal const val ALPHA_AA_TOLERANCE = 1
        // SwiftShader GPU bilinear UV rounding produces ±1..2 channel diffs when DualSharedRow
        // shifts TAG_SHARED_B horizontally from x=128 to x=0.
        internal const val SURVIVING_PIXEL_TOLERANCE = 4
        // Rotated exifsamples JPEGs are re-compressed separately; matches
        // ExifOrientationParityTest.
        internal const val EXIF_REENCODED_QUADRANT_TOLERANCE = 12.0

        internal const val HALF_ALPHA = 0.5f
        internal const val MIN_DELAY_STEP_MS = AnimatedImagePainter.MIN_FRAME_DELAY_MS
        internal const val GIF_STEP_ADVANCE_MS = 112L
        internal const val GIF_FROZEN_ADVANCE_MS = 500L
        internal const val CROSSFADE_DURATION_MS = 160
        internal const val CROSSFADE_HALF_MS = 80L
        internal const val CROSSFADE_FINISH_MS = 160L

        internal const val FRAC_05 = 0.05f
        internal const val FRAC_10 = 0.10f
        internal const val FRAC_15 = 0.15f
        internal const val FRAC_20 = 0.20f
        internal const val FRAC_25 = 0.25f
        internal const val FRAC_35 = 0.35f
        internal const val FRAC_40 = 0.40f
        internal const val FRAC_50 = 0.50f
        internal const val FRAC_60 = 0.60f
        internal const val FRAC_65 = 0.65f
        internal const val FRAC_75 = 0.75f
        internal const val FRAC_85 = 0.85f
        internal const val FRAC_90 = 0.90f
        internal const val FRAC_95 = 0.95f

        internal const val TAG_SCALE_CROP = "scale_crop"
        internal const val TAG_SCALE_FIT = "scale_fit"
        internal const val TAG_SCALE_FILL = "scale_fill"
        internal const val TAG_SCALE_NONE = "scale_none"
        internal const val TAG_CLIP_BOUNDS = "scale_clip"
        internal const val TAG_ALPHA_BLK = "alpha_black"
        internal const val TAG_ALPHA_BLUE = "alpha_blue"
        internal const val TAG_TINT_SRC_IN = "tint_src_in"
        internal const val TAG_TINT_MODULATE = "tint_modulate"
        internal const val TAG_EXIF_L1 = "exif_l1"
        internal const val TAG_EXIF_L6 = "exif_l6"
        internal const val TAG_EXIF_P1 = "exif_p1"
        internal const val TAG_EXIF_P6 = "exif_p6"
        internal const val TAG_EXIF_P8 = "exif_p8"
        internal const val TAG_GIF_ANIM = "gif_anim"
        internal const val TAG_GIF_ROW = "gif_row"
        internal const val TAG_CROSSFADE_ASYNC = "cf_async"
        internal const val TAG_CROSSFADE_MEM = "cf_mem"
        internal const val TAG_SHARED_A = "shared_a"
        internal const val TAG_SHARED_B = "shared_b"

        internal const val MODEL_QUADRANT = "model_quadrant"
        internal const val MODEL_WHITE = "model_white"
        internal const val MODEL_RED = "model_red"
        internal const val MODEL_WARM = "model_warm"
        internal const val MODEL_CROSSFADE_ASYNC = "model_cf_async"
        internal const val MODEL_CROSSFADE_MEM = "model_cf_mem"
        internal const val MODEL_SHARED = "model_shared"

        private const val RGB_MASK = 0x00FFFFFF
    }
}
