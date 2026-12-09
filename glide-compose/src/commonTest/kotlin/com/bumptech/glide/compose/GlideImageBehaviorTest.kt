@file:OptIn(ExperimentalTestApi::class)
@file:Suppress("TooManyFunctions")

package com.bumptech.glide.compose

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.test.Constants
import com.bumptech.glide.compose.test.FakeRequestBehavior
import com.bumptech.glide.compose.test.GlideComposeTestScope
import com.bumptech.glide.compose.test.TestPlatformImageFactory
import com.bumptech.glide.compose.test.assertDataSource
import com.bumptech.glide.compose.test.assertDisplaysImageSize
import com.bumptech.glide.compose.test.assertHasImageRole
import com.bumptech.glide.compose.test.assertLoadingRequestState
import com.bumptech.glide.compose.test.assertNoImage
import com.bumptech.glide.compose.test.assertSuccessRequestState
import com.bumptech.glide.compose.test.onNodeWithDefaultContentDescription
import com.bumptech.glide.compose.test.runGlideComposeTest
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideCoreModule
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreEncodeStrategy
import com.bumptech.glide.core.load.CoreEncoder
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOption
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.CoreResourceEncoder
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.KeyDigest
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.cache.CoreDiskCache
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy
import com.bumptech.glide.core.registry.MutableTypeHierarchy
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource

abstract class GlideImageBehaviorTest {
    @Test
    fun zeroWidthFillBounds_doesNotCrash() = runGlideComposeTest {
        setContent {
            GlideImage(
                model = null,
                contentDescription = null,
                modifier =
                    Modifier.width(0.dp)
                        .heightIn(0.dp, MAX_FILL_BOUNDS_HEIGHT_DP.dp)
                        .testTag(ZERO_WIDTH_TAG),
                contentScale = ContentScale.FillBounds,
                loading = placeholder(ColorPainter(Color.Gray)),
            )
        }

        advanceUntilRequestIdle()
        onNodeWithTag(ZERO_WIDTH_TAG).assertExists().assertNoImage()
    }

    @Test
    fun noModifierSize_loadsWithSizeOriginalAndDisplaysImage() = runGlideComposeTest {
        val image = TestPlatformImageFactory.createSolid(IMG_W, IMG_H, COLOR_BLUE)
        fakeRequestManager.succeed(MODEL_NO_MODIFIER, image, CoreDataSource.LOCAL)

        setContentWithDescription { description ->
            Box(modifier = Modifier.wrapContentSize(unbounded = true)) {
                GlideImage(model = MODEL_NO_MODIFIER, contentDescription = description)
            }
        }

        advanceUntilRequestIdle()
        onNodeWithDefaultContentDescription()
            .assertHasImageRole()
            .assertDisplaysImageSize(IMG_W, IMG_H)
            .assertSuccessRequestState()
            .assertDataSource(CoreDataSource.LOCAL)

        val recorded = fakeRequestManager.requestsFor(MODEL_NO_MODIFIER).single()
        assertEquals(GlideSize(CoreTarget.SIZE_ORIGINAL, CoreTarget.SIZE_ORIGINAL), recorded.size)
    }

    @Test
    fun withSizeLargerThanImage_noUpscaleTransformSet_doesNotUpscaleImage() = runGlideComposeTest {
        val containerPx = with(density) { LARGE_VIEW_DP.dp.roundToPx() }
        val smallImage = TestPlatformImageFactory.createSolid(SMALL_W, SMALL_H, COLOR_GREEN)
        fakeRequestManager.succeed(MODEL_NO_UPSCALE, smallImage, CoreDataSource.LOCAL)

        setContentWithDescription { description ->
            GlideImage(
                model = MODEL_NO_UPSCALE,
                contentDescription = description,
                modifier = Modifier.size(LARGE_VIEW_DP.dp, LARGE_VIEW_DP.dp),
            )
        }

        advanceUntilRequestIdle()
        onNodeWithDefaultContentDescription()
            .assertDisplaysImageSize(SMALL_W, SMALL_H)
            .assertSuccessRequestState()

        val recorded = fakeRequestManager.requestsFor(MODEL_NO_UPSCALE).single()
        assertEquals(GlideSize(containerPx, containerPx), recorded.size)
        assertEquals(
            CoreDownsampleStrategy.CENTER_INSIDE,
            recorded.config.options.get(CoreDownsampleStrategy.OPTION),
        )
    }

    @Test
    fun withSizeLargerThanImage_upscaleTransformSet_upscalesImage() = runGlideComposeTest {
        val containerPx = with(density) { LARGE_VIEW_DP.dp.roundToPx() }
        val smallImage = TestPlatformImageFactory.createSolid(SMALL_W, SMALL_H, COLOR_GREEN)
        fakeRequestManager.succeed(MODEL_UPSCALE, smallImage, CoreDataSource.LOCAL)
        val upscaler = UpscaleToRequestedSizeTransformation()

        setContentWithDescription { description ->
            GlideImage(
                model = MODEL_UPSCALE,
                contentDescription = description,
                modifier = Modifier.size(LARGE_VIEW_DP.dp, LARGE_VIEW_DP.dp),
                requestBuilderTransform = {
                    it.fitCenter().transform(PlatformImage::class, upscaler)
                },
            )
        }

        advanceUntilRequestIdle()
        onNodeWithDefaultContentDescription()
            .assertDisplaysImageSize(containerPx, containerPx)
            .assertSuccessRequestState()

        val recorded = fakeRequestManager.requestsFor(MODEL_UPSCALE).single()
        assertEquals(GlideSize(containerPx, containerPx), recorded.size)
        assertEquals(
            CoreDownsampleStrategy.FIT_CENTER,
            recorded.config.options.get(CoreDownsampleStrategy.OPTION),
        )
    }

    @Test
    fun withChangingModel_refreshesDisplayedImage() = runGlideComposeTest {
        val firstImage = TestPlatformImageFactory.createSolid(SMALL_W, SMALL_H, COLOR_RED)
        val secondImage = TestPlatformImageFactory.createSolid(ALT_W, ALT_H, COLOR_BLUE)
        fakeRequestManager.succeed(MODEL_SWAP_FIRST, firstImage, CoreDataSource.LOCAL)
        fakeRequestManager.succeed(MODEL_SWAP_SECOND, secondImage, CoreDataSource.REMOTE)

        setContentWithDescription { description ->
            var activeModel by remember { mutableStateOf(MODEL_SWAP_FIRST) }
            Column {
                BasicText(
                    text = SWAP_ACTION_TEXT,
                    modifier = Modifier.clickable { activeModel = MODEL_SWAP_SECOND },
                )
                GlideImage(
                    model = activeModel,
                    contentDescription = description,
                    modifier = Modifier.size(VIEW_SIZE_DP.dp),
                )
            }
        }

        advanceUntilRequestIdle()
        onNodeWithDefaultContentDescription()
            .assertDisplaysImageSize(SMALL_W, SMALL_H)
            .assertDataSource(CoreDataSource.LOCAL)

        onNodeWithText(SWAP_ACTION_TEXT).performClick()
        advanceUntilRequestIdle()

        onNodeWithDefaultContentDescription()
            .assertDisplaysImageSize(ALT_W, ALT_H)
            .assertDataSource(CoreDataSource.REMOTE)
    }

    @Test
    fun zeroAndNegativeDimensions_doNotStartLoad() = runGlideComposeTest {
        val image = TestPlatformImageFactory.createSolid(IMG_W, IMG_H, COLOR_BLUE)
        fakeRequestManager.succeed(MODEL_ZERO_SIZE, image)
        fakeRequestManager.succeed(MODEL_NEGATIVE_SIZE, image)
        fakeRequestManager.succeed(MODEL_ZERO_WIDTH, image)
        fakeRequestManager.succeed(MODEL_ZERO_HEIGHT, image)

        setContent {
            Box(modifier = Modifier.size(0.dp)) {
                GlideImage(model = MODEL_ZERO_SIZE, contentDescription = DESC_ZERO_SIZE)
            }
            Box(modifier = Modifier.size((-NEGATIVE_SIZE_DP).dp)) {
                GlideImage(model = MODEL_NEGATIVE_SIZE, contentDescription = DESC_NEGATIVE_SIZE)
            }
            Box(modifier = Modifier.size(0.dp, VALID_STEP_A_DP.dp)) {
                GlideImage(model = MODEL_ZERO_WIDTH, contentDescription = DESC_ZERO_WIDTH)
            }
            Box(modifier = Modifier.size(VALID_STEP_A_DP.dp, 0.dp)) {
                GlideImage(model = MODEL_ZERO_HEIGHT, contentDescription = DESC_ZERO_HEIGHT)
            }
        }

        advanceUntilRequestIdle()
        assertTrue(fakeRequestManager.recordedRequests.isEmpty())
        for (desc in
            listOf(DESC_ZERO_SIZE, DESC_NEGATIVE_SIZE, DESC_ZERO_WIDTH, DESC_ZERO_HEIGHT)) {
            onNodeWithContentDescription(desc).assertLoadingRequestState().assertNoImage()
        }
    }

    @Test
    fun zeroSize_thenValidSize_startsLoadWithValidSize() = runGlideComposeTest {
        val validPx = with(density) { VALID_STEP_A_DP.dp.roundToPx() }
        val loaded = TestPlatformImageFactory.createSolid(validPx, validPx, COLOR_GREEN)
        fakeRequestManager.succeed(MODEL_ZERO_TO_VALID, loaded)

        setContentWithDescription { description ->
            var currentSize by remember { mutableStateOf(0.dp) }
            Column {
                BasicText(
                    text = SWAP_ACTION_TEXT,
                    modifier = Modifier.clickable { currentSize = VALID_STEP_A_DP.dp },
                )
                Box(modifier = Modifier.size(currentSize)) {
                    GlideImage(model = MODEL_ZERO_TO_VALID, contentDescription = description)
                }
            }
        }

        advanceUntilRequestIdle()
        assertTrue(fakeRequestManager.requestsFor(MODEL_ZERO_TO_VALID).isEmpty())
        onNodeWithDefaultContentDescription().assertNoImage()

        onNodeWithText(SWAP_ACTION_TEXT).performClick()
        advanceUntilRequestIdle()

        onNodeWithDefaultContentDescription()
            .assertDisplaysImageSize(validPx, validPx)
            .assertSuccessRequestState()
        assertEquals(
            GlideSize(validPx, validPx),
            fakeRequestManager.requestsFor(MODEL_ZERO_TO_VALID).single().size,
        )
    }

    @Test
    fun zeroSize_thenMultipleValidSizes_startsLoadWithFirstValidSize() = runGlideComposeTest {
        val firstValidPx = with(density) { VALID_STEP_A_DP.dp.roundToPx() }
        val loaded = TestPlatformImageFactory.createSolid(firstValidPx, firstValidPx, COLOR_BLUE)
        fakeRequestManager.succeed(MODEL_MULTI_VALID_SIZES, loaded)
        var boxSize by mutableStateOf(0.dp)

        setContentWithDescription { description ->
            Box(modifier = Modifier.size(boxSize)) {
                GlideImage(model = MODEL_MULTI_VALID_SIZES, contentDescription = description)
            }
        }

        advanceUntilRequestIdle()
        assertTrue(fakeRequestManager.requestsFor(MODEL_MULTI_VALID_SIZES).isEmpty())

        val validSteps: List<Dp> =
            listOf(VALID_STEP_A_DP.dp, VALID_STEP_B_DP.dp, VALID_STEP_C_DP.dp, VALID_STEP_D_DP.dp)
        for (step in validSteps) {
            boxSize = step
            advanceUntilRequestIdle()
        }

        onNodeWithDefaultContentDescription()
            .assertDisplaysImageSize(firstValidPx, firstValidPx)
            .assertSuccessRequestState()
        val recorded = fakeRequestManager.requestsFor(MODEL_MULTI_VALID_SIZES).single()
        assertEquals(GlideSize(firstValidPx, firstValidPx), recorded.size)
    }

    @Test
    fun withSuccessfulResource_firesOnSuccessAndOnStateOncePerRequest() = runGlideComposeTest {
        val loaded = TestPlatformImageFactory.createSolid(IMG_W, IMG_H, COLOR_GREEN)
        fakeRequestManager.succeed(MODEL_SINGLE_CALLBACK, loaded, CoreDataSource.REMOTE)

        var stateLoadingCount = 0
        var stateSuccessCount = 0
        var onSuccessCount = 0
        var onErrorCount = 0
        var recompositionTick by mutableStateOf(0)

        setContentWithDescription { description ->
            val currentTick = recompositionTick
            Column {
                BasicText(text = "tick=$currentTick")
                GlideImage(
                    model = MODEL_SINGLE_CALLBACK,
                    contentDescription = description,
                    modifier = Modifier.size(VIEW_SIZE_DP.dp),
                    onState = { state ->
                        when (state) {
                            is RequestState.Loading -> stateLoadingCount++
                            is RequestState.Success -> stateSuccessCount++
                            is RequestState.Failure -> onErrorCount++
                        }
                    },
                    onSuccess = { onSuccessCount++ },
                    onError = { onErrorCount++ },
                )
            }
        }

        advanceUntilRequestIdle()
        assertEquals(1, stateLoadingCount)
        assertEquals(1, stateSuccessCount)
        assertEquals(1, onSuccessCount)
        assertEquals(0, onErrorCount)

        // Parent recomposition with fresh lambda identities must not re-fire or restart.
        recompositionTick++
        advanceUntilRequestIdle()

        assertEquals(1, stateLoadingCount)
        assertEquals(1, stateSuccessCount)
        assertEquals(1, onSuccessCount)
        assertEquals(0, onErrorCount)
        assertEquals(1, fakeRequestManager.requestsFor(MODEL_SINGLE_CALLBACK).size)
    }

    @Test
    fun localInspectionMode_rendersPreviewSynchronouslyWithoutCallingRequestManager() =
        runGlideComposeTest {
            setContentWithLocals(inspectionMode = true) {
                Column {
                    GlideImage(
                        model = MODEL_PREVIEW_NEVER_LOADED,
                        contentDescription = DESC_PREVIEW_COMPOSABLE,
                        modifier = Modifier.size(VIEW_SIZE_DP.dp),
                        loading =
                            placeholder {
                                Box(modifier = Modifier.fillMaxSize().testTag(PREVIEW_LOADING_TAG))
                            },
                        requestBuilderTransform = {
                            error("requestBuilderTransform must not run in LocalInspectionMode")
                        },
                    )
                    GlideImage(
                        model = MODEL_PREVIEW_NEVER_LOADED,
                        contentDescription = DESC_PREVIEW_FAILURE_FALLBACK,
                        modifier = Modifier.size(VIEW_SIZE_DP.dp),
                        loading = null,
                        failure =
                            placeholder {
                                Box(modifier = Modifier.fillMaxSize().testTag(PREVIEW_FALLBACK_TAG))
                            },
                    )
                    GlideImage(
                        model = MODEL_PREVIEW_NEVER_LOADED,
                        contentDescription = DESC_PREVIEW_COLOR,
                        modifier = Modifier.size(VIEW_SIZE_DP.dp),
                        loading = placeholder(Color.Cyan),
                    )
                }
            }

            assertTrue(fakeRequestManager.recordedRequests.isEmpty())
            onNodeWithTag(PREVIEW_LOADING_TAG).assertIsDisplayed()
            onNodeWithTag(PREVIEW_FALLBACK_TAG).assertIsDisplayed()
            onNodeWithContentDescription(DESC_PREVIEW_COLOR)
                .assertHasImageRole()
                .assertLoadingRequestState()
                .assertNoImage()
        }

    @Test
    fun rtlLayoutDirection_propagatesToAlignmentAndLoadedPainter() = runGlideComposeTest {
        val gate = fakeRequestManager.gate(MODEL_RTL, CoreDataSource.REMOTE)
        var layoutDirection by mutableStateOf(LayoutDirection.Rtl)
        var observedCompositionDirection: LayoutDirection? = null
        val loadedDirectionRecorder = LayoutDirectionRecordingTransitionFactory()
        lateinit var directPainter: GlidePainter

        setContentWithLocals(layoutDirection = layoutDirection) {
            CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
                observedCompositionDirection = LocalLayoutDirection.current
                GlideImage(
                    model = MODEL_RTL,
                    contentDescription = Constants.DEFAULT_DESCRIPTION,
                    modifier = Modifier.size(RTL_CONTAINER_DP.dp).testTag(RTL_CONTAINER_TAG),
                    alignment = Alignment.CenterStart,
                    loading =
                        placeholder {
                            Box(modifier = Modifier.size(RTL_CHILD_DP.dp).testTag(RTL_CHILD_TAG))
                        },
                    transition = loadedDirectionRecorder,
                )
                directPainter =
                    rememberGlidePainter(
                        model = MODEL_RTL,
                        options = glideRequestOptions { override(IMG_W, IMG_H) },
                        transition = loadedDirectionRecorder,
                    )
            }
        }

        advanceUntilRequestIdle()
        gate.awaitStarted()
        assertEquals(LayoutDirection.Rtl, observedCompositionDirection)

        val containerRtlBounds = onNodeWithTag(RTL_CONTAINER_TAG).fetchSemanticsNode().boundsInRoot
        val childRtlBounds = onNodeWithTag(RTL_CHILD_TAG).fetchSemanticsNode().boundsInRoot
        assertTrue(
            childRtlBounds.left > containerRtlBounds.left,
            "Expected CenterStart placeholder to align to right side under RTL: " +
                "container=$containerRtlBounds child=$childRtlBounds",
        )

        layoutDirection = LayoutDirection.Ltr
        advanceUntilRequestIdle()
        assertEquals(LayoutDirection.Ltr, observedCompositionDirection)
        val childLtrBounds = onNodeWithTag(RTL_CHILD_TAG).fetchSemanticsNode().boundsInRoot
        assertEquals(containerRtlBounds.left, childLtrBounds.left)

        layoutDirection = LayoutDirection.Rtl
        advanceUntilRequestIdle()
        val loaded = TestPlatformImageFactory.createSolid(IMG_W, IMG_H, COLOR_BLUE)
        gate.complete(loaded, CoreDataSource.REMOTE)
        advanceUntilRequestIdle()

        onNodeWithDefaultContentDescription()
            .assertDisplaysImageSize(IMG_W, IMG_H)
            .assertSuccessRequestState()
        drawRtlPainter(directPainter)
        val transitionPainter = assertNotNull(loadedDirectionRecorder.lastCreatedPainter)
        assertEquals(LayoutDirection.Rtl, transitionPainter.lastLayoutDirection)
    }

    private fun com.bumptech.glide.compose.test.GlideComposeTestScope.drawRtlPainter(
        painter: Painter
    ) {
        CanvasDrawScope().draw(
            density = density,
            layoutDirection = LayoutDirection.Rtl,
            canvas = BehaviorNoOpCanvas,
            size = Size(IMG_W.toFloat(), IMG_H.toFloat()),
        ) {
            with(painter) { draw(size) }
        }
    }

    @Test
    fun lifecycleTransitions_honorPauseClearOnStopAndRememberedWhileStopped() =
        runGlideComposeTest {
            val firstImage = TestPlatformImageFactory.createSolid(IMG_W, IMG_H, COLOR_RED)
            val secondImage = TestPlatformImageFactory.createSolid(ALT_W, ALT_H, COLOR_BLUE)
            val staticRetainedImage =
                TestPlatformImageFactory.createSolid(SMALL_W, SMALL_H, COLOR_GREEN)

            fakeRequestManager.enqueueBehavior(
                MODEL_CLEAR_ON_STOP,
                FakeRequestBehavior.ImmediateSuccess(firstImage, CoreDataSource.LOCAL),
                FakeRequestBehavior.ImmediateSuccess(secondImage, CoreDataSource.REMOTE),
            )
            fakeRequestManager.succeed(MODEL_RETAIN_ON_STOP, staticRetainedImage)

            setContent {
                Column {
                    GlideImage(
                        model = MODEL_CLEAR_ON_STOP,
                        contentDescription = DESC_CLEAR_ON_STOP,
                        modifier = Modifier.size(VIEW_SIZE_DP.dp),
                        requestBuilderTransform = { it.skipMemoryCache(true).clearOnStop(true) },
                    )
                    GlideImage(
                        model = MODEL_RETAIN_ON_STOP,
                        contentDescription = DESC_RETAIN_ON_STOP,
                        modifier = Modifier.size(VIEW_SIZE_DP.dp),
                        requestBuilderTransform = { it.skipMemoryCache(true).clearOnStop(false) },
                    )
                }
            }

            advanceUntilRequestIdle()
            onNodeWithContentDescription(DESC_CLEAR_ON_STOP)
                .assertDisplaysImageSize(IMG_W, IMG_H)
                .assertSuccessRequestState()
            onNodeWithContentDescription(DESC_RETAIN_ON_STOP)
                .assertDisplaysImageSize(SMALL_W, SMALL_H)
                .assertSuccessRequestState()

            // Pausing animation signal only (equivalent to ON_PAUSE / child ON_STOP) retains image.
            lifecycleState.setAnimationStatus(GlideLifecycleStatus.STOPPED)
            advanceUntilRequestIdle()
            onNodeWithContentDescription(DESC_CLEAR_ON_STOP).assertDisplaysImageSize(IMG_W, IMG_H)

            // Full stop clears image when clearOnStop=true, retains when clearOnStop=false.
            stopLifecycle()
            advanceUntilRequestIdle()
            onNodeWithContentDescription(DESC_CLEAR_ON_STOP)
                .assertLoadingRequestState()
                .assertNoImage()
            onNodeWithContentDescription(DESC_RETAIN_ON_STOP)
                .assertDisplaysImageSize(SMALL_W, SMALL_H)
                .assertSuccessRequestState()

            // Restarting reloads the cleared request cleanly.
            startLifecycle()
            advanceUntilRequestIdle()
            onNodeWithContentDescription(DESC_CLEAR_ON_STOP)
                .assertDisplaysImageSize(ALT_W, ALT_H)
                .assertDataSource(CoreDataSource.REMOTE)
            assertEquals(2, fakeRequestManager.requestsFor(MODEL_CLEAR_ON_STOP).size)
            assertEquals(1, fakeRequestManager.requestsFor(MODEL_RETAIN_ON_STOP).size)
        }

    @Test
    fun rememberedWhileStopped_clearOnStopEnabled_defersLoadUntilStarted() = runGlideComposeTest {
        val loaded = TestPlatformImageFactory.createSolid(IMG_W, IMG_H, COLOR_BLUE)
        fakeRequestManager.succeed(MODEL_DEFERRED_START, loaded, CoreDataSource.LOCAL)

        stopLifecycle()
        setContentWithDescription { description ->
            GlideImage(
                model = MODEL_DEFERRED_START,
                contentDescription = description,
                modifier = Modifier.size(VIEW_SIZE_DP.dp),
                requestBuilderTransform = { it.skipMemoryCache(true).clearOnStop(true) },
            )
        }

        advanceUntilRequestIdle()
        assertTrue(fakeRequestManager.requestsFor(MODEL_DEFERRED_START).isEmpty())
        onNodeWithDefaultContentDescription().assertLoadingRequestState().assertNoImage()

        startLifecycle()
        advanceUntilRequestIdle()
        onNodeWithDefaultContentDescription()
            .assertDisplaysImageSize(IMG_W, IMG_H)
            .assertSuccessRequestState()
        assertEquals(1, fakeRequestManager.requestsFor(MODEL_DEFERRED_START).size)
    }

    @Test
    fun animatedPlayback_pausesOnStopAndResumesOnStartIncludingInitiallyStopped() =
        runGlideComposeTest {
            val loaded = TestPlatformImageFactory.createSolid(IMG_W, IMG_H, COLOR_GREEN)
            fakeRequestManager.succeed(MODEL_ANIMATED_LIFECYCLE, loaded, CoreDataSource.LOCAL)
            val animTransitionFactory = AnimatableRecordingTransitionFactory()

            stopLifecycle()
            setContentWithDescription { description ->
                GlideImage(
                    model = MODEL_ANIMATED_LIFECYCLE,
                    contentDescription = description,
                    modifier = Modifier.size(VIEW_SIZE_DP.dp),
                    transition = animTransitionFactory,
                )
            }

            advanceUntilRequestIdle()
            onNodeWithDefaultContentDescription()
                .assertDisplaysImageSize(IMG_W, IMG_H)
                .assertSuccessRequestState()
            val animPainter = assertNotNull(animTransitionFactory.lastPainter)
            assertFalse(animPainter.isAnimationRunning)

            startLifecycle()
            advanceUntilRequestIdle()
            assertTrue(animPainter.isAnimationRunning)

            stopLifecycle()
            advanceUntilRequestIdle()
            assertFalse(animPainter.isAnimationRunning)
            onNodeWithDefaultContentDescription().assertDisplaysImageSize(IMG_W, IMG_H)

            startLifecycle()
            advanceUntilRequestIdle()
            assertTrue(animPainter.isAnimationRunning)
        }

    @Test
    fun onForgotten_cancelsChildCoroutineJobsAndInFlightRequests() = runGlideComposeTest {
        val gate = fakeRequestManager.gate(MODEL_ON_FORGOTTEN)
        var mounted by mutableStateOf(true)

        setContentWithDescription { description ->
            if (mounted) {
                GlideImage(
                    model = MODEL_ON_FORGOTTEN,
                    contentDescription = description,
                    modifier = Modifier.size(VIEW_SIZE_DP.dp),
                )
            }
        }

        advanceUntilRequestIdle()
        gate.awaitStarted()
        assertFalse(gate.isCancelled)

        mounted = false
        advanceUntilRequestIdle()
        onNodeWithDefaultContentDescription().assertDoesNotExist()
        assertTrue(gate.isCancelled)
        assertTrue(fakeRequestManager.requestsFor(MODEL_ON_FORGOTTEN).single().isCancelled)

        // Direct GlidePainter job hierarchy check: onForgotten cancels all child jobs cleanly.
        val parentJob = Job()
        val painter =
            GlidePainter(
                requestBuilder =
                    fakeRequestManager.load(MODEL_DIRECT_PAINTER_FORGOTTEN).override(IMG_W, IMG_H),
                size = ImmediateGlideSize(GlideSize(IMG_W, IMG_H)),
                scope = CoroutineScope(parentJob),
                lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
            )
        val directGate = fakeRequestManager.gate(MODEL_DIRECT_PAINTER_FORGOTTEN)
        painter.onRemembered()
        directGate.awaitStarted()
        advanceUntilRequestIdle()

        val supervisorJob = parentJob.children.single()
        assertTrue(supervisorJob.children.toList().isNotEmpty())

        painter.onForgotten()
        supervisorJob.join()
        advanceUntilRequestIdle()
        assertTrue(supervisorJob.children.toList().isEmpty())
        assertTrue(directGate.isCancelled)
        parentJob.cancel()
    }

    @Test
    fun thumbnailModelAndFallbackModel_inheritContentScaleAndRequestOptionsInGlideImage() =
        runGlideComposeTest {
            val sig = CoreObjectKey("behavior-thumb-sig")
            seedInheritedChildModels()

            setContent { InheritedChildOptionsTestColumn(sig) }

            advanceUntilRequestIdle()
            onNodeWithContentDescription(DESC_THUMB_INHERIT)
                .assertSuccessRequestState()
                .assertDisplaysImageSize(IMG_W, IMG_H)
            onNodeWithContentDescription(DESC_OPTIONS_THUMB_INHERIT)
                .assertSuccessRequestState()
                .assertDisplaysImageSize(IMG_W, IMG_H)
            onNodeWithContentDescription(DESC_FALLBACK_INHERIT)
                .assertSuccessRequestState()
                .assertDisplaysImageSize(ALT_W, ALT_H)

            assertChildModelsInheritedOptions(sig)
        }

    private fun GlideComposeTestScope.seedInheritedChildModels() {
        val thumbImage = TestPlatformImageFactory.createSolid(SMALL_W, SMALL_H, COLOR_GREEN)
        val fullImage = TestPlatformImageFactory.createSolid(IMG_W, IMG_H, COLOR_BLUE)
        val fallbackImage = TestPlatformImageFactory.createSolid(ALT_W, ALT_H, COLOR_RED)
        fakeRequestManager.succeed(MODEL_THUMB_CHILD, thumbImage, CoreDataSource.LOCAL)
        fakeRequestManager.succeed(MODEL_FULL_PARENT, fullImage, CoreDataSource.REMOTE)
        fakeRequestManager.succeed(MODEL_OPTIONS_THUMB_CHILD, thumbImage, CoreDataSource.LOCAL)
        fakeRequestManager.succeed(MODEL_OPTIONS_FULL_PARENT, fullImage, CoreDataSource.REMOTE)
        fakeRequestManager.succeed(MODEL_FALLBACK_CHILD, fallbackImage, CoreDataSource.LOCAL)
    }

    @androidx.compose.runtime.Composable
    private fun InheritedChildOptionsTestColumn(sig: CoreObjectKey) {
        Column {
            GlideImage(
                model = MODEL_FULL_PARENT,
                contentDescription = DESC_THUMB_INHERIT,
                modifier = Modifier.size(VIEW_SIZE_DP.dp),
                contentScale = ContentScale.Crop,
                requestBuilderTransform = {
                    it.diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                        .signature(sig)
                        .skipMemoryCache(true)
                        .thumbnail(MODEL_THUMB_CHILD)
                },
            )
            GlideImage(
                model = MODEL_OPTIONS_FULL_PARENT,
                contentDescription = DESC_OPTIONS_THUMB_INHERIT,
                modifier = Modifier.size(VIEW_SIZE_DP.dp),
                contentScale = ContentScale.Crop,
                options =
                    glideRequestOptions {
                        diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                        signature(sig)
                        skipMemoryCache(true)
                        thumbnail(MODEL_OPTIONS_THUMB_CHILD)
                    },
            )
            GlideImage(
                model = null,
                contentDescription = DESC_FALLBACK_INHERIT,
                modifier = Modifier.size(VIEW_SIZE_DP.dp),
                contentScale = ContentScale.Crop,
                requestBuilderTransform = {
                    it.diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                        .signature(sig)
                        .skipMemoryCache(true)
                        .fallback(MODEL_FALLBACK_CHILD)
                },
            )
        }
    }

    private fun GlideComposeTestScope.assertChildModelsInheritedOptions(sig: CoreObjectKey) {
        for (childModel in
            listOf(MODEL_THUMB_CHILD, MODEL_OPTIONS_THUMB_CHILD, MODEL_FALLBACK_CHILD)) {
            val recorded = fakeRequestManager.requestsFor(childModel).single()
            assertEquals(
                CoreDownsampleStrategy.CENTER_OUTSIDE,
                recorded.config.options.get(CoreDownsampleStrategy.OPTION),
                "Expected ContentScale.Crop / CENTER_OUTSIDE on $childModel",
            )
            assertEquals(CoreDiskCacheStrategy.DATA, recorded.config.diskCacheStrategy)
            assertEquals(sig, recorded.config.signature)
        }
    }

    @Test
    fun intrinsicMeasuringParents_doNotLatchSizeOriginalBeforeBoundedMeasure() =
        runGlideComposeTest {
            verifyIntrinsicMeasuringParents()
        }

    @Test
    fun coreDefaultRequestConfig_propagatesThroughSingleArgRequestManagerOnGlideImage() =
        runGlideComposeTest {
            verifyCoreDefaultRequestConfigPropagation()
        }

    private class UpscaleToRequestedSizeTransformation : CoreTransformation<PlatformImage> {
        override fun transform(
            resource: CoreResource<PlatformImage>,
            outWidth: Int,
            outHeight: Int,
        ): CoreResource<PlatformImage> {
            val upscaled = TestPlatformImageFactory.createSolid(outWidth, outHeight, COLOR_GREEN)
            return object : CoreResource<PlatformImage> {
                override val resourceClass: KClass<PlatformImage> = PlatformImage::class
                override val size: Int = upscaled.byteSize

                override fun get(): PlatformImage = upscaled

                override fun recycle() = Unit
            }
        }

        override fun updateDiskCacheKey(digest: KeyDigest) {
            digest.update(UPSCALE_TRANSFORM_ID.encodeToByteArray())
        }

        override fun equals(other: Any?): Boolean = other is UpscaleToRequestedSizeTransformation

        override fun hashCode(): Int = UPSCALE_TRANSFORM_ID.hashCode()
    }

    private class LayoutDirectionRecordingTransitionFactory : Transition.Factory {
        var lastCreatedPainter: LayoutDirectionRecordingPainter? = null

        override fun build(): Transition =
            object : Transition {
                override fun createPainter(
                    placeholder: Painter?,
                    target: Painter,
                    dataSource: CoreDataSource,
                    scope: CoroutineScope,
                ): Painter =
                    LayoutDirectionRecordingPainter(target).also { lastCreatedPainter = it }
            }
    }

    private class LayoutDirectionRecordingPainter(private val delegate: Painter) :
        Painter(), RememberObserver {
        var lastLayoutDirection: LayoutDirection = LayoutDirection.Ltr

        override val intrinsicSize: Size
            get() = delegate.intrinsicSize

        override fun applyLayoutDirection(layoutDirection: LayoutDirection): Boolean {
            lastLayoutDirection = layoutDirection
            return true
        }

        override fun DrawScope.onDraw() {
            with(delegate) { draw(size) }
        }

        override fun onRemembered() {
            (delegate as? RememberObserver)?.onRemembered()
        }

        override fun onForgotten() {
            (delegate as? RememberObserver)?.onForgotten()
        }

        override fun onAbandoned() {
            (delegate as? RememberObserver)?.onAbandoned()
        }
    }

    private class AnimatableRecordingTransitionFactory : Transition.Factory {
        var lastPainter: RecordingAnimatableDelegatePainter? = null

        override fun build(): Transition =
            object : Transition {
                override fun createPainter(
                    placeholder: Painter?,
                    target: Painter,
                    dataSource: CoreDataSource,
                    scope: CoroutineScope,
                ): Painter = RecordingAnimatableDelegatePainter(target).also { lastPainter = it }
            }
    }

    private class RecordingAnimatableDelegatePainter(private val delegate: Painter) :
        Painter(), RememberObserver, GlideAnimatablePainter {
        override var isAnimationRunning: Boolean = false
            private set

        override val intrinsicSize: Size
            get() = delegate.intrinsicSize

        override fun DrawScope.onDraw() {
            with(delegate) { draw(size) }
        }

        override fun onRemembered() {
            (delegate as? RememberObserver)?.onRemembered()
            startAnimation()
        }

        override fun onForgotten() {
            stopAnimation()
            (delegate as? RememberObserver)?.onForgotten()
        }

        override fun onAbandoned() {
            stopAnimation()
            (delegate as? RememberObserver)?.onAbandoned()
        }

        override fun startAnimation() {
            isAnimationRunning = true
        }

        override fun stopAnimation() {
            isAnimationRunning = false
        }
    }

    private companion object {
        private const val VIEW_SIZE_DP = 40
        private const val LARGE_VIEW_DP = 300
        private const val MAX_FILL_BOUNDS_HEIGHT_DP = 100
        private const val NEGATIVE_SIZE_DP = 10
        private const val VALID_STEP_A_DP = 10
        private const val VALID_STEP_B_DP = 20
        private const val VALID_STEP_C_DP = 30
        private const val VALID_STEP_D_DP = 40
        private const val RTL_CONTAINER_DP = 100
        private const val RTL_CHILD_DP = 20

        private const val IMG_W = 64
        private const val IMG_H = 48
        private const val SMALL_W = 32
        private const val SMALL_H = 24
        private const val ALT_W = 96
        private const val ALT_H = 64

        private const val COLOR_RED = 0xFFFF0000.toInt()
        private const val COLOR_GREEN = 0xFF00FF00.toInt()
        private const val COLOR_BLUE = 0xFF0000FF.toInt()

        private const val ZERO_WIDTH_TAG = "zero-width-fill-bounds"
        private const val PREVIEW_LOADING_TAG = "preview-loading-tag"
        private const val PREVIEW_FALLBACK_TAG = "preview-fallback-tag"
        private const val RTL_CONTAINER_TAG = "rtl-container-tag"
        private const val RTL_CHILD_TAG = "rtl-child-tag"
        private const val SWAP_ACTION_TEXT = "Swap"
        private const val UPSCALE_TRANSFORM_ID = "behavior-test-upscale"

        private const val DESC_ZERO_SIZE = "zero-size-desc"
        private const val DESC_NEGATIVE_SIZE = "negative-size-desc"
        private const val DESC_ZERO_WIDTH = "zero-width-desc"
        private const val DESC_ZERO_HEIGHT = "zero-height-desc"
        private const val DESC_PREVIEW_COMPOSABLE = "preview-composable"
        private const val DESC_PREVIEW_FAILURE_FALLBACK = "preview-failure-fallback"
        private const val DESC_PREVIEW_COLOR = "preview-color"
        private const val DESC_CLEAR_ON_STOP = "clear-on-stop"
        private const val DESC_RETAIN_ON_STOP = "retain-on-stop"
        private const val DESC_THUMB_INHERIT = "thumb-inherit"
        private const val DESC_OPTIONS_THUMB_INHERIT = "options-thumb-inherit"
        private const val DESC_FALLBACK_INHERIT = "fallback-inherit"

        private const val MODEL_NO_MODIFIER = "behavior://no-modifier"
        private const val MODEL_NO_UPSCALE = "behavior://no-upscale"
        private const val MODEL_UPSCALE = "behavior://upscale"
        private const val MODEL_SWAP_FIRST = "behavior://swap-first"
        private const val MODEL_SWAP_SECOND = "behavior://swap-second"
        private const val MODEL_ZERO_SIZE = "behavior://zero-size"
        private const val MODEL_NEGATIVE_SIZE = "behavior://negative-size"
        private const val MODEL_ZERO_WIDTH = "behavior://zero-width"
        private const val MODEL_ZERO_HEIGHT = "behavior://zero-height"
        private const val MODEL_ZERO_TO_VALID = "behavior://zero-to-valid"
        private const val MODEL_MULTI_VALID_SIZES = "behavior://multi-valid-sizes"
        private const val MODEL_SINGLE_CALLBACK = "behavior://single-callback"
        private const val MODEL_PREVIEW_NEVER_LOADED = "behavior://preview-never"
        private const val MODEL_RTL = "behavior://rtl"
        private const val MODEL_CLEAR_ON_STOP = "behavior://clear-on-stop"
        private const val MODEL_RETAIN_ON_STOP = "behavior://retain-on-stop"
        private const val MODEL_DEFERRED_START = "behavior://deferred-start"
        private const val MODEL_ANIMATED_LIFECYCLE = "behavior://animated-lifecycle"
        private const val MODEL_ON_FORGOTTEN = "behavior://on-forgotten"
        private const val MODEL_DIRECT_PAINTER_FORGOTTEN = "behavior://direct-painter-forgotten"
        private const val MODEL_THUMB_CHILD = "behavior://thumb-child"
        private const val MODEL_FULL_PARENT = "behavior://full-parent"
        private const val MODEL_OPTIONS_THUMB_CHILD = "behavior://options-thumb-child"
        private const val MODEL_OPTIONS_FULL_PARENT = "behavior://options-full-parent"
        private const val MODEL_FALLBACK_CHILD = "behavior://fallback-child"
    }
}

private const val INTRINSIC_SIBLING_W_DP = 20
private const val INTRINSIC_IMG_W_DP = 80
private const val INTRINSIC_H_DP = 60
private const val DESC_INTRINSIC_IMAGE = "intrinsic-image"
private const val DESC_INTRINSIC_SUB = "intrinsic-sub"
private const val MODEL_INTRINSIC_IMAGE = "behavior://intrinsic-image"
private const val MODEL_INTRINSIC_SUB = "behavior://intrinsic-sub"
private const val INTRINSIC_BLUE = 0xFF0000FF.toInt()

private suspend fun GlideComposeTestScope.verifyIntrinsicMeasuringParents() {
    val expectedW = with(density) { INTRINSIC_IMG_W_DP.dp.roundToPx() }
    val expectedH = with(density) { INTRINSIC_H_DP.dp.roundToPx() }
    val img = TestPlatformImageFactory.createSolid(expectedW, expectedH, INTRINSIC_BLUE)
    fakeRequestManager.succeed(MODEL_INTRINSIC_IMAGE, img, CoreDataSource.LOCAL)
    fakeRequestManager.succeed(MODEL_INTRINSIC_SUB, img, CoreDataSource.LOCAL)

    setContent { IntrinsicMeasuringParentsScene() }

    advanceUntilRequestIdle()
    onNodeWithContentDescription(DESC_INTRINSIC_IMAGE)
        .assertSuccessRequestState()
        .assertDisplaysImageSize(expectedW, expectedH)
    onNodeWithContentDescription(DESC_INTRINSIC_SUB).assertIsDisplayed()
    assertEquals(
        GlideSize(expectedW, expectedH),
        fakeRequestManager.requestsFor(MODEL_INTRINSIC_IMAGE).single().size,
    )
    assertEquals(
        GlideSize(expectedW, expectedH),
        fakeRequestManager.requestsFor(MODEL_INTRINSIC_SUB).single().size,
    )
}

private suspend fun GlideComposeTestScope.verifyCoreDefaultRequestConfigPropagation() {
    val tracker = CoreDefaultExecutionTracker()
    val sig = CoreObjectKey("behavior-core-sig")
    val core = createCoreWithDefaultConfig(tracker, sig)
    try {
        val plainManager = GlideRequestManager(core)
        val scopedManager =
            plainManager.withModelOptions(key = "extra") {
                GlideExtraOptions.EMPTY.withOption(SECONDARY_OPT, SECONDARY_OPT_VAL)
            }
        lateinit var directPainter: GlidePainter
        setContent {
            directPainter =
                CoreDefaultRequestConfigScene(
                    plainManager = plainManager,
                    scopedManager = scopedManager,
                )
        }
        advanceUntilRequestIdle()
        assertCoreDefaultsExecuted(tracker, core, directPainter)
    } finally {
        core.shutdown()
    }
}

private const val CORE_VIEW_SIZE_DP = 40
private const val CORE_SMALL_W = 32
private const val CORE_SMALL_H = 24
private const val CORE_COLOR_GREEN = 0xFF00FF00.toInt()
private const val CORE_OVERRIDE_W = 120
private const val CORE_OVERRIDE_H = 80
private const val OPT_W = 80
private const val OPT_H = 60
private const val HALF_MULTIPLIER = 0.5f
private const val EXPECTED_SCALED_CORE_W = 60
private const val EXPECTED_SCALED_CORE_H = 40
private const val EXPECTED_SCALED_OPT_W = 40
private const val EXPECTED_SCALED_OPT_H = 30
private const val EXPECTED_DECODE_COUNT = 3
private const val CORE_TIMEOUT_MS = 4321
private const val SECONDARY_OPT_VAL = 99
private const val MARKER_OPT_VAL = "core-default-value"
private const val MEMORY_CACHE_BYTES = 64L * 1024L
private const val DESC_CORE_FIT = "core-fit"
private const val DESC_CORE_BYTES = "core-bytes"
private val MARKER_OPT: CoreOption<String> =
    CoreOption.memory("com.bumptech.glide.compose.behavior.Marker")
private val SECONDARY_OPT: CoreOption<Int> =
    CoreOption.memory("com.bumptech.glide.compose.behavior.Secondary", 0)

@Composable
private fun IntrinsicMeasuringParentsScene() {
    Column {
        Row(modifier = Modifier.height(IntrinsicSize.Min)) {
            Box(modifier = Modifier.width(INTRINSIC_SIBLING_W_DP.dp).height(INTRINSIC_H_DP.dp))
            GlideImage(
                model = MODEL_INTRINSIC_IMAGE,
                contentDescription = DESC_INTRINSIC_IMAGE,
                modifier = Modifier.width(INTRINSIC_IMG_W_DP.dp).fillMaxHeight(),
            )
        }
        Column(modifier = Modifier.width(IntrinsicSize.Max)) {
            Box(modifier = Modifier.width(INTRINSIC_IMG_W_DP.dp).height(INTRINSIC_SIBLING_W_DP.dp))
            GlideSubcomposition(
                model = MODEL_INTRINSIC_SUB,
                modifier = Modifier.fillMaxWidth().height(INTRINSIC_H_DP.dp),
            ) {
                if (state is RequestState.Success) {
                    Image(
                        painter = painter,
                        contentDescription = DESC_INTRINSIC_SUB,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Box(modifier = Modifier.fillMaxSize())
                }
            }
        }
    }
}

@Composable
private fun CoreDefaultRequestConfigScene(
    plainManager: GlideRequestManager,
    scopedManager: GlideRequestManager,
): GlidePainter {
    lateinit var directPainter: GlidePainter
    Column {
        GlideImage(
            model = "core://fit-default",
            contentDescription = DESC_CORE_FIT,
            modifier = Modifier.size(CORE_VIEW_SIZE_DP.dp),
            requestManager = plainManager,
        )
        GlideImage(
            model = byteArrayOf(1, 2, 3, 4),
            contentDescription = DESC_CORE_BYTES,
            modifier = Modifier.size(CORE_VIEW_SIZE_DP.dp),
            requestManager = scopedManager,
            options = glideRequestOptions { override(OPT_W, OPT_H) },
        )
        directPainter =
            rememberGlidePainter(model = "core://painter-fit", requestManager = plainManager)
    }
    return directPainter
}

private fun createCoreWithDefaultConfig(
    tracker: CoreDefaultExecutionTracker,
    sig: CoreObjectKey,
): GlideCore {
    val sampleImage =
        TestPlatformImageFactory.createSolid(CORE_SMALL_W, CORE_SMALL_H, CORE_COLOR_GREEN)
    val coreConfig =
        RequestConfig.builder()
            .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
            .priority(CorePriority.HIGH)
            .signature(sig)
            .skipMemoryCache(true)
            .sizeMultiplier(HALF_MULTIPLIER)
            .override(CORE_OVERRIDE_W, CORE_OVERRIDE_H)
            .transform(PlatformImage::class, RecordingMarkerTransform(tracker))
            .option(MARKER_OPT, MARKER_OPT_VAL)
            .option(GLIDE_TIMEOUT_OPTION, CORE_TIMEOUT_MS)
            .build()
    return GlideCore.builder()
        .memoryCache(tracker.memoryCache)
        .diskCache(tracker.diskCache)
        .dispatchers(
            GlideDispatchers(
                diskDispatcher = Dispatchers.Unconfined,
                sourceDispatcher = Dispatchers.Unconfined,
                sourceUnlimitedDispatcher = Dispatchers.Unconfined,
                animationDispatcher = Dispatchers.Unconfined,
            )
        )
        .mainFrameScheduler { action -> action() }
        .registerModule(
            object : GlideCoreModule {
                override fun applyOptions(builder: GlideCore.Builder) {
                    builder.defaultRequestConfig(coreConfig)
                }
            }
        )
        .components {
            (typeHierarchy as? MutableTypeHierarchy)?.registerSubtype(
                sampleImage::class,
                PlatformImage::class,
            )
            registerStringAndByteLoaders(tracker, sampleImage)
        }
        .build()
}

private fun com.bumptech.glide.core.CoreRegistry.registerStringAndByteLoaders(
    tracker: CoreDefaultExecutionTracker,
    sampleImage: PlatformImage,
) {
    append(String::class, String::class, PassthroughLoaderFactory(String::class))
    append(ByteArray::class, ByteArray::class, PassthroughLoaderFactory(ByteArray::class))
    append(
        String::class,
        object : CoreEncoder<String> {
            override fun encode(data: String, sink: BufferedSink, options: CoreOptions): Boolean {
                sink.writeUtf8(data)
                return true
            }
        },
    )
    append(
        ByteArray::class,
        object : CoreEncoder<ByteArray> {
            override fun encode(
                data: ByteArray,
                sink: BufferedSink,
                options: CoreOptions,
            ): Boolean {
                sink.write(data)
                return true
            }
        },
    )
    append(String::class, PlatformImage::class, RecordingDecoder(tracker, sampleImage))
    append(ByteArray::class, PlatformImage::class, RecordingDecoder(tracker, sampleImage))
    append(PlatformImage::class, NoOpImageEncoder)
}

private fun GlideComposeTestScope.assertCoreDefaultsExecuted(
    tracker: CoreDefaultExecutionTracker,
    core: GlideCore,
    directPainter: GlidePainter,
) {
    onNodeWithContentDescription(DESC_CORE_FIT).assertSuccessRequestState()
    onNodeWithContentDescription(DESC_CORE_BYTES).assertSuccessRequestState()
    assertEquals(GlidePainterStatus.SUCCEEDED, directPainter.status)
    assertEquals(0L, tracker.memoryCache.currentSize)
    assertEquals(EXPECTED_DECODE_COUNT, tracker.decodedSizes.size)
    assertEquals(EXPECTED_DECODE_COUNT, tracker.transformCount)
    assertTrue(tracker.diskCache.putCount >= EXPECTED_DECODE_COUNT)
    assertEquals(EXPECTED_SCALED_CORE_W to EXPECTED_SCALED_CORE_H, tracker.decodedSizes[0])
    assertEquals(EXPECTED_SCALED_OPT_W to EXPECTED_SCALED_OPT_H, tracker.decodedSizes[1])
    assertEquals(EXPECTED_SCALED_CORE_W to EXPECTED_SCALED_CORE_H, tracker.decodedSizes[2])
    for (opts in tracker.decodedOptions) {
        assertEquals(MARKER_OPT_VAL, opts.get(MARKER_OPT))
        assertEquals(CORE_TIMEOUT_MS, opts.get(GLIDE_TIMEOUT_OPTION))
    }
    assertEquals(SECONDARY_OPT_VAL, tracker.decodedOptions[1].get(SECONDARY_OPT))
    assertEquals(CORE_TIMEOUT_MS, core.defaultRequestConfig.options.get(GLIDE_TIMEOUT_OPTION))
}

private class CoreDefaultExecutionTracker {
    val memoryCache = LruCoreMemoryCache(MEMORY_CACHE_BYTES)
    val diskCache = BehaviorRecordingDiskCache()
    val decodedSizes = mutableListOf<Pair<Int, Int>>()
    val decodedOptions = mutableListOf<CoreOptions>()
    var transformCount = 0
}

private class RecordingMarkerTransform(private val tracker: CoreDefaultExecutionTracker) :
    CoreTransformation<PlatformImage> {
    override fun transform(
        resource: CoreResource<PlatformImage>,
        outWidth: Int,
        outHeight: Int,
    ): CoreResource<PlatformImage> {
        tracker.transformCount++
        return resource
    }

    override fun updateDiskCacheKey(digest: KeyDigest) {
        digest.update(TRANSFORM_DIGEST_ID.encodeToByteArray())
    }

    override fun equals(other: Any?): Boolean = other is RecordingMarkerTransform

    override fun hashCode(): Int = TRANSFORM_DIGEST_ID.hashCode()

    private companion object {
        const val TRANSFORM_DIGEST_ID = "behavior-core-default-transform"
    }
}

private class PassthroughLoaderFactory<T : Any>(private val dataClass: KClass<T>) :
    CoreModelLoaderFactory<T, T> {
    override fun build(multiFactory: CoreMultiModelLoaderFactory): CoreModelLoader<T, T> =
        object : CoreModelLoader<T, T> {
            override fun handles(model: T): Boolean = true

            override fun buildLoadData(
                model: T,
                width: Int,
                height: Int,
                options: CoreOptions,
            ): CoreModelLoader.LoadData<T> =
                CoreModelLoader.LoadData(
                    sourceKey =
                        CoreObjectKey(if (model is ByteArray) model.contentHashCode() else model),
                    fetcher =
                        object : CoreDataFetcher<T> {
                            override val dataClass: KClass<T> =
                                this@PassthroughLoaderFactory.dataClass
                            override val dataSource: CoreDataSource = CoreDataSource.LOCAL

                            override fun loadData(
                                priority: CorePriority,
                                callback: CoreDataFetcher.DataCallback<in T>,
                            ) {
                                callback.onDataReady(model)
                            }

                            override fun cleanup() = Unit

                            override fun cancel() = Unit
                        },
                )
        }

    override fun teardown() = Unit
}

private class RecordingDecoder<T : Any>(
    private val tracker: CoreDefaultExecutionTracker,
    private val sampleImage: PlatformImage,
) : CoreResourceDecoder<T, PlatformImage> {
    override fun handles(source: T, options: CoreOptions): Boolean = true

    override fun decode(
        source: T,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<PlatformImage> {
        tracker.decodedSizes.add(width to height)
        tracker.decodedOptions.add(options)
        return object : CoreResource<PlatformImage> {
            override val resourceClass: KClass<PlatformImage> = PlatformImage::class
            override val size: Int = sampleImage.byteSize

            override fun get(): PlatformImage = sampleImage

            override fun recycle() = Unit
        }
    }
}

private object NoOpImageEncoder : CoreResourceEncoder<PlatformImage> {
    override fun getEncodeStrategy(options: CoreOptions): CoreEncodeStrategy =
        CoreEncodeStrategy.TRANSFORMED

    override fun encode(
        data: CoreResource<PlatformImage>,
        sink: BufferedSink,
        options: CoreOptions,
    ): Boolean = true
}

private class BehaviorRecordingDiskCache : CoreDiskCache {
    private val entries = LinkedHashMap<CoreKey, ByteArray>()
    var putCount: Int = 0
        private set

    override suspend fun get(key: CoreKey): CoreDiskCache.Snapshot? {
        val bytes = entries[key] ?: return null
        return object : CoreDiskCache.Snapshot {
            override val filePath: okio.Path? = null

            override fun openSource(): BufferedSource = Buffer().write(bytes)

            override fun close() = Unit
        }
    }

    override suspend fun put(key: CoreKey, writer: suspend (BufferedSink) -> Boolean) {
        putCount++
        val buffer = Buffer()
        if (writer(buffer)) {
            entries[key] = buffer.readByteArray()
        }
    }

    override suspend fun delete(key: CoreKey) {
        entries.remove(key)
    }

    override suspend fun clear() {
        entries.clear()
    }
}

private object BehaviorNoOpCanvas : Canvas {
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

    override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) = Unit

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
