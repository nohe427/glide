@file:OptIn(ExperimentalTestApi::class)
@file:Suppress("TooManyFunctions")

package com.bumptech.glide.compose.test

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.CrossFade
import com.bumptech.glide.compose.CrossFadePainter
import com.bumptech.glide.compose.GlideImage
import com.bumptech.glide.compose.GlideLifecycleStatus
import com.bumptech.glide.compose.GlidePainter
import com.bumptech.glide.compose.GlideRequestStateKey
import com.bumptech.glide.compose.GlideSize
import com.bumptech.glide.compose.GlideSubcomposition
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.compose.glideSemantics
import com.bumptech.glide.compose.placeholder
import com.bumptech.glide.compose.toPainter
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.LoadState
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

abstract class GlideComposeTestHarnessSelfTest {
    @Test
    fun controlledLoadGate_pausesInLoadingThenCompletesWithExpectedSemanticsAndPainterIdentity() =
        runGlideComposeTest {
            val gate = fakeRequestManager.gate(MODEL_GATED_SUCCESS, CoreDataSource.REMOTE)
            var recompositionBump by mutableStateOf(0)

            setContentWithDescription { description ->
                Box {
                    GlideImage(
                        model = MODEL_GATED_SUCCESS,
                        contentDescription = description,
                        modifier = Modifier.size(VIEW_SIZE_DP.dp),
                        loading =
                            placeholder {
                                Box(modifier = Modifier.fillMaxSize().testTag(LOADING_TAG))
                            },
                    )
                    BasicText(text = "bump=$recompositionBump")
                }
            }

            advanceUntilRequestIdle()
            gate.awaitStarted()
            assertTrue(gate.isStarted)
            assertFalse(gate.isCompleted)

            onNodeWithTag(LOADING_TAG).assertIsDisplayed()
            onNodeWithDefaultContentDescription()
                .assertHasImageRole()
                .assert(expectLoadingRequestState())
                .assert(expectNoImage())

            val loadedImage =
                TestPlatformImageFactory.createSolid(
                    width = IMG_W,
                    height = IMG_H,
                    argb = COLOR_BLUE,
                )
            gate.complete(loadedImage, CoreDataSource.REMOTE)
            advanceUntilRequestIdle()

            assertTrue(gate.isCompleted)
            assertFalse(gate.isFailed)
            assertFalse(gate.isCancelled)
            onNodeWithTag(LOADING_TAG).assertDoesNotExist()

            val semanticsNode = onNodeWithDefaultContentDescription().fetchSemanticsNode()
            val successState =
                assertIs<RequestState.Success>(semanticsNode.config[GlideRequestStateKey].value)
            val expectedPainter = successState.painter

            onNodeWithDefaultContentDescription()
                .assert(
                    expectRequestState(RequestState.Success(expectedPainter, CoreDataSource.REMOTE))
                )
                .assert(expectDisplayedImageSize(IMG_W, IMG_H))
                .assert(expectDataSource(CoreDataSource.REMOTE))
                .assert(expectSamePainterInstance(expectedPainter))

            recompositionBump++
            advanceUntilRequestIdle()

            onNodeWithDefaultContentDescription().assertDisplaysSamePainterInstance(expectedPainter)
        }

    @Test
    fun controlledLoadGate_failTransitionsToFailurePlaceholderAndNoImage() = runGlideComposeTest {
        val gate = fakeRequestManager.gate(MODEL_GATED_FAILURE, CoreDataSource.REMOTE)
        setContentWithDescription { description ->
            GlideImage(
                model = MODEL_GATED_FAILURE,
                contentDescription = description,
                modifier = Modifier.size(VIEW_SIZE_DP.dp),
                loading =
                    placeholder { Box(modifier = Modifier.fillMaxSize().testTag(LOADING_TAG)) },
                failure =
                    placeholder { Box(modifier = Modifier.fillMaxSize().testTag(FAILURE_TAG)) },
            )
        }

        advanceUntilRequestIdle()
        gate.awaitStarted()
        onNodeWithTag(LOADING_TAG).assertIsDisplayed()
        onNodeWithDefaultContentDescription()
            .assert(expectLoadingRequestState())
            .assert(expectNoImage())

        val rootCause = IllegalStateException("Simulated 500 server error")
        gate.fail(rootCause)
        advanceUntilRequestIdle()

        assertTrue(gate.isCompleted)
        assertTrue(gate.isFailed)
        onNodeWithTag(LOADING_TAG).assertDoesNotExist()
        onNodeWithTag(FAILURE_TAG).assertIsDisplayed()

        onNodeWithDefaultContentDescription()
            .assert(expectFailureRequestState())
            .assert(expectNoImage())

        val failureState =
            assertIs<RequestState.Failure>(
                onNodeWithDefaultContentDescription()
                    .fetchSemanticsNode()
                    .config[GlideRequestStateKey]
                    .value
            )
        val glideException = assertIs<CoreGlideException>(failureState.throwable)
        assertTrue(glideException.getRootCauses().contains(rootCause))
    }

    @Test
    fun immediateMemoryCacheHit_reportsMemoryCacheDataSourceAndIsInMemoryCache() =
        runGlideComposeTest {
            val seededImage = TestPlatformImageFactory.createSolid(IMG_W, IMG_H, argb = COLOR_GREEN)
            val seededBuilder =
                fakeRequestManager.load(MODEL_MEMORY_SEEDED).override(IMG_W, IMG_H).centerCrop()
            fakeRequestManager.seedMemoryCache(seededBuilder, seededImage)
            assertTrue(fakeRequestManager.isInMemoryCache(seededBuilder))
            assertTrue(fakeRequestManager.isInMemoryCache(MODEL_MEMORY_SEEDED, IMG_W, IMG_H))

            val fastImage = TestPlatformImageFactory.createSolid(ALT_W, ALT_H, argb = COLOR_RED)
            fakeRequestManager.succeedFromMemory(MODEL_MEMORY_FAST, fastImage)
            assertTrue(fakeRequestManager.isInMemoryCache(MODEL_MEMORY_FAST))

            var crossFadePainter: CrossFadePainter? = null
            setContent {
                GlideImage(
                    model = MODEL_MEMORY_SEEDED,
                    contentDescription = SEEDED_DESC,
                    modifier = Modifier.size(VIEW_SIZE_DP.dp),
                    requestBuilderTransform = { it.override(IMG_W, IMG_H).centerCrop() },
                )
                MemoryCacheSubcompositionContent { crossFadePainter = it }
            }

            advanceUntilRequestIdle()
            onNodeWithDefaultContentDescription()
                .assert(expectDataSource(CoreDataSource.MEMORY_CACHE))
                .assert(expectDisplayedImageSize(ALT_W, ALT_H))

            val activeCrossFade = assertNotNull(crossFadePainter)
            assertEquals(CoreDataSource.MEMORY_CACHE, activeCrossFade.dataSource)
            assertEquals(1f, activeCrossFade.progress)
            assertFalse(activeCrossFade.isRunning)

            val recordedSeeded = fakeRequestManager.requestsFor(MODEL_MEMORY_SEEDED).single()
            assertEquals(CoreDataSource.MEMORY_CACHE, recordedSeeded.dataSource)
            assertEquals(1, recordedSeeded.completionCount)
        }

    @Test
    fun progressiveThumbnailToFullsize_updatesComposedImageAcrossEmissions() = runGlideComposeTest {
        val thumbImage = TestPlatformImageFactory.createSolid(THUMB_W, THUMB_H, argb = COLOR_GRAY)
        val fullImage = TestPlatformImageFactory.createSolid(ALT_W, ALT_H, argb = COLOR_BLUE)
        val gate = fakeRequestManager.gate(MODEL_PROGRESSIVE_FLOW)

        fakeRequestManager.setBehavior(
            MODEL_PROGRESSIVE_IMAGE,
            FakeRequestBehavior.Progressive(
                FakeRequestBehavior.Progressive.Emission(
                    thumbImage,
                    CoreDataSource.DATA_DISK_CACHE,
                ),
                FakeRequestBehavior.Progressive.Emission(fullImage, CoreDataSource.REMOTE),
            ),
        )

        setContent {
            ProgressiveFlowBox(fakeRequestManager, MODEL_PROGRESSIVE_FLOW)
            GlideImage(
                model = MODEL_PROGRESSIVE_IMAGE,
                contentDescription = PROGRESSIVE_IMAGE_DESC,
                modifier = Modifier.size(VIEW_SIZE_DP.dp),
            )
        }

        advanceUntilRequestIdle()
        gate.awaitStarted()
        onNodeWithDefaultContentDescription()
            .assert(expectLoadingRequestState())
            .assert(expectNoImage())

        gate.emit(thumbImage, CoreDataSource.DATA_DISK_CACHE)
        advanceUntilRequestIdle()
        onNodeWithDefaultContentDescription()
            .assert(expectDisplayedImageSize(THUMB_W, THUMB_H))
            .assert(expectDataSource(CoreDataSource.DATA_DISK_CACHE))

        gate.complete(fullImage, CoreDataSource.REMOTE)
        advanceUntilRequestIdle()
        onNodeWithDefaultContentDescription()
            .assert(expectDisplayedImageSize(ALT_W, ALT_H))
            .assert(expectDataSource(CoreDataSource.REMOTE))

        assertEquals(
            listOf(
                thumbImage to CoreDataSource.DATA_DISK_CACHE,
                fullImage to CoreDataSource.REMOTE,
            ),
            gate.emittedResults,
        )
        assertEquals(
            2,
            onAllNodes(expectDisplayedImageSize(ALT_W, ALT_H)).fetchSemanticsNodes().size,
        )
    }

    @Test
    fun recordedRequests_inspectsConfigAndCancelsOnForgotten() = runGlideComposeTest {
        val gate = fakeRequestManager.gate(MODEL_CANCEL_ON_FORGOTTEN)
        var mountCancellable by mutableStateOf(true)

        setContent {
            if (mountCancellable) {
                GlideImage(
                    model = MODEL_CANCEL_ON_FORGOTTEN,
                    contentDescription = Constants.DEFAULT_DESCRIPTION,
                    modifier = Modifier.size(VIEW_SIZE_DP.dp),
                )
            }
        }

        advanceUntilRequestIdle()
        gate.awaitStarted()
        assertTrue(gate.isStarted)
        assertFalse(gate.isCancelled)

        mountCancellable = false
        advanceUntilRequestIdle()

        onNodeWithDefaultContentDescription().assertDoesNotExist()
        assertTrue(gate.isCancelled)
        val cancelledRecord = fakeRequestManager.requestsFor(MODEL_CANCEL_ON_FORGOTTEN).single()
        assertTrue(cancelledRecord.isCancelled)
        assertEquals(1, cancelledRecord.startCount)
        assertEquals(0, cancelledRecord.completionCount)
    }

    @Test
    fun zeroSizeModifier_defersRequestUntilPositiveLayoutSizeAndRecordsConfig() =
        runGlideComposeTest {
            val expectedPx = with(density) { VIEW_SIZE_DP.dp.roundToPx() }
            val loadedImage =
                TestPlatformImageFactory.createSolid(expectedPx, expectedPx, argb = COLOR_GREEN)
            val signature = CoreObjectKey("sig-v1")
            fakeRequestManager.succeed(MODEL_ZERO_DEFERRED, loadedImage, CoreDataSource.LOCAL)
            var deferredBoxDp by mutableStateOf(0.dp)

            setContentWithDescription { description ->
                GlideImage(
                    model = MODEL_ZERO_DEFERRED,
                    contentDescription = description,
                    modifier = Modifier.size(deferredBoxDp),
                    requestBuilderTransform = {
                        it.centerCrop()
                            .priority(CorePriority.HIGH)
                            .signature(signature)
                            .skipMemoryCache(true)
                    },
                )
            }

            advanceUntilRequestIdle()
            assertTrue(fakeRequestManager.requestsFor(MODEL_ZERO_DEFERRED).isEmpty())
            onNodeWithDefaultContentDescription()
                .assert(expectLoadingRequestState())
                .assert(expectNoImage())

            deferredBoxDp = VIEW_SIZE_DP.dp
            advanceUntilRequestIdle()

            val record = fakeRequestManager.requestsFor(MODEL_ZERO_DEFERRED).single()
            assertEquals(MODEL_ZERO_DEFERRED, record.model)
            assertEquals(GlideSize(expectedPx, expectedPx), record.size)
            assertEquals(expectedPx, record.width)
            assertEquals(expectedPx, record.height)
            assertEquals(CorePriority.HIGH, record.config.priority)
            assertEquals(signature, record.config.signature)
            assertEquals(
                CoreDownsampleStrategy.CENTER_OUTSIDE,
                record.config.options.get(CoreDownsampleStrategy.OPTION),
            )
            assertFalse(record.config.isMemoryCacheable)
            assertEquals(1, record.startCount)
            assertEquals(1, record.completionCount)
            assertEquals(0, record.failureCount)
            assertFalse(record.isCancelled)
            assertEquals(CoreDataSource.LOCAL, record.dataSource)
        }

    @Test
    fun clearOnStop_clearsOnStopLifecycleAndReloadsOnStartLifecycle() = runGlideComposeTest {
        val firstImage =
            TestPlatformImageFactory.createSolid(width = IMG_W, height = IMG_H, argb = COLOR_RED)
        val secondImage =
            TestPlatformImageFactory.createSolid(width = ALT_W, height = ALT_H, argb = COLOR_BLUE)
        fakeRequestManager.enqueueBehavior(
            MODEL_LIFECYCLE,
            FakeRequestBehavior.ImmediateSuccess(firstImage, CoreDataSource.LOCAL),
            FakeRequestBehavior.ImmediateSuccess(secondImage, CoreDataSource.REMOTE),
        )

        setContentWithDescription { description ->
            GlideImage(
                model = MODEL_LIFECYCLE,
                contentDescription = description,
                modifier = Modifier.size(VIEW_SIZE_DP.dp),
                requestBuilderTransform = { it.skipMemoryCache(true).clearOnStop(true) },
            )
        }

        advanceUntilRequestIdle()
        assertTrue(lifecycleState.isStarted)
        onNodeWithDefaultContentDescription()
            .assert(expectSuccessRequestState())
            .assert(expectDataSource(CoreDataSource.LOCAL))
            .assert(expectDisplayedImageSize(IMG_W, IMG_H))

        stopLifecycle()
        advanceUntilRequestIdle()

        assertEquals(GlideLifecycleStatus.STOPPED, lifecycleState.status)
        assertFalse(lifecycleState.isStarted)
        onNodeWithDefaultContentDescription()
            .assert(expectLoadingRequestState())
            .assert(expectNoImage())

        startLifecycle()
        advanceUntilRequestIdle()

        assertEquals(GlideLifecycleStatus.STARTED, lifecycleState.status)
        assertTrue(lifecycleState.isStarted)
        onNodeWithDefaultContentDescription()
            .assert(expectSuccessRequestState())
            .assert(expectDataSource(CoreDataSource.REMOTE))
            .assert(expectDisplayedImageSize(ALT_W, ALT_H))

        assertEquals(2, fakeRequestManager.requestsFor(MODEL_LIFECYCLE).size)
    }

    @Test
    fun glideSubcomposition_transitionsLoadingToSuccessAndFailure() = runGlideComposeTest {
        val successGate = fakeRequestManager.gate(MODEL_SUBCOMPOSITION_OK)
        val failGate = fakeRequestManager.gate(MODEL_SUBCOMPOSITION_FAIL)
        var capturedSuccessState: RequestState.Success? = null
        var capturedFailureState: RequestState.Failure? = null

        setContent {
            TrackedSubcomposition(
                model = MODEL_SUBCOMPOSITION_OK,
                loadingTag = SUB_OK_LOADING_TAG,
                successTag = SUB_OK_SUCCESS_TAG,
                failureTag = SUB_OK_FAIL_TAG,
                onResult = { state ->
                    if (state is RequestState.Success) {
                        capturedSuccessState = state
                    }
                },
            )
            TrackedSubcomposition(
                model = MODEL_SUBCOMPOSITION_FAIL,
                loadingTag = SUB_FAIL_LOADING_TAG,
                successTag = SUB_FAIL_SUCCESS_TAG,
                failureTag = SUB_FAIL_ERROR_TAG,
                onResult = { state ->
                    if (state is RequestState.Failure) {
                        capturedFailureState = state
                    }
                },
            )
        }

        advanceUntilRequestIdle()
        successGate.awaitStarted()
        failGate.awaitStarted()

        onNodeWithTag(SUB_OK_LOADING_TAG).assertIsDisplayed()
        onNodeWithTag(SUB_OK_SUCCESS_TAG).assertDoesNotExist()
        onNodeWithTag(SUB_FAIL_LOADING_TAG).assertIsDisplayed()
        onNodeWithTag(SUB_FAIL_ERROR_TAG).assertDoesNotExist()

        val image = TestPlatformImageFactory.createSolid(IMG_W, IMG_H, argb = COLOR_GREEN)
        val failureCause = IllegalStateException("Subcomposition error")
        successGate.complete(image, CoreDataSource.REMOTE)
        failGate.fail(failureCause)
        advanceUntilRequestIdle()

        onNodeWithTag(SUB_OK_LOADING_TAG).assertDoesNotExist()
        onNodeWithTag(SUB_OK_SUCCESS_TAG).assertIsDisplayed()
        onNodeWithTag(SUB_FAIL_LOADING_TAG).assertDoesNotExist()
        onNodeWithTag(SUB_FAIL_ERROR_TAG).assertIsDisplayed()

        val success = assertNotNull(capturedSuccessState)
        assertEquals(CoreDataSource.REMOTE, success.dataSource)
        assertEquals(Size(IMG_W.toFloat(), IMG_H.toFloat()), success.painter.intrinsicSize)

        val failure = assertNotNull(capturedFailureState)
        val glideException = assertIs<CoreGlideException>(failure.throwable)
        assertTrue(glideException.getRootCauses().contains(failureCause))
    }

    @Test
    fun manualClockMode_advanceUntilRequestIdleAndLocalsWorkDeterministically() =
        runGlideComposeTest(autoAdvanceClock = false) {
            assertFalse(mainClock.autoAdvance)
            val gate = fakeRequestManager.gate(MODEL_MANUAL_CLOCK)
            var observedInspectionMode = false
            var observedDirection = LayoutDirection.Ltr

            setContentWithLocals(inspectionMode = false, layoutDirection = LayoutDirection.Rtl) {
                observedInspectionMode = LocalInspectionMode.current
                observedDirection = LocalLayoutDirection.current
                GlideImage(
                    model = MODEL_MANUAL_CLOCK,
                    contentDescription = Constants.DEFAULT_DESCRIPTION,
                    modifier = Modifier.size(VIEW_SIZE_DP.dp),
                    requestBuilderTransform = { it.skipMemoryCache(true).clearOnStop(true) },
                )
            }

            advanceUntilRequestIdle()
            gate.awaitStarted()
            assertFalse(mainClock.autoAdvance)
            assertFalse(observedInspectionMode)
            assertEquals(LayoutDirection.Rtl, observedDirection)
            onNodeWithDefaultContentDescription().assert(expectLoadingRequestState())

            val loadedImage =
                TestPlatformImageFactory.createSolid(
                    width = IMG_W,
                    height = IMG_H,
                    argb = COLOR_BLUE,
                )
            gate.complete(loadedImage, CoreDataSource.REMOTE)
            advanceUntilRequestIdle()

            onNodeWithDefaultContentDescription()
                .assert(expectSuccessRequestState())
                .assert(expectDisplayedImageSize(IMG_W, IMG_H))

            stopLifecycle()
            advanceUntilRequestIdle()
            onNodeWithDefaultContentDescription()
                .assert(expectLoadingRequestState())
                .assert(expectNoImage())
        }

    @Test
    fun finallyCleanup_cancelsPendingGatesOnException(): kotlinx.coroutines.test.TestResult {
        val manager = FakeGlideRequestManager()
        val activeGate = manager.gate(MODEL_EXCEPTION_ACTIVE)
        val unstartedGate = manager.gate(MODEL_EXCEPTION_UNSTARTED)
        return assertGlideComposeTestFails(
            expectedMessage = "Simulated test failure inside runGlideComposeTest",
            runTestBlock = {
                runGlideComposeTest(fakeRequestManager = manager) {
                    setContent {
                        GlideImage(
                            model = MODEL_EXCEPTION_ACTIVE,
                            contentDescription = Constants.DEFAULT_DESCRIPTION,
                            modifier = Modifier.size(VIEW_SIZE_DP.dp),
                        )
                    }
                    advanceUntilRequestIdle()
                    activeGate.awaitStarted()
                    assertTrue(activeGate.isStarted)
                    assertFalse(activeGate.isCancelled)
                    assertFalse(unstartedGate.isCancelled)
                    error("Simulated test failure inside runGlideComposeTest")
                }
            },
            verifyAfterFailure = {
                assertTrue(activeGate.isCancelled)
                assertTrue(unstartedGate.isCancelled)
                assertFalse(activeGate.isCompleted)
                manager.tearDown()
            },
        )
    }

    @Composable
    private fun MemoryCacheSubcompositionContent(onCrossFadeCaptured: (CrossFadePainter?) -> Unit) {
        GlideSubcomposition(
            model = MODEL_MEMORY_FAST,
            modifier = Modifier.size(VIEW_SIZE_DP.dp),
            transition = CrossFade(durationMillis = CROSSFADE_MS),
        ) {
            val glidePainter = assertIs<GlidePainter>(painter)
            onCrossFadeCaptured(glidePainter.activeDelegatePainter as? CrossFadePainter)
            Image(
                painter = painter,
                contentDescription = Constants.DEFAULT_DESCRIPTION,
                modifier =
                    Modifier.size(VIEW_SIZE_DP.dp)
                        .glideSemantics(
                            contentDescription = Constants.DEFAULT_DESCRIPTION,
                            displayedImageState = glidePainter.currentImageHolder,
                            requestState = glidePainter.requestStateHolder,
                        ),
            )
        }
    }

    @Composable
    private fun ProgressiveFlowBox(fakeRequestManager: FakeGlideRequestManager, model: String) {
        val observedImageState = remember { mutableStateOf<PlatformImage?>(null) }
        val observedRequestState = remember { mutableStateOf<RequestState>(RequestState.Loading) }
        LaunchedEffect(model) {
            fakeRequestManager.loadFlow(model, GlideSize(ALT_W, ALT_H)).collect { state ->
                when (state) {
                    is LoadState.Loading -> observedRequestState.value = RequestState.Loading
                    is LoadState.Success -> {
                        observedImageState.value = state.value
                        observedRequestState.value =
                            RequestState.Success(
                                painter = state.value.toPainter(),
                                dataSource = state.dataSource,
                            )
                    }
                    is LoadState.Failure -> {
                        observedImageState.value = null
                        observedRequestState.value = RequestState.Failure(state.exception)
                    }
                }
            }
        }
        Box(
            modifier =
                Modifier.size(VIEW_SIZE_DP.dp)
                    .glideSemantics(
                        contentDescription = Constants.DEFAULT_DESCRIPTION,
                        displayedImageState = observedImageState,
                        requestState = observedRequestState,
                    )
        )
    }

    @Composable
    private fun TrackedSubcomposition(
        model: String,
        loadingTag: String,
        successTag: String,
        failureTag: String,
        onResult: (RequestState) -> Unit,
    ) {
        GlideSubcomposition(model = model, modifier = Modifier.size(VIEW_SIZE_DP.dp)) {
            when (val current = state) {
                is RequestState.Loading ->
                    Box(modifier = Modifier.fillMaxSize().testTag(loadingTag))
                is RequestState.Success -> {
                    onResult(current)
                    Image(
                        painter = painter,
                        contentDescription = successTag,
                        modifier = Modifier.fillMaxSize().testTag(successTag),
                    )
                }
                is RequestState.Failure -> {
                    onResult(current)
                    Box(modifier = Modifier.fillMaxSize().testTag(failureTag))
                }
            }
        }
    }

    private companion object {
        private const val VIEW_SIZE_DP = 40
        private const val IMG_W = 64
        private const val IMG_H = 48
        private const val ALT_W = 128
        private const val ALT_H = 96
        private const val THUMB_W = 16
        private const val THUMB_H = 12
        private const val CROSSFADE_MS = 250

        private const val COLOR_RED = 0xFFFF0000.toInt()
        private const val COLOR_GREEN = 0xFF00FF00.toInt()
        private const val COLOR_BLUE = 0xFF0000FF.toInt()
        private const val COLOR_GRAY = 0xFF888888.toInt()

        private const val MODEL_GATED_SUCCESS = "harness://gated-success"
        private const val MODEL_GATED_FAILURE = "harness://gated-failure"
        private const val MODEL_MEMORY_SEEDED = "harness://memory-seeded"
        private const val MODEL_MEMORY_FAST = "harness://memory-fast"
        private const val MODEL_PROGRESSIVE_FLOW = "harness://progressive-flow"
        private const val MODEL_PROGRESSIVE_IMAGE = "harness://progressive-image"
        private const val MODEL_ZERO_DEFERRED = "harness://zero-deferred"
        private const val MODEL_CANCEL_ON_FORGOTTEN = "harness://cancel-forgotten"
        private const val MODEL_LIFECYCLE = "harness://lifecycle"
        private const val MODEL_SUBCOMPOSITION_OK = "harness://subcomposition-ok"
        private const val MODEL_SUBCOMPOSITION_FAIL = "harness://subcomposition-fail"
        private const val MODEL_MANUAL_CLOCK = "harness://manual-clock"
        private const val MODEL_EXCEPTION_ACTIVE = "harness://exception-active"
        private const val MODEL_EXCEPTION_UNSTARTED = "harness://exception-unstarted"

        private const val LOADING_TAG = "harness_loading_placeholder"
        private const val FAILURE_TAG = "harness_failure_placeholder"
        private const val SUB_OK_LOADING_TAG = "sub_ok_loading"
        private const val SUB_OK_SUCCESS_TAG = "sub_ok_success"
        private const val SUB_OK_FAIL_TAG = "sub_ok_fail"
        private const val SUB_FAIL_LOADING_TAG = "sub_fail_loading"
        private const val SUB_FAIL_SUCCESS_TAG = "sub_fail_success"
        private const val SUB_FAIL_ERROR_TAG = "sub_fail_error"

        private const val SEEDED_DESC = "seeded_memory_image"
        private const val PROGRESSIVE_IMAGE_DESC = "progressive_glide_image"
        private const val DEFERRED_DESC = "deferred_zero_size"
    }
}
