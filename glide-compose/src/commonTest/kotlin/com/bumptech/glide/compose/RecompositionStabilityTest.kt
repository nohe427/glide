@file:OptIn(ExperimentalTestApi::class)
@file:Suppress("TooManyFunctions")

package com.bumptech.glide.compose

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.test.Constants
import com.bumptech.glide.compose.test.FakeRequestBehavior
import com.bumptech.glide.compose.test.GlideComposeTestScope
import com.bumptech.glide.compose.test.TestPlatformImageFactory
import com.bumptech.glide.compose.test.expectDataSource
import com.bumptech.glide.compose.test.expectDisplayedImageSize
import com.bumptech.glide.compose.test.expectLoadingRequestState
import com.bumptech.glide.compose.test.expectSuccessRequestState
import com.bumptech.glide.compose.test.onNodeWithDefaultContentDescription
import com.bumptech.glide.compose.test.runGlideComposeTest
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.load.CoreDataSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

abstract class RecompositionStabilityTest {
    @Test
    fun siblingStateTicksTenTimes_recomposesGlideImageAndGlideSubcompositionZeroExtraTimes() =
        runGlideComposeTest {
            SiblingDirectCounters.reset()
            val imageGate = fakeRequestManager.gate(MODEL_SIBLING_IMAGE, CoreDataSource.REMOTE)
            val subGate = fakeRequestManager.gate(MODEL_SIBLING_SUB, CoreDataSource.REMOTE)
            val state = SiblingTickTestState(fixedOptions = rememberFixedSizeOptions(IMG_W, IMG_H))

            setContent { SiblingTickScene(state) }

            advanceUntilRequestIdle()
            imageGate.awaitStarted()
            subGate.awaitStarted()
            assertEquals(1, state.parentCompositions)
            assertEquals(1, state.glideImageHostCompositions)
            assertEquals(1, SiblingDirectCounters.glideImagePlaceholderCompositions)
            assertEquals(1, SiblingDirectCounters.subcompositionCompositions)

            repeat(SIBLING_TICK_COUNT) { step ->
                state.tick++
                awaitIdle()
                onNodeWithTag(SIBLING_TEXT_TAG).assertTextEquals("tick=${step + 1}")
            }

            assertEquals(1 + SIBLING_TICK_COUNT, state.parentCompositions)
            assertEquals(1, state.glideImageHostCompositions)
            assertEquals(1, SiblingDirectCounters.glideImagePlaceholderCompositions)
            assertEquals(1, SiblingDirectCounters.subcompositionCompositions)

            val loadedImage = TestPlatformImageFactory.createSolid(IMG_W, IMG_H, argb = COLOR_BLUE)
            imageGate.complete(loadedImage, CoreDataSource.REMOTE)
            subGate.complete(loadedImage, CoreDataSource.REMOTE)
            advanceUntilRequestIdle()

            onNodeWithDefaultContentDescription()
                .assert(expectSuccessRequestState())
                .assert(expectDisplayedImageSize(IMG_W, IMG_H))
                .assert(expectDataSource(CoreDataSource.REMOTE))

            val settledSubCount = SiblingDirectCounters.subcompositionCompositions
            assertEquals(2, settledSubCount)

            repeat(SIBLING_TICK_COUNT) { step ->
                state.tick++
                awaitIdle()
                onNodeWithTag(SIBLING_TEXT_TAG)
                    .assertTextEquals("tick=${SIBLING_TICK_COUNT + step + 1}")
            }

            assertEquals(1 + SIBLING_TICK_COUNT * 2, state.parentCompositions)
            assertEquals(1, state.glideImageHostCompositions)
            assertEquals(1, SiblingDirectCounters.glideImagePlaceholderCompositions)
            assertEquals(settledSubCount, SiblingDirectCounters.subcompositionCompositions)
        }

    @Test
    fun recreatedLambdasCapturingStableState_neverRestartActiveLoadOrAddCompositions() =
        runGlideComposeTest {
            LambdaDirectCounters.reset()
            val activeGate = fakeRequestManager.gate(MODEL_LAMBDA_ACTIVE, CoreDataSource.REMOTE)
            val failureGate = fakeRequestManager.gate(MODEL_LAMBDA_FAILURE, CoreDataSource.REMOTE)
            val state = LambdaStabilityTestState(rememberFixedSizeOptions(IMG_W, IMG_H))

            setContent { LambdaStabilityScene(state) }

            advanceUntilRequestIdle()
            activeGate.awaitStarted()
            failureGate.awaitStarted()
            val initialPainter = assertNotNull(state.rememberedPainter)

            assertEquals(1, state.parentCompositions)
            assertEquals(1, state.strongSkipImageCompositions)
            assertEquals(1, state.strongSkipSubCompositions)
            assertEquals(1, state.recreatedImageLoadingCompositions)
            assertEquals(1, LambdaDirectCounters.subcompositionLeafCompositions)

            repeat(LAMBDA_TICK_COUNT) {
                state.strongSkipTick++
                awaitIdle()
            }
            assertEquals(1 + LAMBDA_TICK_COUNT, state.parentCompositions)
            assertEquals(1, state.strongSkipImageCompositions)
            assertEquals(1, state.strongSkipSubCompositions)
            assertEquals(1, state.recreatedImageLoadingCompositions)
            assertEquals(1, LambdaDirectCounters.subcompositionLeafCompositions)

            repeat(LAMBDA_TICK_COUNT) {
                state.lambdaEpoch++
                awaitIdle()
            }
            state.assertRecreatedLambdasDidNotRestartLoads(
                expectedParentCount = 1 + LAMBDA_TICK_COUNT * 2,
                initialPainter = initialPainter,
                activeGateCancelled = activeGate.isCancelled,
                failureGateCancelled = failureGate.isCancelled,
                activeRequestCount = fakeRequestManager.requestsFor(MODEL_LAMBDA_ACTIVE).size,
                failureRequestCount = fakeRequestManager.requestsFor(MODEL_LAMBDA_FAILURE).size,
            )

            val loadedImage = TestPlatformImageFactory.createSolid(IMG_W, IMG_H, argb = COLOR_GREEN)
            activeGate.complete(loadedImage, CoreDataSource.REMOTE)
            failureGate.fail(IllegalStateException("Expected test failure"))
            advanceUntilRequestIdle()

            onNodeWithDefaultContentDescription()
                .assert(expectSuccessRequestState())
                .assert(expectDisplayedImageSize(IMG_W, IMG_H))
            state.assertLatestCallbacksInvoked()
        }

    @Test
    fun crossFadeAnimationProgression_invalidatesDrawOnlyWithZeroExtraRecompositions() =
        runGlideComposeTest(autoAdvanceClock = false) {
            assertFalse(mainClock.autoAdvance)
            val imageGate = fakeRequestManager.gate(MODEL_CROSSFADE_IMAGE, CoreDataSource.REMOTE)
            val subGate = fakeRequestManager.gate(MODEL_CROSSFADE_SUB, CoreDataSource.REMOTE)
            val state = CrossFadeStabilityTestState(rememberFixedSizeOptions(IMG_W, IMG_H))

            setContent { CrossFadeStabilityScene(state) }

            advanceUntilRequestIdle()
            imageGate.awaitStarted()
            subGate.awaitStarted()
            onNodeWithDefaultContentDescription().assert(expectLoadingRequestState())

            val loadedImage = TestPlatformImageFactory.createSolid(IMG_W, IMG_H, argb = COLOR_RED)
            imageGate.complete(loadedImage, CoreDataSource.REMOTE)
            subGate.complete(loadedImage, CoreDataSource.REMOTE)

            fakeRequestManager.awaitIdle()
            mainClock.advanceTimeByFrame()
            awaitIdle()

            val subCrossFade =
                assertIs<CrossFadePainter>(assertNotNull(state.subPainter).activeDelegatePainter)
            val standaloneCrossFade =
                assertIs<CrossFadePainter>(
                    assertNotNull(state.standalonePainter).activeDelegatePainter
                )
            assertTrue(subCrossFade.isRunning)
            assertTrue(standaloneCrossFade.isRunning)
            assertTrue(subCrossFade.progress < MIDPOINT_PROGRESS_CEILING)

            val settledCounts = state.snapshotCounts()
            val drawsAtFadeStart = state.loadingPainter.drawCount
            var observedMidpoint = false
            repeat(CROSSFADE_ADVANCE_STEPS) {
                mainClock.advanceTimeBy(CROSSFADE_STEP_MS)
                awaitIdle()
                val progress = subCrossFade.progress
                if (progress > 0f && progress < 1f) {
                    observedMidpoint = true
                }
            }

            assertTrue(observedMidpoint, "Expected intermediate CrossFade progress in (0f, 1f)")
            assertEquals(1f, subCrossFade.progress)
            assertEquals(1f, standaloneCrossFade.progress)
            assertFalse(subCrossFade.isRunning)
            assertFalse(standaloneCrossFade.isRunning)
            if (drawsAtFadeStart > 0) {
                assertTrue(state.loadingPainter.drawCount > drawsAtFadeStart)
            }
            assertEquals(settledCounts, state.snapshotCounts())
        }

    @Test
    fun rememberSizeAndModifier_preservesAsyncAndImmediateSizesAcrossModifierChanges() =
        runGlideComposeTest {
            var overrideSizeState by mutableStateOf<GlideSize?>(null)
            var modifierState by mutableStateOf<Modifier>(Modifier.size(VIEW_SIZE_DP.dp))
            lateinit var observedSize: ResolvableGlideSize
            lateinit var observedModifier: Modifier

            setContent {
                val (size, finalModifier) =
                    rememberSizeAndModifier(
                        overrideSize = overrideSizeState,
                        modifier = modifierState,
                    )
                observedSize = size
                observedModifier = finalModifier
                Box(modifier = finalModifier)
            }

            awaitIdle()
            val firstAsync = assertIs<AsyncGlideSize>(observedSize)
            val firstElement = assertNotNull(findSizeObservingElement(observedModifier))

            modifierState =
                Modifier.size((VIEW_SIZE_DP + MODIFIER_STEP_DP).dp).background(Color.Blue)
            awaitIdle()
            assertSame(firstAsync, observedSize)
            assertEquals(firstElement, findSizeObservingElement(observedModifier))

            modifierState =
                Modifier.size((VIEW_SIZE_DP + MODIFIER_STEP_DP * 2).dp)
                    .padding(MODIFIER_PADDING_DP.dp)
                    .testTag(MODIFIER_SIZE_PROBE_TAG)
            awaitIdle()
            assertSame(firstAsync, observedSize)
            assertEquals(firstElement, findSizeObservingElement(observedModifier))

            overrideSizeState = GlideSize(OVERRIDE_SIZE_W, OVERRIDE_SIZE_H)
            awaitIdle()
            val firstImmediate = assertIs<ImmediateGlideSize>(observedSize)
            assertEquals(GlideSize(OVERRIDE_SIZE_W, OVERRIDE_SIZE_H), firstImmediate.size)
            assertNull(findSizeObservingElement(observedModifier))

            modifierState = Modifier.size(VIEW_SIZE_DP.dp).background(Color.Gray)
            awaitIdle()
            assertSame(firstImmediate, observedSize)
            assertNull(findSizeObservingElement(observedModifier))

            overrideSizeState = null
            awaitIdle()
            val secondAsync = assertIs<AsyncGlideSize>(observedSize)
            assertNotSame(firstAsync, secondAsync)
            assertNotNull(findSizeObservingElement(observedModifier))
        }

    @Test
    fun rememberSizeAndModifier_requestKeyChangeAllocatesFreshObserver() = runGlideComposeTest {
        var requestKeyState by mutableStateOf("req-1")
        var modifierState by mutableStateOf<Modifier>(Modifier.size(VIEW_SIZE_DP.dp))
        lateinit var observedSize: ResolvableGlideSize
        lateinit var observedModifier: Modifier

        setContent {
            val (size, finalModifier) =
                rememberSizeAndModifier(
                    overrideSize = null,
                    modifier = modifierState,
                    requestKey = requestKeyState,
                )
            observedSize = size
            observedModifier = finalModifier
            Box(modifier = finalModifier)
        }

        awaitIdle()
        val firstAsync = assertIs<AsyncGlideSize>(observedSize)
        val firstElement = assertNotNull(findSizeObservingElement(observedModifier))

        modifierState = Modifier.size((VIEW_SIZE_DP + MODIFIER_STEP_DP).dp).background(Color.Blue)
        awaitIdle()
        assertSame(firstAsync, observedSize)
        assertEquals(firstElement, findSizeObservingElement(observedModifier))

        requestKeyState = "req-2"
        awaitIdle()
        val secondAsync = assertIs<AsyncGlideSize>(observedSize)
        val secondElement = assertNotNull(findSizeObservingElement(observedModifier))
        assertNotSame(firstAsync, secondAsync)
        assertNotEquals(firstElement, secondElement)

        modifierState =
            Modifier.size((VIEW_SIZE_DP + MODIFIER_STEP_DP * 2).dp).background(Color.Red)
        awaitIdle()
        assertSame(secondAsync, observedSize)
        assertEquals(secondElement, findSizeObservingElement(observedModifier))
    }

    @Test
    fun requestChangesAfterLayoutResize_observeFreshConstraintsInImageAndSubcomposition() =
        runGlideComposeTest {
            val initialPx = with(density) { VIEW_SIZE_DP.dp.roundToPx() }
            val resizedPx = with(density) { RESIZED_VIEW_DP.dp.roundToPx() }
            val finalPx = with(density) { FINAL_VIEW_DP.dp.roundToPx() }
            seedResizeModels(initialPx, resizedPx, finalPx)
            val state = ResizeRequestStabilityState(VIEW_SIZE_DP.dp)

            setContent { ResizeRequestStabilityScene(state) }

            advanceUntilRequestIdle()
            assertEquals(
                GlideSize(initialPx, initialPx),
                fakeRequestManager.requestsFor(MODEL_RESIZE_IMAGE_1).single().size,
            )
            assertEquals(
                GlideSize(initialPx, initialPx),
                fakeRequestManager.requestsFor(MODEL_RESIZE_SUB_1).single().size,
            )
            onNodeWithTag(RESIZE_IMAGE_TAG)
                .assert(expectSuccessRequestState())
                .assert(expectDisplayedImageSize(initialPx, initialPx))

            // Modifier resize alone preserves active load stability without restarting.
            state.boxDp = RESIZED_VIEW_DP.dp
            advanceUntilRequestIdle()
            assertEquals(1, fakeRequestManager.requestsFor(MODEL_RESIZE_IMAGE_1).size)
            assertEquals(1, fakeRequestManager.requestsFor(MODEL_RESIZE_SUB_1).size)

            // Switching models after layout resize observes the new 96dp constraints, not stale
            // 48dp.
            state.imageModel = MODEL_RESIZE_IMAGE_2
            state.subModel = MODEL_RESIZE_SUB_2
            advanceUntilRequestIdle()
            assertEquals(
                GlideSize(resizedPx, resizedPx),
                fakeRequestManager.requestsFor(MODEL_RESIZE_IMAGE_2).single().size,
            )
            assertEquals(
                GlideSize(resizedPx, resizedPx),
                fakeRequestManager.requestsFor(MODEL_RESIZE_SUB_2).single().size,
            )
            onNodeWithTag(RESIZE_IMAGE_TAG)
                .assert(expectSuccessRequestState())
                .assert(expectDisplayedImageSize(resizedPx, resizedPx))
            onNodeWithTag(RESIZE_SUB_SUCCESS_TAG).assertIsDisplayed()

            // Changing contentScale/options alongside a layout resize observes the latest size too.
            state.contentScale = ContentScale.Crop
            state.subOptions = glideRequestOptions { priority(CorePriority.HIGH) }
            state.boxDp = FINAL_VIEW_DP.dp
            advanceUntilRequestIdle()
            assertEquals(
                GlideSize(finalPx, finalPx),
                fakeRequestManager.requestsFor(MODEL_RESIZE_IMAGE_2).last().size,
            )
            assertEquals(
                GlideSize(finalPx, finalPx),
                fakeRequestManager.requestsFor(MODEL_RESIZE_SUB_2).last().size,
            )
            onNodeWithTag(RESIZE_IMAGE_TAG)
                .assert(expectSuccessRequestState())
                .assert(expectDisplayedImageSize(finalPx, finalPx))
        }

    private fun GlideComposeTestScope.seedResizeModels(
        initialPx: Int,
        resizedPx: Int,
        finalPx: Int,
    ) {
        val imgInitial = TestPlatformImageFactory.createSolid(initialPx, initialPx, COLOR_BLUE)
        val imgResized = TestPlatformImageFactory.createSolid(resizedPx, resizedPx, COLOR_GREEN)
        val imgFinal = TestPlatformImageFactory.createSolid(finalPx, finalPx, COLOR_RED)
        fakeRequestManager.succeed(MODEL_RESIZE_IMAGE_1, imgInitial, CoreDataSource.LOCAL)
        fakeRequestManager.succeed(MODEL_RESIZE_SUB_1, imgInitial, CoreDataSource.LOCAL)
        fakeRequestManager.enqueueBehavior(
            MODEL_RESIZE_IMAGE_2,
            FakeRequestBehavior.ImmediateSuccess(imgResized, CoreDataSource.LOCAL),
            FakeRequestBehavior.ImmediateSuccess(imgFinal, CoreDataSource.REMOTE),
        )
        fakeRequestManager.enqueueBehavior(
            MODEL_RESIZE_SUB_2,
            FakeRequestBehavior.ImmediateSuccess(imgResized, CoreDataSource.LOCAL),
            FakeRequestBehavior.ImmediateSuccess(imgFinal, CoreDataSource.REMOTE),
        )
    }

    @Test
    fun modifierChangesWithoutOverrideSize_neverRestartLoadOrClearDisplayedImage() =
        runGlideComposeTest {
            val imageGate = fakeRequestManager.gate(MODEL_MODIFIER_IMAGE, CoreDataSource.REMOTE)
            val subGate = fakeRequestManager.gate(MODEL_MODIFIER_SUB, CoreDataSource.REMOTE)
            val state = ModifierMutationTestState()

            setContent { ModifierMutationScene(state) }

            advanceUntilRequestIdle()
            imageGate.awaitStarted()
            subGate.awaitStarted()
            val initialSubPainter = assertNotNull(state.subPainter)
            onNodeWithTag(MODIFIER_IMAGE_LOADING_TAG, useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(MODIFIER_SUB_LOADING_TAG, useUnmergedTree = true).assertIsDisplayed()
            state.assertSingleInFlightRequests(
                imageCount = fakeRequestManager.requestsFor(MODEL_MODIFIER_IMAGE).size,
                subCount = fakeRequestManager.requestsFor(MODEL_MODIFIER_SUB).size,
                imageCancelled = imageGate.isCancelled,
                subCancelled = subGate.isCancelled,
                initialSubPainter = initialSubPainter,
            )

            repeat(MODIFIER_MUTATION_STEPS) {
                state.modifierEpoch++
                advanceUntilRequestIdle()
                onNodeWithTag(MODIFIER_IMAGE_LOADING_TAG, useUnmergedTree = true)
                    .assertIsDisplayed()
                onNodeWithTag(MODIFIER_SUB_LOADING_TAG, useUnmergedTree = true).assertIsDisplayed()
                state.assertSingleInFlightRequests(
                    imageCount = fakeRequestManager.requestsFor(MODEL_MODIFIER_IMAGE).size,
                    subCount = fakeRequestManager.requestsFor(MODEL_MODIFIER_SUB).size,
                    imageCancelled = imageGate.isCancelled,
                    subCancelled = subGate.isCancelled,
                    initialSubPainter = initialSubPainter,
                )
            }

            val loadedImage = TestPlatformImageFactory.createSolid(IMG_W, IMG_H, COLOR_BLUE)
            imageGate.complete(loadedImage, CoreDataSource.REMOTE)
            subGate.complete(loadedImage, CoreDataSource.REMOTE)
            advanceUntilRequestIdle()

            assertModifierMutationSuccessRendered(state, initialSubPainter)

            repeat(MODIFIER_MUTATION_STEPS) {
                state.modifierEpoch++
                advanceUntilRequestIdle()
                assertModifierMutationSuccessRendered(state, initialSubPainter)
            }
        }

    @Test
    fun rememberGlidePainter_inspectionMode_siblingTicksCauseZeroExtraRecompositions() =
        runGlideComposeTest {
            val state = PreviewStabilityTestState()

            setContentWithLocals(inspectionMode = true) { PreviewStabilityScene(state) }

            awaitIdle()
            assertEquals(1, state.parentCompositions)
            assertEquals(1, state.previewHostCompositions)
            val initialPainter = assertNotNull(state.observedPainter)
            assertTrue(fakeRequestManager.recordedRequests.isEmpty())

            repeat(SIBLING_TICK_COUNT) { step ->
                state.tick++
                awaitIdle()
                onNodeWithTag(PREVIEW_TICK_TAG).assertTextEquals("tick=${step + 1}")
            }

            assertEquals(1 + SIBLING_TICK_COUNT, state.parentCompositions)
            assertEquals(1, state.previewHostCompositions)
            assertSame(initialPainter, state.observedPainter)
            assertTrue(fakeRequestManager.recordedRequests.isEmpty())
        }

    private fun GlideComposeTestScope.assertModifierMutationSuccessRendered(
        state: ModifierMutationTestState,
        initialSubPainter: GlidePainter,
    ) {
        onNodeWithTag(MODIFIER_IMAGE_TAG)
            .assert(expectSuccessRequestState())
            .assert(expectDisplayedImageSize(IMG_W, IMG_H))
        onNodeWithTag(MODIFIER_IMAGE_LOADING_TAG, useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag(MODIFIER_SUB_SUCCESS_TAG, useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag(MODIFIER_SUB_LOADING_TAG, useUnmergedTree = true).assertDoesNotExist()
        assertIs<RequestState.Success>(state.latestSubState)
        assertSame(initialSubPainter, state.subPainter)
        assertEquals(1, fakeRequestManager.requestsFor(MODEL_MODIFIER_IMAGE).size)
        assertEquals(1, fakeRequestManager.requestsFor(MODEL_MODIFIER_SUB).size)
        assertEquals(1, state.imageLoadingCallbacks)
        assertEquals(1, state.imageSuccessCallbacks)
        assertEquals(1, state.subLoadingCallbacks)
        assertEquals(1, state.subSuccessCallbacks)
    }

    internal companion object {
        const val VIEW_SIZE_DP = 48
        const val IMG_W = 64
        const val IMG_H = 64
        const val OVERRIDE_SIZE_W = 128
        const val OVERRIDE_SIZE_H = 128
        const val MODIFIER_STEP_DP = 4
        const val MODIFIER_PADDING_DP = 4
        const val RESIZED_VIEW_DP = 96
        const val FINAL_VIEW_DP = 112
        const val MODIFIER_MUTATION_STEPS = 3
        const val SIBLING_TICK_COUNT = 10
        const val LAMBDA_TICK_COUNT = 5
        const val EXPECTED_ACTIVE_LAMBDA_REQUEST_COUNT = 4
        const val CROSSFADE_DURATION_MS = 400
        const val CROSSFADE_STEP_MS = 100L
        const val CROSSFADE_ADVANCE_STEPS = 5
        const val MIDPOINT_PROGRESS_CEILING = 0.5f

        const val COLOR_BLUE = 0xFF0000FF.toInt()
        const val COLOR_GREEN = 0xFF00FF00.toInt()
        const val COLOR_RED = 0xFFFF0000.toInt()

        const val MODEL_SIBLING_IMAGE = "stability://sibling-image"
        const val MODEL_SIBLING_SUB = "stability://sibling-sub"
        const val MODEL_LAMBDA_ACTIVE = "stability://lambda-active"
        const val MODEL_LAMBDA_FAILURE = "stability://lambda-failure"
        const val MODEL_CROSSFADE_IMAGE = "stability://crossfade-image"
        const val MODEL_CROSSFADE_SUB = "stability://crossfade-sub"
        const val MODEL_MODIFIER_IMAGE = "stability://modifier-image"
        const val MODEL_MODIFIER_SUB = "stability://modifier-sub"
        const val MODEL_RESIZE_IMAGE_1 = "stability://resize-image-1"
        const val MODEL_RESIZE_IMAGE_2 = "stability://resize-image-2"
        const val MODEL_RESIZE_SUB_1 = "stability://resize-sub-1"
        const val MODEL_RESIZE_SUB_2 = "stability://resize-sub-2"

        const val SIBLING_TEXT_TAG = "sibling_tick_text"
        const val LAMBDA_TEXT_TAG = "lambda_tick_text"
        const val IMAGE_LOADING_TAG = "image_loading_box"
        const val SUB_LOADING_TAG = "sub_loading_box"
        const val SUB_SUCCESS_TAG = "sub_success_image"
        const val SUB_ERROR_TAG = "sub_error_box"
        const val MODIFIER_SIZE_PROBE_TAG = "modifier_size_probe"
        const val MODIFIER_IMAGE_TAG = "modifier_image"
        const val MODIFIER_IMAGE_LOADING_TAG = "modifier_image_loading"
        const val MODIFIER_SUB_LOADING_TAG = "modifier_sub_loading"
        const val MODIFIER_SUB_SUCCESS_TAG = "modifier_sub_success"
        const val MODIFIER_SUB_ERROR_TAG = "modifier_sub_error"
        const val RESIZE_IMAGE_TAG = "resize_request_image"
        const val RESIZE_SUB_SUCCESS_TAG = "resize_request_sub_success"
        const val PREVIEW_TICK_TAG = "preview_stability_tick"
        const val MODEL_PREVIEW_STABILITY = "stability://preview-painter"
        const val PREVIEW_IMAGE_DESC = "preview_stability_image"

        const val DIRECT_IMAGE_DESC = "direct_glide_image"
        const val STRONG_SKIP_IMAGE_DESC = "strong_skip_glide_image"
        const val SUB_IMAGE_DESC = "subcomposition_image"
        const val PAINTER_HOST_DESC = "remembered_painter_image"
        const val MODIFIER_IMAGE_DESC = "modifier_mutation_image"
        const val MODIFIER_SUB_IMAGE_DESC = "modifier_mutation_sub_image"
    }
}

private object SiblingDirectCounters {
    var glideImagePlaceholderCompositions = 0
    var subcompositionCompositions = 0

    fun reset() {
        glideImagePlaceholderCompositions = 0
        subcompositionCompositions = 0
    }
}

private object LambdaDirectCounters {
    var subcompositionLeafCompositions = 0

    fun reset() {
        subcompositionLeafCompositions = 0
    }
}

@Stable
private class SiblingTickTestState(val fixedOptions: GlideRequestOptions) {
    var tick by mutableIntStateOf(0)
    var parentCompositions = 0
    var glideImageHostCompositions = 0

    val loadingPlaceholder = placeholder {
        Box(modifier = Modifier.fillMaxSize().testTag(RecompositionStabilityTest.IMAGE_LOADING_TAG))
    }
}

@Composable
private fun SiblingTickScene(state: SiblingTickTestState) {
    Column {
        SideEffect { state.parentCompositions++ }
        BasicText(
            text = "tick=${state.tick}",
            modifier = Modifier.testTag(RecompositionStabilityTest.SIBLING_TEXT_TAG),
        )
        ObservedGlideImageSlot(
            model = RecompositionStabilityTest.MODEL_SIBLING_IMAGE,
            contentDescription = Constants.DEFAULT_DESCRIPTION,
            modifier = Modifier.size(RecompositionStabilityTest.VIEW_SIZE_DP.dp),
            loading = state.loadingPlaceholder,
            options = state.fixedOptions,
            onComposed = { state.glideImageHostCompositions++ },
        )
        // Direct inline placeholder {} exercises Placeholder.OfComposable value equality +
        // skipping.
        GlideImage(
            model = RecompositionStabilityTest.MODEL_SIBLING_IMAGE,
            contentDescription = RecompositionStabilityTest.DIRECT_IMAGE_DESC,
            modifier = Modifier.size(RecompositionStabilityTest.VIEW_SIZE_DP.dp),
            loading =
                placeholder {
                    SideEffect { SiblingDirectCounters.glideImagePlaceholderCompositions++ }
                    Box(modifier = Modifier.fillMaxSize())
                },
            options = state.fixedOptions,
        )
        GlideSubcomposition(
            model = RecompositionStabilityTest.MODEL_SIBLING_SUB,
            modifier = Modifier.size(RecompositionStabilityTest.VIEW_SIZE_DP.dp),
            options = state.fixedOptions,
        ) {
            SideEffect { SiblingDirectCounters.subcompositionCompositions++ }
            when (this.state) {
                is RequestState.Loading ->
                    Box(
                        modifier =
                            Modifier.fillMaxSize()
                                .testTag(RecompositionStabilityTest.SUB_LOADING_TAG)
                    )
                is RequestState.Success ->
                    Image(
                        painter = painter,
                        contentDescription = RecompositionStabilityTest.SUB_IMAGE_DESC,
                        modifier =
                            Modifier.fillMaxSize()
                                .testTag(RecompositionStabilityTest.SUB_SUCCESS_TAG),
                    )
                is RequestState.Failure ->
                    Box(
                        modifier =
                            Modifier.fillMaxSize().testTag(RecompositionStabilityTest.SUB_ERROR_TAG)
                    )
            }
        }
    }
}

@Stable
private class LambdaStabilityTestState(val fixedOptions: GlideRequestOptions) {
    var strongSkipTick by mutableIntStateOf(0)
    var lambdaEpoch by mutableIntStateOf(0)
    var parentCompositions = 0
    var strongSkipImageCompositions = 0
    var strongSkipSubCompositions = 0
    var recreatedImageLoadingCompositions = 0
    var rememberedPainter: GlidePainter? = null

    val outerPriority = CorePriority.HIGH
    val outerTag = "captured-stable-tag"
    val observedStates = mutableListOf<Pair<Int, RequestState>>()
    val observedSuccessEpochs = mutableListOf<Int>()
    val observedFailureEpochs = mutableListOf<Int>()
    val seenTransforms = mutableListOf<(GlideRequestBuilder) -> GlideRequestBuilder>()
    val seenOnState = mutableListOf<(RequestState) -> Unit>()
    val seenOnSuccess = mutableListOf<(RequestState.Success) -> Unit>()
    val seenOnError = mutableListOf<(RequestState.Failure) -> Unit>()

    val strongSkipPlaceholder = placeholder { Box(modifier = Modifier.fillMaxSize()) }

    val recreatedPlaceholder = placeholder {
        SideEffect { recreatedImageLoadingCompositions++ }
        Box(modifier = Modifier.fillMaxSize())
    }

    @Suppress("LongParameterList")
    fun assertRecreatedLambdasDidNotRestartLoads(
        expectedParentCount: Int,
        initialPainter: GlidePainter,
        activeGateCancelled: Boolean,
        failureGateCancelled: Boolean,
        activeRequestCount: Int,
        failureRequestCount: Int,
    ) {
        assertEquals(expectedParentCount, parentCompositions)
        assertTrue(seenTransforms.size > 2)
        assertNotSame(seenTransforms.first(), seenTransforms.last())
        assertNotSame(seenOnState.first(), seenOnState.last())
        assertNotSame(seenOnSuccess.first(), seenOnSuccess.last())
        assertNotSame(seenOnError.first(), seenOnError.last())

        assertFalse(activeGateCancelled)
        assertFalse(failureGateCancelled)
        assertSame(initialPainter, rememberedPainter)
        assertEquals(
            RecompositionStabilityTest.EXPECTED_ACTIVE_LAMBDA_REQUEST_COUNT,
            activeRequestCount,
        )
        assertEquals(1, failureRequestCount)
        assertEquals(1, strongSkipImageCompositions)
        assertEquals(1, strongSkipSubCompositions)
        assertEquals(1, recreatedImageLoadingCompositions)
        assertEquals(1, LambdaDirectCounters.subcompositionLeafCompositions)
    }

    fun assertLatestCallbacksInvoked() {
        val latest = RecompositionStabilityTest.LAMBDA_TICK_COUNT
        assertTrue(observedSuccessEpochs.contains(latest))
        assertTrue(observedFailureEpochs.contains(latest))
        assertTrue(observedStates.any { (e, s) -> e == latest && s is RequestState.Success })
        assertTrue(observedStates.any { (e, s) -> e == latest && s is RequestState.Failure })
    }
}

@Stable
private data class RecreatedLambdaBundle(
    val transform: (GlideRequestBuilder) -> GlideRequestBuilder,
    val onState: (RequestState) -> Unit,
    val onSuccess: (RequestState.Success) -> Unit,
    val onError: (RequestState.Failure) -> Unit,
)

@Composable
private fun rememberRecreatedLambdaBundle(state: LambdaStabilityTestState): RecreatedLambdaBundle {
    val transform =
        remember(state.lambdaEpoch) {
            createRecreatedTransform(epoch = state.lambdaEpoch, priority = state.outerPriority)
                .also { state.seenTransforms.add(it) }
        }
    val onState =
        remember(state.lambdaEpoch) {
            createRecreatedOnState(epoch = state.lambdaEpoch) { epoch, reqState ->
                    state.observedStates.add(epoch to reqState)
                }
                .also { state.seenOnState.add(it) }
        }
    val onSuccess =
        remember(state.lambdaEpoch) {
            createRecreatedOnSuccess(epoch = state.lambdaEpoch) { epoch ->
                    state.observedSuccessEpochs.add(epoch)
                }
                .also { state.seenOnSuccess.add(it) }
        }
    val onError =
        remember(state.lambdaEpoch) {
            createRecreatedOnError(epoch = state.lambdaEpoch) { epoch ->
                    state.observedFailureEpochs.add(epoch)
                }
                .also { state.seenOnError.add(it) }
        }
    return RecreatedLambdaBundle(transform, onState, onSuccess, onError)
}

@Composable
private fun LambdaStabilityScene(state: LambdaStabilityTestState) {
    val callbacks = rememberRecreatedLambdaBundle(state)
    Column {
        SideEffect { state.parentCompositions++ }
        BasicText(
            text = "tick=${state.strongSkipTick},epoch=${state.lambdaEpoch}",
            modifier = Modifier.testTag(RecompositionStabilityTest.LAMBDA_TEXT_TAG),
        )
        StrongSkipGlideImageWithCallbacks(
            model = RecompositionStabilityTest.MODEL_LAMBDA_ACTIVE,
            contentDescription = RecompositionStabilityTest.STRONG_SKIP_IMAGE_DESC,
            loading = state.strongSkipPlaceholder,
            options = state.fixedOptions,
            onState = { reqState -> state.observedStates.add(-1 to reqState) },
            onSuccess = { if (state.outerTag.isNotEmpty()) state.observedSuccessEpochs.add(-1) },
            onError = { if (state.outerTag.isNotEmpty()) state.observedFailureEpochs.add(-1) },
            requestBuilderTransform = { builder -> builder.priority(state.outerPriority) },
            onComposed = { state.strongSkipImageCompositions++ },
        )
        StrongSkipSubcompositionWithCallbacks(
            model = RecompositionStabilityTest.MODEL_LAMBDA_ACTIVE,
            options = state.fixedOptions,
            onState = { reqState -> state.observedStates.add(-1 to reqState) },
            onSuccess = { if (state.outerTag.isNotEmpty()) state.observedSuccessEpochs.add(-1) },
            onError = { if (state.outerTag.isNotEmpty()) state.observedFailureEpochs.add(-1) },
            requestBuilderTransform = { builder -> builder.priority(state.outerPriority) },
            onComposed = { state.strongSkipSubCompositions++ },
        )
        RecreatedLambdaTargets(state = state, callbacks = callbacks)
    }
}

@Composable
@Suppress("LongParameterList")
private fun StrongSkipGlideImageWithCallbacks(
    model: Any?,
    contentDescription: String?,
    loading: Placeholder?,
    options: GlideRequestOptions,
    onState: (RequestState) -> Unit,
    onSuccess: (RequestState.Success) -> Unit,
    onError: (RequestState.Failure) -> Unit,
    requestBuilderTransform: (GlideRequestBuilder) -> GlideRequestBuilder,
    onComposed: () -> Unit,
) {
    SideEffect { onComposed() }
    GlideImage(
        model = model,
        contentDescription = contentDescription,
        modifier = Modifier.size(RecompositionStabilityTest.VIEW_SIZE_DP.dp),
        loading = loading,
        options = options,
        onState = onState,
        onSuccess = onSuccess,
        onError = onError,
        requestBuilderTransform = requestBuilderTransform,
    )
}

@Composable
@Suppress("LongParameterList")
private fun StrongSkipSubcompositionWithCallbacks(
    model: Any?,
    options: GlideRequestOptions,
    onState: (RequestState) -> Unit,
    onSuccess: (RequestState.Success) -> Unit,
    onError: (RequestState.Failure) -> Unit,
    requestBuilderTransform: (GlideRequestBuilder) -> GlideRequestBuilder,
    onComposed: () -> Unit,
) {
    SideEffect { onComposed() }
    GlideSubcomposition(
        model = model,
        modifier = Modifier.size(RecompositionStabilityTest.VIEW_SIZE_DP.dp),
        options = options,
        onState = onState,
        onSuccess = onSuccess,
        onError = onError,
        requestBuilderTransform = requestBuilderTransform,
    ) {
        Box(modifier = Modifier.fillMaxSize())
    }
}

@Composable
private fun RecreatedLambdaTargets(
    state: LambdaStabilityTestState,
    callbacks: RecreatedLambdaBundle,
) {
    GlideImage(
        model = RecompositionStabilityTest.MODEL_LAMBDA_ACTIVE,
        contentDescription = Constants.DEFAULT_DESCRIPTION,
        modifier = Modifier.size(RecompositionStabilityTest.VIEW_SIZE_DP.dp),
        loading = state.recreatedPlaceholder,
        options = state.fixedOptions,
        onState = callbacks.onState,
        onSuccess = callbacks.onSuccess,
        onError = callbacks.onError,
        requestBuilderTransform = callbacks.transform,
    )
    state.rememberedPainter =
        rememberGlidePainter(
            model = RecompositionStabilityTest.MODEL_LAMBDA_FAILURE,
            options = state.fixedOptions,
            onState = callbacks.onState,
            onSuccess = callbacks.onSuccess,
            onError = callbacks.onError,
            requestBuilderTransform = callbacks.transform,
        )
    GlideSubcomposition(
        model = RecompositionStabilityTest.MODEL_LAMBDA_ACTIVE,
        modifier = Modifier.size(RecompositionStabilityTest.VIEW_SIZE_DP.dp),
        options = state.fixedOptions,
        requestBuilderTransform = callbacks.transform,
        onState = callbacks.onState,
        onSuccess = callbacks.onSuccess,
        onError = callbacks.onError,
    ) {
        RecreatedSubcompositionLeaf(subScope = this)
    }
}

@Composable
private fun RecreatedSubcompositionLeaf(subScope: GlideSubcompositionScope) {
    SideEffect { LambdaDirectCounters.subcompositionLeafCompositions++ }
    if (subScope.state is RequestState.Loading) {
        Box(modifier = Modifier.fillMaxSize())
    }
}

@Stable
private class CrossFadeStabilityTestState(val fixedOptions: GlideRequestOptions) {
    val linearCrossFade =
        CrossFade(
            durationMillis = RecompositionStabilityTest.CROSSFADE_DURATION_MS,
            animationSpec =
                tween(
                    durationMillis = RecompositionStabilityTest.CROSSFADE_DURATION_MS,
                    easing = LinearEasing,
                ),
        )
    val loadingPainter = CountingDrawPainter(Color.Gray)
    var parentCompositions = 0
    var glideImageHostCompositions = 0
    var subcompositionCompositions = 0
    var painterHostCompositions = 0
    var subPainter: GlidePainter? = null
    var standalonePainter: GlidePainter? = null

    fun snapshotCounts(): List<Int> =
        listOf(
            parentCompositions,
            glideImageHostCompositions,
            painterHostCompositions,
            subcompositionCompositions,
        )
}

@Composable
private fun CrossFadeStabilityScene(state: CrossFadeStabilityTestState) {
    Column {
        SideEffect { state.parentCompositions++ }
        ObservedGlideImageSlot(
            model = RecompositionStabilityTest.MODEL_CROSSFADE_IMAGE,
            contentDescription = Constants.DEFAULT_DESCRIPTION,
            modifier = Modifier.size(RecompositionStabilityTest.VIEW_SIZE_DP.dp),
            loading = placeholder(state.loadingPainter),
            options = state.fixedOptions,
            transition = state.linearCrossFade,
            onComposed = { state.glideImageHostCompositions++ },
        )
        ObservedRememberedPainterImage(
            model = RecompositionStabilityTest.MODEL_CROSSFADE_IMAGE,
            contentDescription = RecompositionStabilityTest.PAINTER_HOST_DESC,
            modifier = Modifier.size(RecompositionStabilityTest.VIEW_SIZE_DP.dp),
            loading = state.loadingPainter,
            options = state.fixedOptions,
            transition = state.linearCrossFade,
            onComposed = { painter ->
                state.painterHostCompositions++
                state.standalonePainter = painter
            },
        )
        GlideSubcomposition(
            model = RecompositionStabilityTest.MODEL_CROSSFADE_SUB,
            modifier = Modifier.size(RecompositionStabilityTest.VIEW_SIZE_DP.dp),
            options = state.fixedOptions,
            transition = state.linearCrossFade,
        ) {
            SideEffect { state.subcompositionCompositions++ }
            state.subPainter = assertIs<GlidePainter>(painter)
            Image(
                painter = painter,
                contentDescription = RecompositionStabilityTest.SUB_IMAGE_DESC,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private fun rememberFixedSizeOptions(width: Int, height: Int): GlideRequestOptions =
    glideRequestOptions {
        overrideSize = GlideSize(width, height)
    }

private fun createRecreatedTransform(
    epoch: Int,
    priority: CorePriority,
): (GlideRequestBuilder) -> GlideRequestBuilder = { builder ->
    if (epoch >= 0) builder.priority(priority) else builder
}

private fun createRecreatedOnState(
    epoch: Int,
    sink: (Int, RequestState) -> Unit,
): (RequestState) -> Unit = { reqState -> sink(epoch, reqState) }

private fun createRecreatedOnSuccess(
    epoch: Int,
    sink: (Int) -> Unit,
): (RequestState.Success) -> Unit = { sink(epoch) }

private fun createRecreatedOnError(
    epoch: Int,
    sink: (Int) -> Unit,
): (RequestState.Failure) -> Unit = { sink(epoch) }

@Composable
@Suppress("LongParameterList")
private fun ObservedGlideImageSlot(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier,
    loading: Placeholder?,
    options: GlideRequestOptions,
    transition: Transition.Factory = DoNotTransition,
    onComposed: () -> Unit,
) {
    SideEffect { onComposed() }
    GlideImage(
        model = model,
        contentDescription = contentDescription,
        modifier = modifier,
        loading = loading,
        transition = transition,
        options = options,
    )
}

@Composable
@Suppress("LongParameterList")
private fun ObservedRememberedPainterImage(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier,
    loading: Painter?,
    options: GlideRequestOptions,
    transition: Transition.Factory,
    onComposed: (GlidePainter) -> Unit,
) {
    val painter =
        rememberGlidePainter(
            model = model,
            loading = loading,
            transition = transition,
            options = options,
        )
    SideEffect { onComposed(painter) }
    Image(painter = painter, contentDescription = contentDescription, modifier = modifier)
}

@Stable
private class PreviewStabilityTestState {
    var tick by mutableIntStateOf(0)
    var parentCompositions = 0
    var previewHostCompositions = 0
    var observedPainter: GlidePainter? = null
    val loadingPainter = CountingDrawPainter(Color.Cyan)
}

@Composable
private fun PreviewStabilityScene(state: PreviewStabilityTestState) {
    Column {
        SideEffect { state.parentCompositions++ }
        BasicText(
            text = "tick=${state.tick}",
            modifier = Modifier.testTag(RecompositionStabilityTest.PREVIEW_TICK_TAG),
        )
        InspectionPainterHost(
            model = RecompositionStabilityTest.MODEL_PREVIEW_STABILITY,
            loading = state.loadingPainter,
            onComposed = { painter ->
                state.previewHostCompositions++
                state.observedPainter = painter
            },
        )
    }
}

@Composable
private fun InspectionPainterHost(
    model: String,
    loading: CountingDrawPainter,
    onComposed: (GlidePainter) -> Unit,
) {
    check(LocalInspectionMode.current)
    val painter =
        rememberGlidePainter(
            model = model,
            loading = loading,
            requestBuilderTransform = {
                error("requestBuilderTransform must not run in LocalInspectionMode")
            },
        )
    SideEffect { onComposed(painter) }
    Image(
        painter = painter,
        contentDescription = RecompositionStabilityTest.PREVIEW_IMAGE_DESC,
        modifier = Modifier.size(RecompositionStabilityTest.VIEW_SIZE_DP.dp),
    )
}

@Stable
private class CountingDrawPainter(color: Color) : Painter() {
    private val delegate = ColorPainter(color)
    private var lastAlpha: Float = DefaultAlpha
    private var lastColorFilter: ColorFilter? = null

    var drawCount: Int = 0
        private set

    override val intrinsicSize: Size
        get() = delegate.intrinsicSize

    override fun DrawScope.onDraw() {
        drawCount++
        with(delegate) { draw(size = size, alpha = lastAlpha, colorFilter = lastColorFilter) }
    }

    override fun applyAlpha(alpha: Float): Boolean {
        lastAlpha = alpha
        return true
    }

    override fun applyColorFilter(colorFilter: ColorFilter?): Boolean {
        lastColorFilter = colorFilter
        return true
    }
}

private fun findSizeObservingElement(modifier: Modifier): Any? =
    modifier.foldIn<Any?>(null) { found, element ->
        found ?: (element as? SizeObservingModifierElement)
    }

@Stable
private class ModifierMutationTestState {
    var modifierEpoch by mutableIntStateOf(0)
    var clickedEpoch = -1
    var imageLoadingCallbacks = 0
    var imageSuccessCallbacks = 0
    var subLoadingCallbacks = 0
    var subSuccessCallbacks = 0
    var subPainter: GlidePainter? = null
    var latestSubState: RequestState? = null

    fun assertSingleInFlightRequests(
        imageCount: Int,
        subCount: Int,
        imageCancelled: Boolean,
        subCancelled: Boolean,
        initialSubPainter: GlidePainter,
    ) {
        assertFalse(imageCancelled)
        assertFalse(subCancelled)
        assertEquals(1, imageCount)
        assertEquals(1, subCount)
        assertSame(initialSubPainter, subPainter)
        assertEquals(1, imageLoadingCallbacks)
        assertEquals(0, imageSuccessCallbacks)
        assertEquals(1, subLoadingCallbacks)
        assertEquals(0, subSuccessCallbacks)
    }
}

@Composable
private fun ModifierMutationScene(state: ModifierMutationTestState) {
    val epoch = state.modifierEpoch
    val dynamicColor = if (epoch % 2 == 0) Color.DarkGray else Color.LightGray
    val dynamicSize =
        (RecompositionStabilityTest.VIEW_SIZE_DP +
                epoch * RecompositionStabilityTest.MODIFIER_STEP_DP)
            .dp
    val imageModifier =
        Modifier.size(dynamicSize)
            .background(dynamicColor)
            .clickable { state.clickedEpoch = epoch }
            .testTag(RecompositionStabilityTest.MODIFIER_IMAGE_TAG)
    val subModifier =
        Modifier.size(dynamicSize).background(dynamicColor).clickable { state.clickedEpoch = epoch }
    Column {
        GlideImage(
            model = RecompositionStabilityTest.MODEL_MODIFIER_IMAGE,
            contentDescription = RecompositionStabilityTest.MODIFIER_IMAGE_DESC,
            modifier = imageModifier,
            loading =
                placeholder {
                    Box(
                        modifier =
                            Modifier.fillMaxSize()
                                .testTag(RecompositionStabilityTest.MODIFIER_IMAGE_LOADING_TAG)
                    )
                },
            onState = { reqState ->
                if (reqState is RequestState.Loading) {
                    state.imageLoadingCallbacks++
                }
            },
            onSuccess = { state.imageSuccessCallbacks++ },
        )
        GlideSubcomposition(
            model = RecompositionStabilityTest.MODEL_MODIFIER_SUB,
            modifier = subModifier,
            onState = { reqState ->
                if (reqState is RequestState.Loading) {
                    state.subLoadingCallbacks++
                }
            },
            onSuccess = { state.subSuccessCallbacks++ },
        ) {
            state.subPainter = assertIs<GlidePainter>(painter)
            state.latestSubState = this.state
            ModifierMutationSubcompositionContent(state = this.state, painter = painter)
        }
    }
}

@Composable
private fun ModifierMutationSubcompositionContent(state: RequestState, painter: Painter) {
    when (state) {
        is RequestState.Loading ->
            Box(
                modifier =
                    Modifier.fillMaxSize()
                        .testTag(RecompositionStabilityTest.MODIFIER_SUB_LOADING_TAG)
            )
        is RequestState.Success ->
            Image(
                painter = painter,
                contentDescription = RecompositionStabilityTest.MODIFIER_SUB_IMAGE_DESC,
                modifier =
                    Modifier.fillMaxSize()
                        .testTag(RecompositionStabilityTest.MODIFIER_SUB_SUCCESS_TAG),
            )
        is RequestState.Failure ->
            Box(
                modifier =
                    Modifier.fillMaxSize()
                        .testTag(RecompositionStabilityTest.MODIFIER_SUB_ERROR_TAG)
            )
    }
}

@Stable
private class ResizeRequestStabilityState(initialDp: Dp) {
    var boxDp by mutableStateOf(initialDp)
    var imageModel by mutableStateOf(RecompositionStabilityTest.MODEL_RESIZE_IMAGE_1)
    var subModel by mutableStateOf(RecompositionStabilityTest.MODEL_RESIZE_SUB_1)
    var contentScale by mutableStateOf(ContentScale.Fit)
    var subOptions by mutableStateOf(GlideRequestOptions.DEFAULT)
}

@Composable
private fun ResizeRequestStabilityScene(state: ResizeRequestStabilityState) {
    Column {
        GlideImage(
            model = state.imageModel,
            contentDescription = RecompositionStabilityTest.MODIFIER_IMAGE_DESC,
            modifier =
                Modifier.size(state.boxDp).testTag(RecompositionStabilityTest.RESIZE_IMAGE_TAG),
            contentScale = state.contentScale,
        )
        GlideSubcomposition(
            model = state.subModel,
            modifier = Modifier.size(state.boxDp),
            options = state.subOptions,
        ) {
            if (this.state is RequestState.Success) {
                Image(
                    painter = painter,
                    contentDescription = RecompositionStabilityTest.MODIFIER_SUB_IMAGE_DESC,
                    modifier =
                        Modifier.fillMaxSize()
                            .testTag(RecompositionStabilityTest.RESIZE_SUB_SUCCESS_TAG),
                )
            } else {
                Box(modifier = Modifier.fillMaxSize())
            }
        }
    }
}
