@file:OptIn(ExperimentalTestApi::class)
@file:Suppress("TooManyFunctions")

package com.bumptech.glide.compose

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.test.ControlledLoadGate
import com.bumptech.glide.compose.test.FakeRequestBehavior
import com.bumptech.glide.compose.test.GlideComposeTestScope
import com.bumptech.glide.compose.test.TestPlatformImageFactory
import com.bumptech.glide.compose.test.runGlideComposeTest
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreGlideException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.yield

abstract class GlideSubcompositionAndTransitionTest {
    @Test
    fun glideSubcomposition_loadingThenSuccess_exposesStateCallbacksAndPainter() =
        runGlideComposeTest {
            val gate = ControlledLoadGate()
            fakeRequestManager.setBehavior(
                MODEL_SUBCOMP_SUCCESS,
                FakeRequestBehavior.Gated(gate, CoreDataSource.DATA_DISK_CACHE),
            )
            val image = TestPlatformImageFactory.createSolid(IMG_W, IMG_H, COLOR_BLUE)
            val observedContentStates = mutableListOf<RequestState>()
            val onStateCallbacks = mutableListOf<RequestState>()
            val onSuccessCallbacks = mutableListOf<RequestState.Success>()
            val onErrorCallbacks = mutableListOf<RequestState.Failure>()

            setContent {
                GlideSubcomposition(
                    model = MODEL_SUBCOMP_SUCCESS,
                    modifier = Modifier.size(VIEW_SIZE_DP.dp),
                    onState = { onStateCallbacks.add(it) },
                    onSuccess = { onSuccessCallbacks.add(it) },
                    onError = { onErrorCallbacks.add(it) },
                ) {
                    observedContentStates.add(state)
                    when (state) {
                        RequestState.Loading ->
                            Box(modifier = Modifier.size(VIEW_SIZE_DP.dp).testTag(TAG_LOADING))
                        is RequestState.Success ->
                            Image(
                                painter = painter,
                                contentDescription = DESC_SUBCOMP,
                                modifier = Modifier.size(VIEW_SIZE_DP.dp).testTag(TAG_SUCCESS),
                            )
                        is RequestState.Failure ->
                            Box(modifier = Modifier.size(VIEW_SIZE_DP.dp).testTag(TAG_FAILURE))
                    }
                }
            }

            advanceUntilRequestIdle()
            gate.awaitStarted()
            onNodeWithTag(TAG_LOADING).assertIsDisplayed()
            assertEquals(listOf<RequestState>(RequestState.Loading), onStateCallbacks)
            assertTrue(observedContentStates.any { it == RequestState.Loading })
            assertTrue(onSuccessCallbacks.isEmpty())
            assertTrue(onErrorCallbacks.isEmpty())

            gate.complete(image, CoreDataSource.DATA_DISK_CACHE)
            advanceUntilRequestIdle()

            onNodeWithTag(TAG_SUCCESS).assertIsDisplayed()
            val contentSuccess = assertIs<RequestState.Success>(observedContentStates.last())
            assertEquals(CoreDataSource.DATA_DISK_CACHE, contentSuccess.dataSource)
            assertEquals(RequestState.Loading, onStateCallbacks.first())
            val stateSuccess = assertIs<RequestState.Success>(onStateCallbacks.last())
            assertEquals(CoreDataSource.DATA_DISK_CACHE, stateSuccess.dataSource)
            assertEquals(CoreDataSource.DATA_DISK_CACHE, onSuccessCallbacks.single().dataSource)
            assertTrue(onErrorCallbacks.isEmpty())
        }

    @Test
    fun glideSubcomposition_loadingThenFailure_exposesThrowableInStateAndErrorCallback() =
        runGlideComposeTest {
            val gate = fakeRequestManager.gate(MODEL_SUBCOMP_FAILURE)
            val failureCause = IllegalStateException("subcomposition failure")
            val observedContentStates = mutableListOf<RequestState>()
            val onStateCallbacks = mutableListOf<RequestState>()
            val onSuccessCallbacks = mutableListOf<RequestState.Success>()
            val onErrorCallbacks = mutableListOf<RequestState.Failure>()

            setContent {
                GlideSubcomposition(
                    model = MODEL_SUBCOMP_FAILURE,
                    modifier = Modifier.size(VIEW_SIZE_DP.dp),
                    onState = { onStateCallbacks.add(it) },
                    onSuccess = { onSuccessCallbacks.add(it) },
                    onError = { onErrorCallbacks.add(it) },
                ) {
                    observedContentStates.add(state)
                    when (state) {
                        RequestState.Loading ->
                            Box(modifier = Modifier.size(VIEW_SIZE_DP.dp).testTag(TAG_LOADING))
                        is RequestState.Success ->
                            Image(
                                painter = painter,
                                contentDescription = DESC_SUBCOMP,
                                modifier = Modifier.size(VIEW_SIZE_DP.dp).testTag(TAG_SUCCESS),
                            )
                        is RequestState.Failure ->
                            Box(modifier = Modifier.size(VIEW_SIZE_DP.dp).testTag(TAG_FAILURE))
                    }
                }
            }

            advanceUntilRequestIdle()
            gate.awaitStarted()
            onNodeWithTag(TAG_LOADING).assertIsDisplayed()

            gate.fail(failureCause)
            advanceUntilRequestIdle()

            onNodeWithTag(TAG_FAILURE).assertIsDisplayed()
            val terminalState = assertIs<RequestState.Failure>(observedContentStates.last())
            val terminalGlideError = assertIs<CoreGlideException>(terminalState.throwable)
            assertSame(failureCause, terminalGlideError.getRootCauses().single())
            assertEquals(2, onStateCallbacks.size)
            assertEquals(RequestState.Loading, onStateCallbacks.first())
            val callbackFailure = assertIs<RequestState.Failure>(onStateCallbacks.last())
            val callbackGlideError = assertIs<CoreGlideException>(callbackFailure.throwable)
            assertSame(failureCause, callbackGlideError.getRootCauses().single())
            assertEquals(1, onErrorCallbacks.size)
            val errorGlideError = assertIs<CoreGlideException>(onErrorCallbacks.single().throwable)
            assertSame(failureCause, errorGlideError.getRootCauses().single())
            assertTrue(onSuccessCallbacks.isEmpty())
        }

    @Test
    fun glideSubcomposition_modelUpdatesSuccessToFailureToSuccess_transitionsCleanly() =
        runGlideComposeTest {
            val gateA = ControlledLoadGate()
            val gateB = ControlledLoadGate()
            val gateC = ControlledLoadGate()
            fakeRequestManager.setBehavior(
                MODEL_SWAP_A,
                FakeRequestBehavior.Gated(gateA, CoreDataSource.MEMORY_CACHE),
            )
            fakeRequestManager.setBehavior(MODEL_SWAP_B, FakeRequestBehavior.Gated(gateB))
            fakeRequestManager.setBehavior(
                MODEL_SWAP_C,
                FakeRequestBehavior.Gated(gateC, CoreDataSource.REMOTE),
            )
            val imageA = TestPlatformImageFactory.createSolid(IMG_W, IMG_H, COLOR_RED)
            val imageC = TestPlatformImageFactory.createSolid(IMG_W, IMG_H, COLOR_BLUE)
            val boom = IllegalArgumentException("swap boom")
            var currentModel by mutableStateOf(MODEL_SWAP_A)
            var latestState: RequestState? = null

            setContent {
                GlideSubcomposition(
                    model = currentModel,
                    modifier = Modifier.size(VIEW_SIZE_DP.dp),
                ) {
                    latestState = state
                    SubcompositionStateContent(state = state, painter = painter)
                }
            }

            advanceUntilRequestIdle()
            gateA.awaitStarted()
            gateA.complete(imageA, CoreDataSource.MEMORY_CACHE)
            advanceUntilRequestIdle()
            val stateAfterA = assertIs<RequestState.Success>(latestState)
            assertEquals(CoreDataSource.MEMORY_CACHE, stateAfterA.dataSource)
            onNodeWithTag(TAG_SUCCESS).assertIsDisplayed()

            currentModel = MODEL_SWAP_B
            advanceUntilRequestIdle()
            gateB.awaitStarted()
            assertEquals(RequestState.Loading, latestState)
            onNodeWithTag(TAG_LOADING).assertIsDisplayed()

            gateB.fail(boom)
            advanceUntilRequestIdle()
            val failureState = assertIs<RequestState.Failure>(latestState)
            val failureError = assertIs<CoreGlideException>(failureState.throwable)
            assertSame(boom, failureError.getRootCauses().single())
            onNodeWithTag(TAG_FAILURE).assertIsDisplayed()

            currentModel = MODEL_SWAP_C
            advanceUntilRequestIdle()
            gateC.awaitStarted()
            assertEquals(RequestState.Loading, latestState)
            gateC.complete(imageC, CoreDataSource.REMOTE)
            advanceUntilRequestIdle()
            val stateAfterC = assertIs<RequestState.Success>(latestState)
            assertEquals(CoreDataSource.REMOTE, stateAfterC.dataSource)
            onNodeWithTag(TAG_SUCCESS).assertIsDisplayed()
        }

    @Test
    fun rememberGlidePainter_recompositionWithSameAndNewModel_reusesSlotThenCancelsPrevious() =
        runGlideComposeTest {
            val gateA = fakeRequestManager.gate(MODEL_SLOT_A)
            val gateB = fakeRequestManager.gate(MODEL_SLOT_B, CoreDataSource.LOCAL)
            val imageB = TestPlatformImageFactory.createSolid(IMG_W, IMG_H, COLOR_BLUE)
            var currentModel by mutableStateOf(MODEL_SLOT_A)
            var recomposeTick by mutableStateOf(0)
            val observedPainters = mutableListOf<GlidePainter>()
            val observedStates = mutableListOf<RequestState>()

            setContent {
                val tick = recomposeTick
                val painter =
                    rememberGlidePainter(model = currentModel, onState = { observedStates.add(it) })
                observedPainters.add(painter)
                Image(
                    painter = painter,
                    contentDescription = "$DESC_PAINTER_SLOT-$tick",
                    modifier = Modifier.size(VIEW_SIZE_DP.dp),
                )
            }

            advanceUntilRequestIdle()
            gateA.awaitStarted()
            val firstPainter = observedPainters.first()
            assertFalse(gateA.isCancelled)
            assertEquals(RequestState.Loading, observedStates.last())

            // Parent recomposition with the same model reuses the exact GlidePainter slot.
            recomposeTick++
            advanceUntilRequestIdle()
            assertSame(firstPainter, observedPainters.last())
            assertEquals(1, fakeRequestManager.requestsFor(MODEL_SLOT_A).size)
            assertFalse(gateA.isCancelled)

            // Model change cancels the previous in-flight request cleanly and loads the new model.
            currentModel = MODEL_SLOT_B
            advanceUntilRequestIdle()
            gateB.awaitStarted()

            assertTrue(gateA.isCancelled)
            assertTrue(fakeRequestManager.requestsFor(MODEL_SLOT_A).single().isCancelled)
            val secondPainter = observedPainters.last()
            assertNotSame(firstPainter, secondPainter)

            gateB.complete(imageB, CoreDataSource.LOCAL)
            advanceUntilRequestIdle()

            assertSame(secondPainter, observedPainters.last())
            val slotSuccess = assertIs<RequestState.Success>(observedStates.last())
            assertEquals(CoreDataSource.LOCAL, slotSuccess.dataSource)
            assertEquals(1, fakeRequestManager.requestsFor(MODEL_SLOT_B).size)
        }

    @Test
    fun rememberGlidePainter_keyChange_createsDistinctSlotInstance() = runGlideComposeTest {
        val image = TestPlatformImageFactory.createSolid(IMG_W, IMG_H, COLOR_BLUE)
        fakeRequestManager.succeed(MODEL_KEY_A, image, CoreDataSource.LOCAL)
        fakeRequestManager.succeed(MODEL_KEY_B, image, CoreDataSource.REMOTE)
        var slotKey by mutableStateOf(0)
        val capturedByKey = mutableMapOf<Int, GlidePainter>()

        setContent {
            val painter =
                key(slotKey) {
                    rememberGlidePainter(model = if (slotKey == 0) MODEL_KEY_A else MODEL_KEY_B)
                }
            capturedByKey[slotKey] = painter
            Image(
                painter = painter,
                contentDescription = DESC_PAINTER_SLOT,
                modifier = Modifier.size(VIEW_SIZE_DP.dp),
            )
        }

        advanceUntilRequestIdle()
        val first = capturedByKey[0]
        assertTrue(first != null)

        slotKey = 1
        advanceUntilRequestIdle()
        val second = capturedByKey[1]
        assertTrue(second != null)
        assertNotSame(first, second)
    }

    @Test
    fun crossFade_memoryCache_snapsToFullAlphaInZeroFramesWithoutAnimation() = runGlideComposeTest {
        mainClock.autoAdvance = false
        val gate = ControlledLoadGate()
        fakeRequestManager.setBehavior(
            MODEL_XFADE_MEM,
            FakeRequestBehavior.Gated(gate, CoreDataSource.MEMORY_CACHE),
        )
        val targetImage =
            TestPlatformImageFactory.createSolid(OFFSCREEN_PX, OFFSCREEN_PX, COLOR_BLUE)
        val placeholderPainter = TrackingAlphaPainter(ColorPainter(Color.Red))
        lateinit var glidePainter: GlidePainter

        setContent {
            glidePainter =
                rememberGlidePainter(
                    model = MODEL_XFADE_MEM,
                    loading = placeholderPainter,
                    transition =
                        CrossFade(
                            durationMillis = DURATION_MS,
                            animationSpec = tween(DURATION_MS, easing = LinearEasing),
                        ),
                )
            Image(
                painter = glidePainter,
                contentDescription = DESC_XFADE,
                modifier = Modifier.size(VIEW_SIZE_DP.dp),
            )
        }

        advanceUntilRequestIdle()
        gate.awaitStarted()
        drawPainterToCanvas(glidePainter)
        assertEquals(listOf(FULL_ALPHA), placeholderPainter.drawnAlphas.distinct())

        gate.complete(targetImage, CoreDataSource.MEMORY_CACHE)
        advanceUntilRequestIdle()

        // Memory cache snaps immediately to alpha == 1f without waiting for durationMillis.
        assertTrue(mainClock.currentTime < DURATION_MS)
        placeholderPainter.clearDraws()
        val completeCanvas = drawPainterToCanvas(glidePainter)
        assertTrue(placeholderPainter.drawnAlphas.isEmpty())
        assertEquals(listOf(FULL_ALPHA), completeCanvas.drawnImageAlphas)
    }

    @Test
    fun crossFade_diskCache_animatesAlphaFromZeroToOneOverDurationMillis() =
        verifyCrossFadeOverDuration(
            model = MODEL_XFADE_DISK,
            dataSource = CoreDataSource.DATA_DISK_CACHE,
        )

    @Test
    fun crossFade_remote_animatesAlphaFromZeroToOneOverDurationMillis() =
        verifyCrossFadeOverDuration(model = MODEL_XFADE_REMOTE, dataSource = CoreDataSource.REMOTE)

    @Test
    fun crossFadePainter_directVerification_memoryCacheSnapsVsNonMemoryAnimates() =
        runGlideComposeTest {
            mainClock.autoAdvance = false
            var activeSource by mutableStateOf(CoreDataSource.MEMORY_CACHE)
            val captures = mutableMapOf<CoreDataSource, CrossFadeCapture>()

            setContent {
                val scope = rememberCoroutineScope()
                key(activeSource) {
                    val ph = remember { TrackingAlphaPainter(ColorPainter(Color.Red)) }
                    val tg = remember { TrackingAlphaPainter(ColorPainter(Color.Blue)) }
                    val cf = remember {
                        CrossFade(
                                durationMillis = DURATION_MS,
                                animationSpec = tween(DURATION_MS, easing = LinearEasing),
                            )
                            .build()
                            .createPainter(
                                placeholder = ph,
                                target = tg,
                                dataSource = activeSource,
                                scope = scope,
                            ) as CrossFadePainter
                    }
                    captures[activeSource] = CrossFadeCapture(cf, ph, tg)
                    Image(
                        painter = cf,
                        contentDescription = DESC_XFADE,
                        modifier = Modifier.size(VIEW_SIZE_DP.dp),
                    )
                }
            }

            // 1. MEMORY_CACHE: zero frames, progress == 1f, isRunning == false, placeholder unused.
            waitForIdle()
            val memCapture = captures.getValue(CoreDataSource.MEMORY_CACHE)
            drawPainterToCanvas(memCapture.painter)
            assertEquals(CoreDataSource.MEMORY_CACHE, memCapture.painter.dataSource)
            assertEquals(FULL_ALPHA, memCapture.painter.progress)
            assertFalse(memCapture.painter.isRunning)
            assertTrue(memCapture.placeholder.drawnAlphas.isEmpty())
            assertTrue(memCapture.target.drawnAlphas.all { it == FULL_ALPHA })
            assertTrue(memCapture.target.drawnAlphas.isNotEmpty())

            // 2. DATA_DISK_CACHE & REMOTE: 0f -> ~0.5f -> 1f across durationMillis.
            for (source in listOf(CoreDataSource.DATA_DISK_CACHE, CoreDataSource.REMOTE)) {
                activeSource = source
                awaitIdle()
                mainClock.advanceTimeByFrame()
                awaitIdle()
                val capture = captures.getValue(source)
                assertNonMemoryCrossFadeAnimator(
                    source = source,
                    painter = capture.painter,
                    placeholder = capture.placeholder,
                    target = capture.target,
                )
            }
        }

    private fun GlideComposeTestScope.assertNonMemoryCrossFadeAnimator(
        source: CoreDataSource,
        painter: CrossFadePainter,
        placeholder: TrackingAlphaPainter,
        target: TrackingAlphaPainter,
    ) {
        assertEquals(source, painter.dataSource)
        assertEquals(ZERO_ALPHA, painter.progress)
        assertTrue(painter.isRunning)
        drawPainterToCanvas(painter)
        assertEquals(FULL_ALPHA, placeholder.drawnAlphas.last())
        assertTrue(target.drawnAlphas.isEmpty())

        // Frame 1 establishes baseline start time, then half duration reaches midpoint.
        mainClock.advanceTimeByFrame()
        waitForIdle()
        mainClock.advanceTimeBy(HALF_DURATION_MS)
        waitForIdle()
        drawPainterToCanvas(painter)
        assertTrue(
            painter.progress in MID_PROGRESS_MIN..MID_PROGRESS_MAX,
            "Expected midpoint progress for $source, got ${painter.progress}",
        )
        assertTrue(painter.isRunning)
        val placeholderMidAlpha = placeholder.drawnAlphas.last()
        assertTrue(
            placeholderMidAlpha in MID_PROGRESS_MIN..MID_PROGRESS_MAX,
            "Expected midpoint placeholder alpha for $source, got $placeholderMidAlpha",
        )
        assertTrue(
            target.drawnAlphas.last() in MID_PROGRESS_MIN..MID_PROGRESS_MAX,
            "Expected midpoint target alpha for $source, got ${target.drawnAlphas.last()}",
        )

        // Advancing past durationMillis settles to progress == 1f and stops animation.
        mainClock.advanceTimeBy(DURATION_MS.toLong())
        waitForIdle()
        placeholder.clearDraws()
        target.clearDraws()
        drawPainterToCanvas(painter)
        assertEquals(FULL_ALPHA, painter.progress)
        assertFalse(painter.isRunning)
        assertEquals(FULL_ALPHA, target.drawnAlphas.last())
        assertTrue(placeholder.drawnAlphas.isEmpty())
    }

    private fun verifyCrossFadeOverDuration(model: String, dataSource: CoreDataSource) =
        runGlideComposeTest {
            mainClock.autoAdvance = false
            val gate = ControlledLoadGate()
            fakeRequestManager.setBehavior(model, FakeRequestBehavior.Gated(gate, dataSource))
            val targetImage =
                TestPlatformImageFactory.createSolid(OFFSCREEN_PX, OFFSCREEN_PX, COLOR_BLUE)
            val placeholderPainter = TrackingAlphaPainter(ColorPainter(Color.Red))
            lateinit var glidePainter: GlidePainter

            setContent { glidePainter = crossFadeTestImage(model, placeholderPainter) }

            pumpRequestWithoutAdvancingClock()
            gate.awaitStarted()
            drawPainterToCanvas(glidePainter)
            assertEquals(FULL_ALPHA, placeholderPainter.drawnAlphas.last())

            gate.complete(targetImage, dataSource)
            pumpRequestWithoutAdvancingClock()

            // Immediately after completion (before frame clock advances): target alpha == 0f.
            placeholderPainter.clearDraws()
            val startCanvas = drawPainterToCanvas(glidePainter)
            assertEquals(FULL_ALPHA, placeholderPainter.drawnAlphas.last())
            assertTrue(startCanvas.drawnImageAlphas.isEmpty())

            // Frame 1 baselines Animatable start time, then midpoint blends placeholder & target.
            mainClock.advanceTimeByFrame()
            waitForIdle()
            placeholderPainter.clearDraws()
            mainClock.advanceTimeBy(HALF_DURATION_MS)
            waitForIdle()

            val midCanvas = drawPainterToCanvas(glidePainter)
            val midpointPlaceholderAlpha = placeholderPainter.drawnAlphas.last()
            assertTrue(
                midpointPlaceholderAlpha in MID_PROGRESS_MIN..MID_PROGRESS_MAX,
                "Midpoint placeholder alpha for $dataSource out of range: " +
                    "$midpointPlaceholderAlpha",
            )
            val midpointTargetAlpha = midCanvas.drawnImageAlphas.last()
            assertTrue(
                midpointTargetAlpha in MID_PROGRESS_MIN..MID_PROGRESS_MAX,
                "Expected midpoint target alpha for $dataSource, got $midpointTargetAlpha",
            )

            // Advance past end of durationMillis -> full target alpha, placeholder stops drawing.
            mainClock.advanceTimeBy(DURATION_MS.toLong())
            waitForIdle()
            placeholderPainter.clearDraws()
            val endCanvas = drawPainterToCanvas(glidePainter)
            assertEquals(listOf(FULL_ALPHA), endCanvas.drawnImageAlphas)
            assertTrue(placeholderPainter.drawnAlphas.isEmpty())
        }

    @Test
    fun customTransition_glideImage_retainsRememberObserverPlaceholderThroughTransition() =
        runGlideComposeTest {
            val gate = fakeRequestManager.gate(MODEL_CUSTOM_TRANSITION, CoreDataSource.REMOTE)
            val targetImage =
                TestPlatformImageFactory.createSolid(OFFSCREEN_PX, OFFSCREEN_PX, COLOR_BLUE)
            val loadingObserver = CustomTransitionObserverPainter(ColorPainter(Color.Red))
            val customFactory = CustomRetainingTransitionFactory()
            var showImage by mutableStateOf(true)
            lateinit var glidePainter: GlidePainter

            setContent {
                if (showImage) {
                    glidePainter =
                        rememberGlidePainter(
                            model = MODEL_CUSTOM_TRANSITION,
                            loading = loadingObserver,
                            transition = customFactory,
                        )
                    Image(
                        painter = glidePainter,
                        contentDescription = DESC_XFADE,
                        modifier = Modifier.size(VIEW_SIZE_DP.dp),
                    )
                }
            }

            advanceUntilRequestIdle()
            gate.awaitStarted()
            assertEquals(1, loadingObserver.rememberedCount)
            assertFalse(loadingObserver.isDisposed)

            gate.complete(targetImage, CoreDataSource.REMOTE)
            advanceUntilRequestIdle()
            val customPainter = assertIs<CustomRetainingPainter>(glidePainter.activeDelegatePainter)
            assertFalse(loadingObserver.isDisposed)
            assertEquals(0, loadingObserver.forgottenCount)
            assertEquals(1, customPainter.rememberedCount)
            drawPainterToCanvas(glidePainter)
            assertTrue(loadingObserver.drawCount > 0)

            showImage = false
            awaitIdle()
            assertTrue(loadingObserver.isDisposed)
            assertEquals(1, loadingObserver.forgottenCount)
        }

    @Composable
    private fun SubcompositionStateContent(state: RequestState, painter: Painter) {
        when (state) {
            RequestState.Loading ->
                Box(modifier = Modifier.size(VIEW_SIZE_DP.dp).testTag(TAG_LOADING))
            is RequestState.Success ->
                Image(
                    painter = painter,
                    contentDescription = DESC_SUBCOMP,
                    modifier = Modifier.size(VIEW_SIZE_DP.dp).testTag(TAG_SUCCESS),
                )
            is RequestState.Failure ->
                Box(modifier = Modifier.size(VIEW_SIZE_DP.dp).testTag(TAG_FAILURE))
        }
    }

    @Composable
    private fun crossFadeTestImage(model: String, loadingPainter: Painter): GlidePainter {
        val painter =
            rememberGlidePainter(
                model = model,
                loading = loadingPainter,
                transition =
                    CrossFade(
                        durationMillis = DURATION_MS,
                        animationSpec = tween(DURATION_MS, easing = LinearEasing),
                    ),
            )
        Image(
            painter = painter,
            contentDescription = DESC_XFADE,
            modifier = Modifier.size(VIEW_SIZE_DP.dp),
        )
        return painter
    }
}

private suspend fun GlideComposeTestScope.pumpRequestWithoutAdvancingClock() {
    repeat(REQUEST_PUMP_PASSES) {
        fakeRequestManager.awaitIdle()
        yield()
        awaitIdle()
    }
}

private fun GlideComposeTestScope.drawPainterToCanvas(painter: Painter): RecordingDrawCanvas {
    val canvas = RecordingDrawCanvas()
    CanvasDrawScope().draw(
        density = density,
        layoutDirection = LayoutDirection.Ltr,
        canvas = canvas,
        size = Size(OFFSCREEN_PX.toFloat(), OFFSCREEN_PX.toFloat()),
    ) {
        with(painter) { draw(size) }
    }
    return canvas
}

private class RecordingDrawCanvas : Canvas {
    val drawnImageAlphas = mutableListOf<Float>()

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

    override fun drawImage(image: ImageBitmap, topLeftOffset: Offset, paint: Paint) {
        drawnImageAlphas.add(paint.alpha)
    }

    override fun drawImageRect(
        image: ImageBitmap,
        srcOffset: IntOffset,
        srcSize: IntSize,
        dstOffset: IntOffset,
        dstSize: IntSize,
        paint: Paint,
    ) {
        drawnImageAlphas.add(paint.alpha)
    }

    override fun drawPoints(pointMode: PointMode, points: List<Offset>, paint: Paint) = Unit

    override fun drawRawPoints(pointMode: PointMode, points: FloatArray, paint: Paint) = Unit

    override fun drawVertices(vertices: Vertices, blendMode: BlendMode, paint: Paint) = Unit

    override fun enableZ() = Unit

    override fun disableZ() = Unit
}

private data class CrossFadeCapture(
    val painter: CrossFadePainter,
    val placeholder: TrackingAlphaPainter,
    val target: TrackingAlphaPainter,
)

private class TrackingAlphaPainter(private val delegate: Painter) : Painter(), RememberObserver {
    private var currentAlpha: Float = FULL_ALPHA
    val drawnAlphas = mutableListOf<Float>()

    override val intrinsicSize: Size
        get() = delegate.intrinsicSize

    fun clearDraws() {
        drawnAlphas.clear()
    }

    override fun applyAlpha(alpha: Float): Boolean {
        currentAlpha = alpha
        return true
    }

    override fun DrawScope.onDraw() {
        drawnAlphas.add(currentAlpha)
        with(delegate) { draw(size, alpha = currentAlpha) }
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

private class CustomTransitionObserverPainter(private val delegate: Painter) :
    Painter(), RememberObserver {
    var rememberedCount: Int = 0
    var forgottenCount: Int = 0
    var drawCount: Int = 0
    var isDisposed: Boolean = false

    override val intrinsicSize: Size
        get() = delegate.intrinsicSize

    override fun DrawScope.onDraw() {
        assertFalse(isDisposed)
        drawCount++
        with(delegate) { draw(size) }
    }

    override fun onRemembered() {
        assertFalse(isDisposed)
        rememberedCount++
    }

    override fun onForgotten() {
        isDisposed = true
        forgottenCount++
    }

    override fun onAbandoned() {
        isDisposed = true
    }
}

private class CustomRetainingTransitionFactory : Transition.Factory {
    override fun build(): Transition =
        object : Transition {
            override fun createPainter(
                placeholder: Painter?,
                target: Painter,
                dataSource: CoreDataSource,
                scope: CoroutineScope,
            ): Painter = CustomRetainingPainter(placeholder, target)
        }
}

private class CustomRetainingPainter(
    private val placeholder: Painter?,
    private val target: Painter,
) : Painter(), RememberObserver {
    var rememberedCount: Int = 0

    override val intrinsicSize: Size
        get() = target.intrinsicSize

    override fun DrawScope.onDraw() {
        placeholder?.let { with(it) { draw(size) } }
        with(target) { draw(size) }
    }

    override fun onRemembered() {
        rememberedCount++
        (placeholder as? RememberObserver)?.onRemembered()
        (target as? RememberObserver)?.onRemembered()
    }

    override fun onForgotten() {
        (placeholder as? RememberObserver)?.onForgotten()
        (target as? RememberObserver)?.onForgotten()
    }

    override fun onAbandoned() {
        (placeholder as? RememberObserver)?.onAbandoned()
        (target as? RememberObserver)?.onAbandoned()
    }
}

private const val VIEW_SIZE_DP = 40
private const val IMG_W = 64
private const val IMG_H = 48
private const val OFFSCREEN_PX = 4
private const val DURATION_MS = 200
private const val HALF_DURATION_MS = 100L
private const val REQUEST_PUMP_PASSES = 3

private const val FULL_ALPHA = 1f
private const val ZERO_ALPHA = 0f
private const val MID_PROGRESS_MIN = 0.35f
private const val MID_PROGRESS_MAX = 0.65f

private const val COLOR_RED = 0xFFFF0000.toInt()
private const val COLOR_BLUE = 0xFF0000FF.toInt()

private const val TAG_LOADING = "subcomp-loading"
private const val TAG_SUCCESS = "subcomp-success"
private const val TAG_FAILURE = "subcomp-failure"

private const val DESC_SUBCOMP = "subcomp-desc"
private const val DESC_PAINTER_SLOT = "painter-slot-desc"
private const val DESC_XFADE = "xfade-desc"

private const val MODEL_SUBCOMP_SUCCESS = "subcomp://success"
private const val MODEL_SUBCOMP_FAILURE = "subcomp://failure"
private const val MODEL_SWAP_A = "subcomp://swap-a"
private const val MODEL_SWAP_B = "subcomp://swap-b"
private const val MODEL_SWAP_C = "subcomp://swap-c"
private const val MODEL_SLOT_A = "painter://slot-a"
private const val MODEL_SLOT_B = "painter://slot-b"
private const val MODEL_KEY_A = "painter://key-a"
private const val MODEL_KEY_B = "painter://key-b"
private const val MODEL_XFADE_MEM = "xfade://memory"
private const val MODEL_XFADE_DISK = "xfade://disk"
private const val MODEL_XFADE_REMOTE = "xfade://remote"
private const val MODEL_CUSTOM_TRANSITION = "custom://transition"
