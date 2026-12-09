@file:OptIn(ExperimentalTestApi::class)
@file:Suppress("TooManyFunctions")

package com.bumptech.glide.compose

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.Vertices
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.test.ControlledLoadGate
import com.bumptech.glide.compose.test.FakeRequestBehavior
import com.bumptech.glide.compose.test.GlideComposeTestScope
import com.bumptech.glide.compose.test.PixelColors
import com.bumptech.glide.compose.test.TestPlatformImageFactory
import com.bumptech.glide.compose.test.assertColorNear
import com.bumptech.glide.compose.test.assertDataSource
import com.bumptech.glide.compose.test.assertDisplaysImageSize
import com.bumptech.glide.compose.test.assertFailureRequestState
import com.bumptech.glide.compose.test.assertLoadingRequestState
import com.bumptech.glide.compose.test.assertNoImage
import com.bumptech.glide.compose.test.assertSuccessRequestState
import com.bumptech.glide.compose.test.captureNodeToImage
import com.bumptech.glide.compose.test.isBrowserOrNativePixelEnvironmentAvailable
import com.bumptech.glide.compose.test.onNodeWithDefaultContentDescription
import com.bumptech.glide.compose.test.readAllPixels
import com.bumptech.glide.compose.test.runGlideComposeTest
import com.bumptech.glide.compose.test.sampleNormalized
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.registry.MutableTypeHierarchy
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.yield

abstract class GlideImagePlaceholderAndErrorTest {
    protected open val supportsLiveNodePixelCapture: Boolean
        get() = isBrowserOrNativePixelEnvironmentAvailable()

    // --- 10 Loading / Placeholder Assertions ---

    @Test
    fun requestBuilderTransform_withColorPlaceholder_displaysPlaceholder() =
        verifyGatedLoadingPlaceholder(
            model = MODEL_PLACEHOLDER_1,
            expectedPlaceholder = ColorPainter(Color.Blue),
            requestBuilderTransform = { builder ->
                builder.requestConfig { placeholder(ColorPainter(Color.Blue)) }
            },
        )

    @Test
    fun requestBuilderTransform_withPainterPlaceholder_displaysPlaceholder() =
        verifyGatedLoadingPainterLifecycle(
            model = MODEL_PLACEHOLDER_2,
            requestBuilderTransform = { painter -> { it.requestConfig { placeholder(painter) } } },
        )

    @Test
    fun loadingParameter_withColor_displaysColorPlaceholder() =
        verifyGatedLoadingPlaceholder(
            model = MODEL_PLACEHOLDER_3,
            loading = placeholder(Color.Cyan),
            expectedPlaceholder = ColorPainter(Color.Cyan),
        )

    @Test
    fun loadingParameter_withPainter_displaysPainter() =
        verifyGatedLoadingPainterLifecycle(
            model = MODEL_PLACEHOLDER_4,
            loadingProvider = { painter -> placeholder(painter) },
        )

    @Test
    fun loadingParameter_withNullPainter_displaysNothing() =
        verifyGatedLoadingPlaceholder(
            model = MODEL_PLACEHOLDER_5,
            loading = placeholder(null as Painter?),
            expectedPlaceholder = null,
        )

    @Test
    fun loadingParameter_withComposable_displaysComposable() =
        verifyGatedLoadingComposable(model = MODEL_PLACEHOLDER_6)

    @Test
    fun loading_setViaColorAndRequestBuilderTransform_prefersLoadingParameter() =
        verifyGatedLoadingOverridesSuppressed(
            model = MODEL_PLACEHOLDER_7,
            loading = placeholder(Color.Yellow),
            expectedPlaceholder = ColorPainter(Color.Yellow),
        )

    @Test
    fun loading_setViaPainterAndRequestBuilderTransform_prefersLoadingParameter() =
        runGlideComposeTest {
            val gate = fakeRequestManager.gate(MODEL_PLACEHOLDER_8)
            val preferred = TrackingPainter(Size(PLACEHOLDER_DIM, PLACEHOLDER_DIM))
            val suppressed = TrackingPainter(Size(PLACEHOLDER_DIM, PLACEHOLDER_DIM))

            setContentWithDescription { description ->
                GlideImage(
                    model = MODEL_PLACEHOLDER_8,
                    contentDescription = description,
                    modifier = Modifier.size(VIEW_SIZE_DP.dp),
                    loading = placeholder(preferred),
                    requestBuilderTransform = { it.requestConfig { placeholder(suppressed) } },
                )
            }

            advanceUntilRequestIdle()
            gate.awaitStarted()
            assertEquals(1, preferred.rememberedCount)
            assertEquals(0, suppressed.rememberedCount)

            gate.complete(TestPlatformImageFactory.createSolid(FULL_W, FULL_H, COLOR_BLUE))
            advanceUntilRequestIdle()
            assertEquals(1, preferred.forgottenCount)
            assertEquals(0, suppressed.rememberedCount)
        }

    @Test
    fun loading_setViaNullPainterAndRequestBuilderTransform_showsNoPlaceholder() =
        verifyGatedLoadingOverridesSuppressed(
            model = MODEL_PLACEHOLDER_9,
            loading = placeholder(null as Painter?),
            expectedPlaceholder = null,
        )

    @Test
    fun loading_setViaComposableAndRequestBuilderTransform_showsComposable() =
        verifyGatedLoadingComposable(
            model = MODEL_PLACEHOLDER_10,
            suppressTransformPlaceholder = true,
        )

    // --- 10 Failure / Error Placeholder Assertions ---

    @Test
    fun requestBuilderTransform_withColorError_displaysError() =
        verifyFailureColorRendered(
            model = MODEL_ERROR_1,
            directModel = MODEL_ERROR_1_DIRECT,
            expectedColor = Color.Red,
            requestBuilderTransform = { it.requestConfig { error(ColorPainter(Color.Red)) } },
        )

    @Test
    fun requestBuilderTransform_withPainterError_displaysError() =
        verifyGatedFailurePainterLifecycle(
            model = MODEL_ERROR_2,
            requestBuilderTransform = { painter -> { it.requestConfig { error(painter) } } },
        )

    @Test
    fun failureParameter_withColor_displaysError() =
        verifyFailureColorRendered(
            model = MODEL_ERROR_3,
            directModel = MODEL_ERROR_3_DIRECT,
            failure = placeholder(Color.Red),
            directFailurePainter = ColorPainter(Color.Red),
            expectedColor = Color.Red,
        )

    @Test
    fun failureParameter_withPainter_displaysPainter() =
        verifyGatedFailurePainterLifecycle(
            model = MODEL_ERROR_4,
            failureProvider = { painter -> placeholder(painter) },
        )

    @Test
    fun failureParameter_withNullPainter_displaysNothing() = runGlideComposeTest {
        val gate = fakeRequestManager.gate(MODEL_ERROR_5)
        val loadingPainter = TrackingPainter(Size(PLACEHOLDER_DIM, PLACEHOLDER_DIM))

        setContentWithDescription { description ->
            GlideImage(
                model = MODEL_ERROR_5,
                contentDescription = description,
                modifier = Modifier.size(VIEW_SIZE_DP.dp),
                loading = placeholder(loadingPainter),
                failure = placeholder(null as Painter?),
            )
        }

        advanceUntilRequestIdle()
        gate.awaitStarted()
        assertEquals(1, loadingPainter.rememberedCount)

        gate.fail(IllegalStateException("Error 5"))
        advanceUntilRequestIdle()
        assertEquals(1, loadingPainter.forgottenCount)
        onNodeWithDefaultContentDescription().assertFailureRequestState().assertNoImage()
    }

    @Test
    fun failureParameter_withComposable_displaysComposable() =
        verifyGatedFailureComposable(model = MODEL_ERROR_6, includeLoadingComposable = true)

    @Test
    fun failure_setViaColorAndRequestBuilderTransform_prefersFailureParameter() =
        verifyFailureColorRendered(
            model = MODEL_ERROR_7,
            directModel = MODEL_ERROR_7_DIRECT,
            failure = placeholder(Color.Magenta),
            directFailurePainter = ColorPainter(Color.Magenta),
            expectedColor = Color.Magenta,
            suppressSuppressedErrorPainter = true,
        )

    @Test
    fun failure_setViaPainterAndRequestBuilderTransform_prefersFailureParameter() =
        runGlideComposeTest {
            val gate = fakeRequestManager.gate(MODEL_ERROR_8)
            val preferred = TrackingPainter(Size(PLACEHOLDER_DIM, PLACEHOLDER_DIM))
            val suppressed = TrackingPainter(Size(PLACEHOLDER_DIM, PLACEHOLDER_DIM))

            setContentWithDescription { description ->
                GlideImage(
                    model = MODEL_ERROR_8,
                    contentDescription = description,
                    modifier = Modifier.size(VIEW_SIZE_DP.dp),
                    failure = placeholder(preferred),
                    requestBuilderTransform = { it.requestConfig { error(suppressed) } },
                )
            }

            advanceUntilRequestIdle()
            gate.awaitStarted()
            gate.fail(IllegalStateException("Error 8"))
            advanceUntilRequestIdle()

            assertEquals(1, preferred.rememberedCount)
            assertEquals(0, suppressed.rememberedCount)
            onNodeWithDefaultContentDescription().assertFailureRequestState().assertNoImage()
        }

    @Test
    fun failure_setViaNullPainterAndRequestBuilderTransform_showsNoPlaceholder() =
        runGlideComposeTest {
            val gate = fakeRequestManager.gate(MODEL_ERROR_9)
            val suppressed = TrackingPainter(Size(PLACEHOLDER_DIM, PLACEHOLDER_DIM))

            setContentWithDescription { description ->
                GlideImage(
                    model = MODEL_ERROR_9,
                    contentDescription = description,
                    modifier = Modifier.size(VIEW_SIZE_DP.dp),
                    failure = placeholder(null as Painter?),
                    requestBuilderTransform = { it.requestConfig { error(suppressed) } },
                )
            }

            advanceUntilRequestIdle()
            gate.awaitStarted()
            gate.fail(IllegalStateException("Error 9"))
            advanceUntilRequestIdle()

            assertEquals(0, suppressed.rememberedCount)
            onNodeWithDefaultContentDescription().assertFailureRequestState().assertNoImage()
        }

    @Test
    fun failure_setViaComposableAndRequestBuilderTransform_showsComposable() =
        verifyGatedFailureComposable(model = MODEL_ERROR_10, suppressTransformError = true)

    // --- Thumbnail vs Fullsize Precedence Assertions ---

    @Test
    fun thumbnail_immediateFullAndThumb_prefersFullsizeImage() = runGlideComposeTest {
        val thumbImage = TestPlatformImageFactory.createSolid(THUMB_W, THUMB_H, COLOR_GRAY)
        val fullImage = TestPlatformImageFactory.createSolid(FULL_W, FULL_H, COLOR_BLUE)
        fakeRequestManager.succeed(MODEL_THUMB_IMM, thumbImage, CoreDataSource.DATA_DISK_CACHE)
        fakeRequestManager.succeed(MODEL_FULL_IMM, fullImage, CoreDataSource.REMOTE)

        val thumbBuilder = fakeRequestManager.load(MODEL_THUMB_IMM)
        setContentWithDescription { description ->
            GlideImage(
                model = MODEL_FULL_IMM,
                contentDescription = description,
                modifier = Modifier.size(VIEW_SIZE_DP.dp),
                requestBuilderTransform = { builder -> builder.thumbnail(thumbBuilder) },
            )
        }

        advanceUntilRequestIdle()
        onNodeWithDefaultContentDescription()
            .assertSuccessRequestState()
            .assertDataSource(CoreDataSource.REMOTE)
            .assertDisplaysImageSize(FULL_W, FULL_H)
    }

    @Test
    fun thumbnail_resolvesFirst_rendersThumbnailWhileLoadingThenFullsize() = runGlideComposeTest {
        val thumbGate = ControlledLoadGate()
        val fullGate = ControlledLoadGate()
        gateThumbnailPair(MODEL_THUMB_ORDERED, MODEL_FULL_ORDERED, thumbGate, fullGate)

        setContentWithDescription { description ->
            GlideImage(
                model = MODEL_FULL_ORDERED,
                contentDescription = description,
                modifier = Modifier.size(VIEW_SIZE_DP.dp),
                loading = placeholder { ComposableTagBox(LOADING_COMPOSABLE_TAG) },
                requestBuilderTransform = {
                    it.skipMemoryCache(true)
                        .thumbnail(
                            fakeRequestManager.load(MODEL_THUMB_ORDERED).skipMemoryCache(true)
                        )
                },
            )
        }

        advanceUntilRequestIdle()
        thumbGate.awaitStarted()
        fullGate.awaitStarted()
        onNodeWithTag(LOADING_COMPOSABLE_TAG).assertIsDisplayed()

        thumbGate.complete(
            TestPlatformImageFactory.createSolid(THUMB_W, THUMB_H, COLOR_GRAY),
            CoreDataSource.DATA_DISK_CACHE,
        )
        advanceUntilRequestIdle()
        onNodeWithTag(LOADING_COMPOSABLE_TAG).assertDoesNotExist()
        onNodeWithDefaultContentDescription()
            .assertLoadingRequestState()
            .assertDisplaysImageSize(THUMB_W, THUMB_H)

        fullGate.complete(
            TestPlatformImageFactory.createSolid(FULL_W, FULL_H, COLOR_BLUE),
            CoreDataSource.REMOTE,
        )
        advanceUntilRequestIdle()
        onNodeWithDefaultContentDescription()
            .assertSuccessRequestState()
            .assertDataSource(CoreDataSource.REMOTE)
            .assertDisplaysImageSize(FULL_W, FULL_H)
    }

    @Test
    fun thumbnail_outOfOrderFullsizeResolvesBeforeThumbnail_neverOverwritesFullsize() =
        runGlideComposeTest {
            val thumbGate = ControlledLoadGate()
            val fullGate = ControlledLoadGate()
            gateThumbnailPair(
                MODEL_THUMB_OUT_OF_ORDER,
                MODEL_FULL_OUT_OF_ORDER,
                thumbGate,
                fullGate,
            )

            setContentWithDescription { description ->
                GlideImage(
                    model = MODEL_FULL_OUT_OF_ORDER,
                    contentDescription = description,
                    modifier = Modifier.size(VIEW_SIZE_DP.dp),
                    requestBuilderTransform = {
                        it.skipMemoryCache(true)
                            .thumbnail(
                                fakeRequestManager
                                    .load(MODEL_THUMB_OUT_OF_ORDER)
                                    .skipMemoryCache(true)
                            )
                    },
                )
            }

            advanceUntilRequestIdle()
            thumbGate.awaitStarted()
            fullGate.awaitStarted()

            fullGate.complete(
                TestPlatformImageFactory.createSolid(FULL_W, FULL_H, COLOR_GREEN),
                CoreDataSource.REMOTE,
            )
            advanceUntilRequestIdle()
            onNodeWithDefaultContentDescription()
                .assertSuccessRequestState()
                .assertDataSource(CoreDataSource.REMOTE)
                .assertDisplaysImageSize(FULL_W, FULL_H)

            thumbGate.complete(
                TestPlatformImageFactory.createSolid(THUMB_W, THUMB_H, COLOR_RED),
                CoreDataSource.DATA_DISK_CACHE,
            )
            advanceUntilRequestIdle()
            onNodeWithDefaultContentDescription()
                .assertSuccessRequestState()
                .assertDataSource(CoreDataSource.REMOTE)
                .assertDisplaysImageSize(FULL_W, FULL_H)
        }

    @Test
    fun thumbnail_succeedsThenPrimaryFails_preservesThumbUnlessExplicitFailureOverrides() =
        runGlideComposeTest {
            val thumbImage = TestPlatformImageFactory.createSolid(THUMB_W, THUMB_H, COLOR_GRAY)
            val thumbGateA = fakeRequestManager.gate(MODEL_THUMB_PRESERVE, CoreDataSource.LOCAL)
            val failGateA = fakeRequestManager.gate(MODEL_FULL_FAIL_PRESERVE, CoreDataSource.REMOTE)
            val thumbGateB = fakeRequestManager.gate(MODEL_THUMB_OVERRIDE, CoreDataSource.LOCAL)
            val failGateB = fakeRequestManager.gate(MODEL_FULL_FAIL_OVERRIDE, CoreDataSource.REMOTE)

            setContent {
                GlideImage(
                    model = MODEL_FULL_FAIL_PRESERVE,
                    contentDescription = DESC_PRESERVE_THUMB,
                    modifier = Modifier.size(VIEW_SIZE_DP.dp),
                    requestBuilderTransform = {
                        it.skipMemoryCache(true)
                            .thumbnail(
                                fakeRequestManager.load(MODEL_THUMB_PRESERVE).skipMemoryCache(true)
                            )
                    },
                )
                GlideImage(
                    model = MODEL_FULL_FAIL_OVERRIDE,
                    contentDescription = DESC_OVERRIDE_THUMB,
                    modifier = Modifier.size(VIEW_SIZE_DP.dp),
                    failure = placeholder { ComposableTagBox(FAILURE_COMPOSABLE_TAG) },
                    requestBuilderTransform = {
                        it.skipMemoryCache(true)
                            .thumbnail(
                                fakeRequestManager.load(MODEL_THUMB_OVERRIDE).skipMemoryCache(true)
                            )
                    },
                )
            }

            advanceUntilRequestIdle()
            thumbGateA.awaitStarted()
            failGateA.awaitStarted()
            thumbGateB.awaitStarted()
            failGateB.awaitStarted()

            thumbGateA.complete(thumbImage, CoreDataSource.LOCAL)
            thumbGateB.complete(thumbImage, CoreDataSource.LOCAL)
            advanceUntilRequestIdle()

            failGateA.fail(IllegalStateException("Primary A failed"))
            failGateB.fail(IllegalStateException("Primary B failed"))
            advanceUntilRequestIdle()

            onNodeWithContentDescription(DESC_PRESERVE_THUMB)
                .assertFailureRequestState()
                .assertDisplaysImageSize(THUMB_W, THUMB_H)
            onNodeWithContentDescription(DESC_OVERRIDE_THUMB)
                .assertFailureRequestState()
                .assertNoImage()
            onNodeWithTag(FAILURE_COMPOSABLE_TAG).assertIsDisplayed()
        }

    @Test
    fun loadingParameter_withDisposablePainterAndCrossFade_retainsPlaceholderThroughFade() =
        runGlideComposeTest(autoAdvanceClock = false) {
            val gate = fakeRequestManager.gate(MODEL_PLACEHOLDER_XFADE, CoreDataSource.REMOTE)
            val loadingPainter =
                DisposableObserverLoadingPainter(Size(PLACEHOLDER_DIM, PLACEHOLDER_DIM))
            val transition =
                CrossFade(
                    durationMillis = XFADE_DURATION_MS,
                    animationSpec = tween(XFADE_DURATION_MS, easing = LinearEasing),
                )

            setContentWithDescription { description ->
                GlideImage(
                    model = MODEL_PLACEHOLDER_XFADE,
                    contentDescription = description,
                    modifier = Modifier.size(VIEW_SIZE_DP.dp),
                    loading = placeholder(loadingPainter),
                    transition = transition,
                )
            }

            advanceUntilRequestIdle()
            gate.awaitStarted()
            assertEquals(1, loadingPainter.rememberedCount)
            assertFalse(loadingPainter.isDisposed)
            assertTrue(loadingPainter.isAnimationRunning)
            val drawsAtLoading = loadingPainter.drawCount

            gate.complete(
                TestPlatformImageFactory.createSolid(FULL_W, FULL_H, COLOR_BLUE),
                CoreDataSource.REMOTE,
            )
            pumpWithoutAdvancingClock()

            // Frame 0 of cross-fade: disposable loadingPainter must remain alive and active.
            assertFalse(loadingPainter.isDisposed)
            assertEquals(0, loadingPainter.forgottenCount)
            assertTrue(loadingPainter.isAnimationRunning)

            val drawsBeforeMidFade = loadingPainter.drawCount
            mainClock.advanceTimeByFrame()
            awaitIdle()
            mainClock.advanceTimeBy(XFADE_HALF_MS)
            awaitIdle()

            assertFalse(loadingPainter.isDisposed)
            assertEquals(0, loadingPainter.forgottenCount)
            if (drawsAtLoading > 0) {
                assertTrue(loadingPainter.drawCount > drawsBeforeMidFade)
            }

            mainClock.advanceTimeBy(XFADE_SETTLE_MS)
            awaitIdle()
            assertTrue(loadingPainter.isDisposed)
            assertEquals(1, loadingPainter.forgottenCount)
            assertFalse(loadingPainter.isAnimationRunning)
            onNodeWithDefaultContentDescription()
                .assertSuccessRequestState()
                .assertDisplaysImageSize(FULL_W, FULL_H)
        }

    @Test
    fun loadingParameter_withAnimatedPainterAndCrossFade_retainsThroughFadeThenDisposes() =
        runGlideComposeTest(autoAdvanceClock = false) {
            val gate = fakeRequestManager.gate(MODEL_ANIM_LOADING_XFADE, CoreDataSource.REMOTE)
            lateinit var animLoading: AnimatedImagePainter
            val transition =
                CrossFade(
                    durationMillis = XFADE_DURATION_MS,
                    animationSpec = tween(XFADE_DURATION_MS, easing = LinearEasing),
                )

            setContentWithDescription { description ->
                val animScope = rememberCoroutineScope()
                animLoading = remember {
                    AnimatedImagePainter(
                        frameSource =
                            TestPlatformImageFactory.createAnimatedFrameSource(
                                width = FULL_W,
                                height = FULL_H,
                                frameColorsArgb = listOf(COLOR_RED, COLOR_GREEN),
                            ),
                        scope = animScope,
                    )
                }
                GlideImage(
                    model = MODEL_ANIM_LOADING_XFADE,
                    contentDescription = description,
                    modifier = Modifier.size(VIEW_SIZE_DP.dp),
                    loading = placeholder(animLoading),
                    transition = transition,
                )
            }

            advanceUntilRequestIdle()
            gate.awaitStarted()
            assertFalse(animLoading.isDisposed)

            gate.complete(
                TestPlatformImageFactory.createSolid(FULL_W, FULL_H, COLOR_BLUE),
                CoreDataSource.REMOTE,
            )
            pumpWithoutAdvancingClock()
            assertFalse(animLoading.isDisposed)

            mainClock.advanceTimeByFrame()
            awaitIdle()
            mainClock.advanceTimeBy(XFADE_HALF_MS)
            awaitIdle()
            assertFalse(animLoading.isDisposed)

            mainClock.advanceTimeBy(XFADE_SETTLE_MS)
            awaitIdle()
            assertTrue(animLoading.isDisposed)
            onNodeWithDefaultContentDescription()
                .assertSuccessRequestState()
                .assertDisplaysImageSize(FULL_W, FULL_H)
        }

    @Test
    fun loadingParameter_withPlatformPainterAndCrossFade_rendersFrameZeroBeforeDisposing() =
        runGlideComposeTest(autoAdvanceClock = false) {
            val gate = fakeRequestManager.gate(MODEL_PLATFORM_LOADING_XFADE, CoreDataSource.REMOTE)
            val platformLoading =
                TestPlatformImageFactory.createSolid(FULL_W, FULL_H, PixelColors.RED).toPainter()
            val transition =
                CrossFade(
                    durationMillis = XFADE_DURATION_MS,
                    animationSpec = tween(XFADE_DURATION_MS, easing = LinearEasing),
                )

            setContentWithDescription { description ->
                GlideImage(
                    model = MODEL_PLATFORM_LOADING_XFADE,
                    contentDescription = description,
                    modifier = Modifier.size(VIEW_SIZE_DP.dp),
                    loading = placeholder(platformLoading),
                    transition = transition,
                )
            }

            advanceUntilRequestIdle()
            gate.awaitStarted()

            gate.complete(
                TestPlatformImageFactory.createSolid(FULL_W, FULL_H, PixelColors.BLUE),
                CoreDataSource.REMOTE,
            )
            pumpWithoutAdvancingClock()
            mainClock.advanceTimeByFrame()
            awaitIdle()

            // Frame 0 of cross-fade (baseline start frame, progress == 0f) must still render RED
            // from platformLoading instead of blank/transparent from premature disposal.
            if (supportsLiveNodePixelCapture) {
                val frameZeroBitmap = onNodeWithDefaultContentDescription().captureNodeToImage()
                val frameZeroCenter =
                    frameZeroBitmap.readAllPixels().sampleNormalized(frameZeroBitmap, 0.5f, 0.5f)
                assertColorNear(
                    expectedArgb = PixelColors.RED,
                    actualArgb = frameZeroCenter,
                    tolerance = PIXEL_TOLERANCE,
                    label = "CrossFade frame 0 platform loading placeholder",
                )
            }

            mainClock.advanceTimeBy(XFADE_SETTLE_MS)
            awaitIdle()
            onNodeWithDefaultContentDescription()
                .assertSuccessRequestState()
                .assertDisplaysImageSize(FULL_W, FULL_H)
            if (supportsLiveNodePixelCapture) {
                val settledBitmap = onNodeWithDefaultContentDescription().captureNodeToImage()
                val settledCenter =
                    settledBitmap.readAllPixels().sampleNormalized(settledBitmap, 0.5f, 0.5f)
                assertColorNear(
                    expectedArgb = PixelColors.BLUE,
                    actualArgb = settledCenter,
                    tolerance = PIXEL_TOLERANCE,
                    label = "CrossFade settled primary image",
                )
            }
        }

    @Test
    fun coreDefaultConfig_tokensApplyAcrossGlideImageSubcompositionAndPainter() =
        runGlideComposeTest {
            val defaultLoading = TrackingPainter(Size(PLACEHOLDER_DIM, PLACEHOLDER_DIM))
            val defaultError = TrackingPainter(Size(PLACEHOLDER_DIM, PLACEHOLDER_DIM))
            val defaultFallback = TrackingPainter(Size(PLACEHOLDER_DIM, PLACEHOLDER_DIM))
            val nullLoading = TrackingPainter(Size(PLACEHOLDER_DIM, PLACEHOLDER_DIM))
            val nullError = TrackingPainter(Size(PLACEHOLDER_DIM, PLACEHOLDER_DIM))
            val nullFallback = TrackingPainter(Size(PLACEHOLDER_DIM, PLACEHOLDER_DIM))
            val explicitLoading = TrackingPainter(Size(PLACEHOLDER_DIM, PLACEHOLDER_DIM))
            val explicitError = TrackingPainter(Size(PLACEHOLDER_DIM, PLACEHOLDER_DIM))
            val gate = CompletableDeferred<Unit>()
            val core = createTokenTestCore(defaultLoading, defaultError, defaultFallback, gate)
            val nullCore = createTokenTestCore(nullLoading, nullError, nullFallback, gate)
            try {
                val manager =
                    GlideRequestManager(core).withModelOptions(key = "token-scope") {
                        GlideExtraOptions.EMPTY
                    }
                val nullManager = GlideRequestManager(nullCore)
                val painters = CoreDefaultTokenPainters()
                setContent {
                    CoreDefaultTokensScene(
                        manager = manager,
                        nullManager = nullManager,
                        explicitLoading = explicitLoading,
                        explicitError = explicitError,
                        painters = painters,
                    )
                }
                advanceUntilRequestIdle()
                assertEquals(3, defaultLoading.rememberedCount)
                assertEquals(0, defaultLoading.forgottenCount)
                assertEquals(1, explicitLoading.rememberedCount)
                assertEquals(0, defaultError.rememberedCount)
                assertEquals(0, defaultFallback.rememberedCount)
                assertEquals(3, nullFallback.rememberedCount)
                assertEquals(0, nullError.rememberedCount)
                assertIs<RequestState.Loading>(painters.directPrimary?.requestState)
                assertIs<RequestState.Failure>(painters.directNull?.requestState)
                assertIs<RequestState.Loading>(painters.subPrimary?.requestState)
                assertIs<RequestState.Failure>(painters.subNull?.requestState)

                gate.complete(Unit)
                advanceUntilRequestIdle()
                assertEquals(3, defaultLoading.forgottenCount)
                assertEquals(3, defaultError.rememberedCount)
                assertEquals(1, explicitLoading.forgottenCount)
                assertEquals(1, explicitError.rememberedCount)
                assertEquals(0, defaultFallback.rememberedCount)
                assertIs<RequestState.Failure>(painters.directPrimary?.requestState)
                assertIs<RequestState.Failure>(painters.subPrimary?.requestState)
            } finally {
                gate.complete(Unit)
                core.shutdown()
                nullCore.shutdown()
            }
        }
}

private class CoreDefaultTokenPainters {
    var directPrimary: GlidePainter? = null
    var directNull: GlidePainter? = null
    var subPrimary: GlidePainter? = null
    var subNull: GlidePainter? = null
}

@Composable
private fun CoreDefaultTokensScene(
    manager: GlideRequestManager,
    nullManager: GlideRequestManager,
    explicitLoading: Painter,
    explicitError: Painter,
    painters: CoreDefaultTokenPainters,
) {
    Column {
        CoreDefaultGlideImageTokens(manager, nullManager, explicitLoading, explicitError)
        CoreDefaultPainterAndSubcompositionTokens(manager, nullManager, painters)
    }
}

@Composable
private fun CoreDefaultGlideImageTokens(
    manager: GlideRequestManager,
    nullManager: GlideRequestManager,
    explicitLoading: Painter,
    explicitError: Painter,
) {
    GlideImage(
        model = MODEL_TOKEN_PRIMARY,
        contentDescription = DESC_TOKEN_PRIMARY,
        modifier = Modifier.size(VIEW_SIZE_DP.dp),
        requestManager = manager,
    )
    GlideImage(
        model = null,
        contentDescription = DESC_TOKEN_NULL,
        modifier = Modifier.size(VIEW_SIZE_DP.dp),
        requestManager = nullManager,
    )
    GlideImage(
        model = MODEL_TOKEN_PRIMARY,
        contentDescription = DESC_TOKEN_OVERRIDE,
        modifier = Modifier.size(VIEW_SIZE_DP.dp),
        loading = placeholder(explicitLoading),
        failure = placeholder(explicitError),
        requestManager = manager,
    )
    GlideImage(
        model = MODEL_TOKEN_PRIMARY,
        contentDescription = DESC_TOKEN_NULL_OVERRIDE,
        modifier = Modifier.size(VIEW_SIZE_DP.dp),
        loading = placeholder(null as Painter?),
        failure = placeholder(null as Painter?),
        requestManager = manager,
    )
}

@Composable
private fun CoreDefaultPainterAndSubcompositionTokens(
    manager: GlideRequestManager,
    nullManager: GlideRequestManager,
    painters: CoreDefaultTokenPainters,
) {
    painters.directPrimary =
        rememberGlidePainter(
            model = MODEL_TOKEN_PRIMARY,
            requestManager = manager,
            options = glideRequestOptions { override(FULL_W, FULL_H) },
        )
    painters.directNull = rememberGlidePainter(model = null, requestManager = nullManager)
    GlideSubcomposition(
        model = MODEL_TOKEN_PRIMARY,
        modifier = Modifier.size(VIEW_SIZE_DP.dp),
        requestManager = manager,
    ) {
        painters.subPrimary = painter as? GlidePainter
        Image(painter = painter, contentDescription = null, modifier = Modifier.fillMaxSize())
    }
    GlideSubcomposition(
        model = null,
        modifier = Modifier.size(VIEW_SIZE_DP.dp),
        requestManager = nullManager,
    ) {
        painters.subNull = painter as? GlidePainter
        Image(painter = painter, contentDescription = null, modifier = Modifier.fillMaxSize())
    }
}

// --- Shared Test Helpers ---

private fun verifyGatedLoadingPlaceholder(
    model: String,
    loading: Placeholder? = null,
    expectedPlaceholder: Painter?,
    requestBuilderTransform: GlideRequestBuilderTransform = { it },
) = runGlideComposeTest {
    val gate = fakeRequestManager.gate(model)
    val transitionRecorder = CapturingTransitionFactory()
    setContentWithDescription { description ->
        GlideImage(
            model = model,
            contentDescription = description,
            modifier = Modifier.size(VIEW_SIZE_DP.dp),
            loading = loading,
            transition = transitionRecorder,
            requestBuilderTransform = requestBuilderTransform,
        )
    }
    advanceUntilRequestIdle()
    gate.awaitStarted()
    onNodeWithDefaultContentDescription().assertLoadingRequestState().assertNoImage()

    gate.complete(TestPlatformImageFactory.createSolid(FULL_W, FULL_H, COLOR_GREEN))
    advanceUntilRequestIdle()
    if (expectedPlaceholder == null) {
        assertNull(transitionRecorder.lastPlaceholder)
    } else {
        assertEquals(expectedPlaceholder, transitionRecorder.lastPlaceholder)
    }
    onNodeWithDefaultContentDescription()
        .assertSuccessRequestState()
        .assertDisplaysImageSize(FULL_W, FULL_H)
}

private fun verifyGatedLoadingOverridesSuppressed(
    model: String,
    loading: Placeholder,
    expectedPlaceholder: Painter?,
) = runGlideComposeTest {
    val gate = fakeRequestManager.gate(model)
    val suppressed = TrackingPainter(Size(PLACEHOLDER_DIM, PLACEHOLDER_DIM))
    val transitionRecorder = CapturingTransitionFactory()
    setContentWithDescription { description ->
        GlideImage(
            model = model,
            contentDescription = description,
            modifier = Modifier.size(VIEW_SIZE_DP.dp),
            loading = loading,
            transition = transitionRecorder,
            requestBuilderTransform = { it.requestConfig { placeholder(suppressed) } },
        )
    }
    advanceUntilRequestIdle()
    gate.awaitStarted()
    assertEquals(0, suppressed.rememberedCount)

    gate.complete(TestPlatformImageFactory.createSolid(FULL_W, FULL_H, COLOR_BLUE))
    advanceUntilRequestIdle()
    if (expectedPlaceholder == null) {
        assertNull(transitionRecorder.lastPlaceholder)
    } else {
        assertEquals(expectedPlaceholder, transitionRecorder.lastPlaceholder)
    }
    assertEquals(0, suppressed.rememberedCount)
}

private fun verifyGatedLoadingPainterLifecycle(
    model: String,
    loadingProvider: ((Painter) -> Placeholder)? = null,
    requestBuilderTransform: (Painter) -> GlideRequestBuilderTransform = { { builder -> builder } },
) = runGlideComposeTest {
    val gate = fakeRequestManager.gate(model)
    val tracking = TrackingPainter(Size(PLACEHOLDER_DIM, PLACEHOLDER_DIM))
    setContentWithDescription { description ->
        GlideImage(
            model = model,
            contentDescription = description,
            modifier = Modifier.size(VIEW_SIZE_DP.dp),
            loading = loadingProvider?.invoke(tracking),
            requestBuilderTransform = requestBuilderTransform(tracking),
        )
    }
    advanceUntilRequestIdle()
    gate.awaitStarted()
    assertEquals(1, tracking.rememberedCount)
    assertEquals(0, tracking.forgottenCount)
    onNodeWithDefaultContentDescription().assertLoadingRequestState().assertNoImage()

    gate.complete(TestPlatformImageFactory.createSolid(FULL_W, FULL_H, COLOR_BLUE))
    advanceUntilRequestIdle()
    assertEquals(1, tracking.forgottenCount)
    onNodeWithDefaultContentDescription().assertDisplaysImageSize(FULL_W, FULL_H)
}

private fun verifyGatedLoadingComposable(
    model: String,
    suppressTransformPlaceholder: Boolean = false,
) = runGlideComposeTest {
    val gate = fakeRequestManager.gate(model)
    val suppressed = TrackingPainter(Size(PLACEHOLDER_DIM, PLACEHOLDER_DIM))
    setContentWithDescription { description ->
        GlideImage(
            model = model,
            contentDescription = description,
            modifier = Modifier.size(VIEW_SIZE_DP.dp),
            loading = placeholder { ComposableTagBox(LOADING_COMPOSABLE_TAG) },
            requestBuilderTransform = {
                if (suppressTransformPlaceholder) {
                    it.requestConfig { placeholder(suppressed) }
                } else {
                    it
                }
            },
        )
    }
    advanceUntilRequestIdle()
    gate.awaitStarted()
    onNodeWithTag(LOADING_COMPOSABLE_TAG).assertIsDisplayed()
    onNodeWithDefaultContentDescription().assertLoadingRequestState().assertNoImage()
    assertEquals(0, suppressed.rememberedCount)
    assertEquals(0, suppressed.drawCount)

    gate.complete(TestPlatformImageFactory.createSolid(FULL_W, FULL_H, COLOR_BLUE))
    advanceUntilRequestIdle()
    onNodeWithTag(LOADING_COMPOSABLE_TAG).assertDoesNotExist()
    if (suppressTransformPlaceholder) {
        assertEquals(0, suppressed.drawCount)
    }
    onNodeWithDefaultContentDescription().assertDisplaysImageSize(FULL_W, FULL_H)
}

private fun verifyFailureColorRendered(
    model: String,
    directModel: String,
    expectedColor: Color,
    failure: Placeholder? = null,
    directFailurePainter: Painter? = null,
    suppressSuppressedErrorPainter: Boolean = false,
    requestBuilderTransform: GlideRequestBuilderTransform = { it },
) = runGlideComposeTest {
    val gate = fakeRequestManager.gate(model)
    val suppressed = TrackingPainter(Size(PLACEHOLDER_DIM, PLACEHOLDER_DIM))
    val effectiveTransform: GlideRequestBuilderTransform = {
        val base = requestBuilderTransform(it)
        if (suppressSuppressedErrorPainter) base.requestConfig { error(suppressed) } else base
    }
    lateinit var directPainter: GlidePainter
    fakeRequestManager.fail(directModel)

    setContentWithDescription { description ->
        GlideImage(
            model = model,
            contentDescription = description,
            modifier = Modifier.size(VIEW_SIZE_DP.dp),
            failure = failure,
            requestBuilderTransform = effectiveTransform,
        )
        directPainter =
            rememberGlidePainter(
                model = directModel,
                failure = directFailurePainter,
                options = glideRequestOptions { override(FULL_W, FULL_H) },
                requestBuilderTransform = effectiveTransform,
            )
    }

    advanceUntilRequestIdle()
    gate.awaitStarted()
    gate.fail(IllegalStateException("Failure for $model"))
    advanceUntilRequestIdle()

    assertEquals(0, suppressed.rememberedCount)
    onNodeWithDefaultContentDescription().assertFailureRequestState().assertNoImage()
    val rendered = renderPainterCenterPixel(directPainter)
    assertTrue(
        rendered == expectedColor,
        "Expected rendered error pixel $expectedColor, got $rendered",
    )
}

private fun verifyGatedFailurePainterLifecycle(
    model: String,
    failureProvider: ((Painter) -> Placeholder)? = null,
    requestBuilderTransform: (Painter) -> GlideRequestBuilderTransform = { { builder -> builder } },
) = runGlideComposeTest {
    val gate = fakeRequestManager.gate(model)
    val tracking = TrackingPainter(Size(PLACEHOLDER_DIM, PLACEHOLDER_DIM))
    setContentWithDescription { description ->
        GlideImage(
            model = model,
            contentDescription = description,
            modifier = Modifier.size(VIEW_SIZE_DP.dp),
            failure = failureProvider?.invoke(tracking),
            requestBuilderTransform = requestBuilderTransform(tracking),
        )
    }
    advanceUntilRequestIdle()
    gate.awaitStarted()
    assertEquals(0, tracking.rememberedCount)

    gate.fail(IllegalStateException("Failure for $model"))
    advanceUntilRequestIdle()
    assertEquals(1, tracking.rememberedCount)
    onNodeWithDefaultContentDescription().assertFailureRequestState().assertNoImage()
}

private fun verifyGatedFailureComposable(
    model: String,
    includeLoadingComposable: Boolean = false,
    suppressTransformError: Boolean = false,
) = runGlideComposeTest {
    val gate = fakeRequestManager.gate(model)
    val suppressed = TrackingPainter(Size(PLACEHOLDER_DIM, PLACEHOLDER_DIM))
    setContentWithDescription { description ->
        GlideImage(
            model = model,
            contentDescription = description,
            modifier = Modifier.size(VIEW_SIZE_DP.dp),
            loading =
                if (includeLoadingComposable) {
                    placeholder { ComposableTagBox(LOADING_COMPOSABLE_TAG) }
                } else {
                    null
                },
            failure = placeholder { ComposableTagBox(FAILURE_COMPOSABLE_TAG) },
            requestBuilderTransform = {
                if (suppressTransformError) it.requestConfig { error(suppressed) } else it
            },
        )
    }
    advanceUntilRequestIdle()
    gate.awaitStarted()
    if (includeLoadingComposable) {
        onNodeWithTag(LOADING_COMPOSABLE_TAG).assertIsDisplayed()
    }

    gate.fail(IllegalStateException("Failure for $model"))
    advanceUntilRequestIdle()
    onNodeWithTag(LOADING_COMPOSABLE_TAG).assertDoesNotExist()
    onNodeWithTag(FAILURE_COMPOSABLE_TAG).assertIsDisplayed()
    assertEquals(0, suppressed.rememberedCount)
    onNodeWithDefaultContentDescription().assertFailureRequestState().assertNoImage()
}

private fun GlideComposeTestScope.gateThumbnailPair(
    thumbModel: String,
    fullModel: String,
    thumbGate: ControlledLoadGate,
    fullGate: ControlledLoadGate,
) {
    fakeRequestManager.setBehavior(
        thumbModel,
        FakeRequestBehavior.Gated(thumbGate, CoreDataSource.DATA_DISK_CACHE),
    )
    fakeRequestManager.setBehavior(
        fullModel,
        FakeRequestBehavior.Gated(fullGate, CoreDataSource.REMOTE),
    )
}

private fun GlideComposeTestScope.renderPainterCenterPixel(painter: Painter): Color {
    val canvas = ColorRecordingCanvas()
    CanvasDrawScope().draw(
        density = density,
        layoutDirection = LayoutDirection.Ltr,
        canvas = canvas,
        size = Size(OFFSCREEN_PX.toFloat(), OFFSCREEN_PX.toFloat()),
    ) {
        with(painter) { draw(size) }
    }
    return canvas.lastRectColor
}

private class ColorRecordingCanvas : Canvas {
    var lastRectColor: Color = Color.Unspecified

    override fun save() = Unit

    override fun restore() = Unit

    override fun saveLayer(bounds: Rect, paint: Paint) = Unit

    override fun translate(dx: Float, dy: Float) = Unit

    override fun scale(sx: Float, sy: Float) = Unit

    override fun rotate(degrees: Float) = Unit

    override fun skew(sx: Float, sy: Float) = Unit

    override fun concat(matrix: Matrix) = Unit

    override fun clipRect(left: Float, top: Float, right: Float, bottom: Float, clipOp: ClipOp) =
        Unit

    override fun clipPath(path: Path, clipOp: ClipOp) = Unit

    override fun drawLine(p1: Offset, p2: Offset, paint: Paint) = Unit

    override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) {
        lastRectColor = paint.color
    }

    override fun drawRoundRect(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radiusX: Float,
        radiusY: Float,
        paint: Paint,
    ) = Unit

    override fun drawOval(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) = Unit

    override fun drawCircle(center: Offset, radius: Float, paint: Paint) = Unit

    override fun drawArc(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        startAngle: Float,
        sweepAngle: Float,
        useCenter: Boolean,
        paint: Paint,
    ) = Unit

    override fun drawPath(path: Path, paint: Paint) = Unit

    override fun drawImage(image: ImageBitmap, topLeftOffset: Offset, paint: Paint) = Unit

    override fun drawImageRect(
        image: ImageBitmap,
        srcOffset: IntOffset,
        srcSize: IntSize,
        dstOffset: IntOffset,
        dstSize: IntSize,
        paint: Paint,
    ) = Unit

    override fun drawPoints(pointMode: PointMode, points: List<Offset>, paint: Paint) = Unit

    override fun drawRawPoints(pointMode: PointMode, points: FloatArray, paint: Paint) = Unit

    override fun drawVertices(vertices: Vertices, blendMode: BlendMode, paint: Paint) = Unit

    override fun enableZ() = Unit

    override fun disableZ() = Unit
}

@androidx.compose.runtime.Composable
private fun ComposableTagBox(tag: String) {
    Box(modifier = Modifier.fillMaxSize().testTag(tag))
}

private class CapturingTransitionFactory : Transition.Factory {
    var lastPlaceholder: Painter? = null

    override fun build(): Transition =
        object : Transition {
            override fun createPainter(
                placeholder: Painter?,
                target: Painter,
                dataSource: CoreDataSource,
                scope: CoroutineScope,
            ): Painter {
                lastPlaceholder = placeholder
                return target
            }
        }
}

private class TrackingPainter(override val intrinsicSize: Size) : Painter(), RememberObserver {
    var rememberedCount: Int = 0
    var forgottenCount: Int = 0
    var abandonedCount: Int = 0
    var drawCount: Int = 0

    override fun DrawScope.onDraw() {
        drawCount++
    }

    override fun onRemembered() {
        rememberedCount++
    }

    override fun onForgotten() {
        forgottenCount++
    }

    override fun onAbandoned() {
        abandonedCount++
    }
}

private class DisposableObserverLoadingPainter(override val intrinsicSize: Size) :
    Painter(), RememberObserver, GlideAnimatablePainter {
    var rememberedCount: Int = 0
    var forgottenCount: Int = 0
    var abandonedCount: Int = 0
    var drawCount: Int = 0
    var isDisposed: Boolean = false
    override var isAnimationRunning: Boolean = false
        private set

    override fun DrawScope.onDraw() {
        assertFalse(isDisposed, "Disposed loading painter must not be drawn")
        drawCount++
    }

    override fun onRemembered() {
        assertFalse(isDisposed, "Disposed loading painter must not be re-remembered")
        rememberedCount++
        startAnimation()
    }

    override fun onForgotten() {
        isDisposed = true
        forgottenCount++
        stopAnimation()
    }

    override fun onAbandoned() {
        isDisposed = true
        abandonedCount++
        stopAnimation()
    }

    override fun startAnimation() {
        assertFalse(isDisposed, "Disposed loading painter must not startAnimation()")
        isAnimationRunning = true
    }

    override fun stopAnimation() {
        isAnimationRunning = false
    }
}

private suspend fun GlideComposeTestScope.pumpWithoutAdvancingClock() {
    repeat(PUMP_PASSES) {
        fakeRequestManager.awaitIdle()
        yield()
        awaitIdle()
    }
}

private const val VIEW_SIZE_DP = 40
private const val OFFSCREEN_PX = 4
private const val PLACEHOLDER_DIM = 16f
private const val THUMB_W = 20
private const val THUMB_H = 15
private const val FULL_W = 80
private const val FULL_H = 60
private const val XFADE_DURATION_MS = 200
private const val XFADE_HALF_MS = 100L
private const val XFADE_SETTLE_MS = 300L
private const val PUMP_PASSES = 3
private const val PIXEL_TOLERANCE = 4

private const val COLOR_RED = 0xFFFF0000.toInt()
private const val COLOR_GREEN = 0xFF00FF00.toInt()
private const val COLOR_BLUE = 0xFF0000FF.toInt()
private const val COLOR_GRAY = 0xFF888888.toInt()

private const val LOADING_COMPOSABLE_TAG = "loading-composable-tag"
private const val FAILURE_COMPOSABLE_TAG = "failure-composable-tag"
private const val DESC_PRESERVE_THUMB = "preserve-thumb-desc"
private const val DESC_OVERRIDE_THUMB = "override-thumb-desc"

private const val MODEL_PLACEHOLDER_1 = "ph://1"
private const val MODEL_PLACEHOLDER_2 = "ph://2"
private const val MODEL_PLACEHOLDER_3 = "ph://3"
private const val MODEL_PLACEHOLDER_4 = "ph://4"
private const val MODEL_PLACEHOLDER_5 = "ph://5"
private const val MODEL_PLACEHOLDER_6 = "ph://6"
private const val MODEL_PLACEHOLDER_7 = "ph://7"
private const val MODEL_PLACEHOLDER_8 = "ph://8"
private const val MODEL_PLACEHOLDER_9 = "ph://9"
private const val MODEL_PLACEHOLDER_10 = "ph://10"
private const val MODEL_PLACEHOLDER_XFADE = "ph://xfade"
private const val MODEL_ANIM_LOADING_XFADE = "ph://anim-xfade"
private const val MODEL_PLATFORM_LOADING_XFADE = "ph://platform-xfade"

private const val MODEL_ERROR_1 = "err://1"
private const val MODEL_ERROR_1_DIRECT = "err://1-direct"
private const val MODEL_ERROR_2 = "err://2"
private const val MODEL_ERROR_3 = "err://3"
private const val MODEL_ERROR_3_DIRECT = "err://3-direct"
private const val MODEL_ERROR_4 = "err://4"
private const val MODEL_ERROR_5 = "err://5"
private const val MODEL_ERROR_6 = "err://6"
private const val MODEL_ERROR_7 = "err://7"
private const val MODEL_ERROR_7_DIRECT = "err://7-direct"
private const val MODEL_ERROR_8 = "err://8"
private const val MODEL_ERROR_9 = "err://9"
private const val MODEL_ERROR_10 = "err://10"

private const val MODEL_THUMB_IMM = "thumb://imm"
private const val MODEL_FULL_IMM = "full://imm"
private const val MODEL_THUMB_ORDERED = "thumb://ordered"
private const val MODEL_FULL_ORDERED = "full://ordered"
private const val MODEL_THUMB_OUT_OF_ORDER = "thumb://out-of-order"
private const val MODEL_FULL_OUT_OF_ORDER = "full://out-of-order"
private const val MODEL_THUMB_PRESERVE = "thumb://preserve"
private const val MODEL_FULL_FAIL_PRESERVE = "full://fail-preserve"
private const val MODEL_THUMB_OVERRIDE = "thumb://override"
private const val MODEL_FULL_FAIL_OVERRIDE = "full://fail-override"
private const val MODEL_TOKEN_PRIMARY = "token://primary"
private const val DESC_TOKEN_PRIMARY = "desc-token-primary"
private const val DESC_TOKEN_NULL = "desc-token-null"
private const val DESC_TOKEN_OVERRIDE = "desc-token-override"
private const val DESC_TOKEN_NULL_OVERRIDE = "desc-token-null-override"

private fun createTokenTestCore(
    defaultLoading: Painter,
    defaultError: Painter,
    defaultFallback: Painter,
    gate: CompletableDeferred<Unit>,
): GlideCore {
    val sampleImage = TestPlatformImageFactory.createSolid(FULL_W, FULL_H, COLOR_BLUE)
    val defaultCfg =
        RequestConfig.builder()
            .placeholder(defaultLoading)
            .error(defaultError)
            .fallback(defaultFallback)
            .build()
    return GlideCore.builder()
        .defaultRequestConfig(defaultCfg)
        .dispatchers(
            GlideDispatchers(
                diskDispatcher = Dispatchers.Unconfined,
                sourceDispatcher = Dispatchers.Unconfined,
                sourceUnlimitedDispatcher = Dispatchers.Unconfined,
                animationDispatcher = Dispatchers.Unconfined,
            )
        )
        .mainFrameScheduler { action -> action() }
        .components {
            (typeHierarchy as? MutableTypeHierarchy)?.registerSubtype(
                sampleImage::class,
                PlatformImage::class,
            )
            append(String::class, String::class, TokenGatedLoaderFactory(gate))
            append(
                String::class,
                PlatformImage::class,
                object : CoreResourceDecoder<String, PlatformImage> {
                    override fun handles(source: String, options: CoreOptions): Boolean = true

                    override fun decode(
                        source: String,
                        width: Int,
                        height: Int,
                        options: CoreOptions,
                    ): CoreResource<PlatformImage> =
                        object : CoreResource<PlatformImage> {
                            override val resourceClass: KClass<PlatformImage> = PlatformImage::class
                            override val size: Int = sampleImage.byteSize

                            override fun get(): PlatformImage = sampleImage

                            override fun recycle() = Unit
                        }
                },
            )
        }
        .build()
}

private class TokenGatedLoaderFactory(private val gate: CompletableDeferred<Unit>) :
    CoreModelLoaderFactory<String, String> {
    override fun build(multiFactory: CoreMultiModelLoaderFactory): CoreModelLoader<String, String> =
        object : CoreModelLoader<String, String> {
            override fun handles(model: String): Boolean = true

            override fun buildLoadData(
                model: String,
                width: Int,
                height: Int,
                options: CoreOptions,
            ): CoreModelLoader.LoadData<String> =
                CoreModelLoader.LoadData(
                    sourceKey = CoreObjectKey(model),
                    fetcher =
                        object : CoreDataFetcher<String> {
                            private var handle: DisposableHandle? = null
                            override val dataClass: KClass<String> = String::class
                            override val dataSource: CoreDataSource = CoreDataSource.REMOTE

                            override fun loadData(
                                priority: CorePriority,
                                callback: CoreDataFetcher.DataCallback<in String>,
                            ) {
                                handle =
                                    gate.invokeOnCompletion {
                                        callback.onLoadFailed(
                                            IllegalStateException("Gated token test fail")
                                        )
                                    }
                            }

                            override fun cleanup() {
                                handle?.dispose()
                                handle = null
                            }

                            override fun cancel() {
                                handle?.dispose()
                                handle = null
                            }
                        },
                )
        }

    override fun teardown() = Unit
}
