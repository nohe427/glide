package com.bumptech.glide.compose

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshots.ObserverHandle
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.Vertices
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.platform.InfiniteAnimationPolicy
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.CoreGifFrame
import com.bumptech.glide.core.gifdecoder.CoreGifHeaderParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okio.Buffer

@OptIn(ExperimentalCoroutinesApi::class)
class AnimatedImagePainterTest {
    @Test
    fun frameClock_advancesWithWithFrameNanosAndAccumulatesSubFrameDeltas() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameClock = ManualMonotonicFrameClock(initialTimeNanos = 1_000_000_000L)
        val scope = CoroutineScope(dispatcher + SupervisorJob() + frameClock)
        try {
            val frames =
                listOf(
                    FakeFrame(FakeImageBitmap(width = 8, height = 8, tag = 0), delayMillis = 100L),
                    FakeFrame(FakeImageBitmap(width = 8, height = 8, tag = 1), delayMillis = 150L),
                    FakeFrame(FakeImageBitmap(width = 8, height = 8, tag = 2), delayMillis = 200L),
                )
            val drawer = RecordingFrameDrawer()
            val painter =
                AnimatedImagePainter(
                    frameSource = FakeAnimatedImageFrameSource(frames, totalIterationCount = 0),
                    scope = scope,
                    lifecycleState = null,
                    filterQuality = FilterQuality.Low,
                    onAnimationEnd = null,
                    frameDrawer = drawer,
                )

            assertEquals(Size(8f, 8f), painter.intrinsicSize)
            assertEquals(0, painter.currentFrameIndex)
            assertFalse(painter.isAnimationRunning)

            painter.onRemembered()
            assertTrue(painter.isAnimationRunning)
            testScheduler.runCurrent()
            assertEquals(1, frameClock.waiterCount)

            // First frame establishes baseline without advancing frame index.
            frameClock.sendFrame()
            testScheduler.runCurrent()
            assertEquals(0, painter.currentFrameIndex)

            // Accumulate 40ms + 60ms = 100ms -> advance to frame 1.
            advanceAndRun(frameClock, 40L)
            assertEquals(0, painter.currentFrameIndex)
            advanceAndRun(frameClock, 60L)
            assertEquals(1, painter.currentFrameIndex)
            drawPainter(painter, Size(8f, 8f))
            assertSame(frames[1].bitmap, drawer.lastImage)

            // Advance 200ms across 150ms frame 1 -> lands on frame 2 with 50ms carried over.
            advanceAndRun(frameClock, 200L)
            assertEquals(2, painter.currentFrameIndex)

            // Remaining 150ms + 50ms carried over = 200ms -> wraps back to frame 0.
            advanceAndRun(frameClock, 150L)
            assertEquals(0, painter.currentFrameIndex)
            assertEquals(1, painter.completedLoops)

            painter.onForgotten()
        } finally {
            scope.coroutineContext[Job]?.cancel()
        }
    }

    @Test
    fun delayFloor_clampsSubMinimumZeroAndTenMillisToMinFrameDelayMs() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameClock = ManualMonotonicFrameClock()
        val scope = CoroutineScope(dispatcher + SupervisorJob() + frameClock)
        try {
            val frames =
                listOf(
                    FakeFrame(FakeImageBitmap(tag = 0), delayMillis = 0L),
                    FakeFrame(FakeImageBitmap(tag = 1), delayMillis = 5L),
                    FakeFrame(FakeImageBitmap(tag = 2), delayMillis = 10L),
                    FakeFrame(FakeImageBitmap(tag = 3), delayMillis = 20L),
                )
            val painter =
                AnimatedImagePainter(
                    frameSource = FakeAnimatedImageFrameSource(frames, totalIterationCount = 0),
                    scope = scope,
                )

            painter.onRemembered()
            testScheduler.runCurrent()
            frameClock.sendFrame()
            testScheduler.runCurrent()

            // Frame 0 (0ms) -> clamped to 16ms floor.
            advanceAndRun(frameClock, 15L)
            assertEquals(0, painter.currentFrameIndex)
            advanceAndRun(frameClock, 1L)
            assertEquals(1, painter.currentFrameIndex)

            // Frame 1 (5ms) & Frame 2 (10ms) -> clamped to 16ms floor.
            advanceAndRun(frameClock, 15L)
            assertEquals(1, painter.currentFrameIndex)
            advanceAndRun(frameClock, 1L)
            assertEquals(2, painter.currentFrameIndex)
            advanceAndRun(frameClock, 16L)
            assertEquals(3, painter.currentFrameIndex)

            // Frame 3 (20ms) -> preserved above 16ms floor.
            advanceAndRun(frameClock, 19L)
            assertEquals(3, painter.currentFrameIndex)
            advanceAndRun(frameClock, 1L)
            assertEquals(0, painter.currentFrameIndex)

            painter.onForgotten()
        } finally {
            scope.coroutineContext[Job]?.cancel()
        }
    }

    @Test
    fun finiteNetscapeLoopCount_stopsOnLastFrameAndInvokesOnAnimationEndOnce() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameClock = ManualMonotonicFrameClock()
        val scope = CoroutineScope(dispatcher + SupervisorJob() + frameClock)
        try {
            val frames = createThreeUniformFrames(delayMillis = 50L)
            var endCallbacks = 0
            val drawer = RecordingFrameDrawer()
            val painter =
                AnimatedImagePainter(
                    frameSource = FakeAnimatedImageFrameSource(frames, totalIterationCount = 2),
                    scope = scope,
                    lifecycleState = null,
                    filterQuality = FilterQuality.Low,
                    onAnimationEnd = { endCallbacks++ },
                    frameDrawer = drawer,
                )

            painter.onRemembered()
            testScheduler.runCurrent()
            frameClock.sendFrame()
            testScheduler.runCurrent()

            // Pass 1 completes 3 frames -> wraps to frame 0 with 0 end callbacks.
            repeat(3) { advanceAndRun(frameClock, 50L) }
            assertEquals(0, painter.currentFrameIndex)
            assertEquals(1, painter.completedLoops)
            assertEquals(0, endCallbacks)
            assertTrue(painter.isAnimationRunning)

            // Pass 2 stops on last frame (index 2) and fires onAnimationEnd once.
            repeat(3) { advanceAndRun(frameClock, 50L) }
            assertEquals(2, painter.currentFrameIndex)
            assertEquals(2, painter.completedLoops)
            assertFalse(painter.isAnimationRunning)
            assertEquals(1, endCallbacks)
            assertTrue(scope.coroutineContext.job.children.toList().isEmpty())

            drawPainter(painter, Size(16f, 16f))
            assertSame(frames[2].bitmap, drawer.lastImage)

            painter.startAnimation()
            testScheduler.runCurrent()
            assertFalse(painter.isAnimationRunning)
            assertEquals(1, endCallbacks)

            painter.restart()
            testScheduler.runCurrent()
            assertTrue(painter.isAnimationRunning)
            assertEquals(0, painter.currentFrameIndex)
            assertEquals(0, painter.completedLoops)

            frameClock.sendFrame()
            testScheduler.runCurrent()
            repeat(6) { advanceAndRun(frameClock, 50L) }
            assertFalse(painter.isAnimationRunning)
            assertEquals(2, endCallbacks)

            painter.onForgotten()
        } finally {
            scope.coroutineContext[Job]?.cancel()
        }
    }

    @Test
    fun infiniteLoopCount_loopsContinuouslyWithoutInvokingOnAnimationEnd() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameClock = ManualMonotonicFrameClock()
        val scope = CoroutineScope(dispatcher + SupervisorJob() + frameClock)
        try {
            val frames =
                listOf(
                    FakeFrame(FakeImageBitmap(tag = 0), delayMillis = 40L),
                    FakeFrame(FakeImageBitmap(tag = 1), delayMillis = 40L),
                )
            val source =
                FakeAnimatedImageFrameSource(
                    frames = frames,
                    totalIterationCount = AnimatedImagePainter.TOTAL_ITERATION_COUNT_FOREVER,
                )
            var endCallbacks = 0
            val painter =
                AnimatedImagePainter(
                    frameSource = source,
                    scope = scope,
                    onAnimationEnd = { endCallbacks++ },
                )

            painter.onRemembered()
            testScheduler.runCurrent()
            frameClock.sendFrame()
            testScheduler.runCurrent()

            repeat(10) { advanceAndRun(frameClock, 40L) }

            assertTrue(painter.isAnimationRunning)
            assertEquals(5, painter.completedLoops)
            assertEquals(0, endCallbacks)
            assertEquals(0, painter.currentFrameIndex)

            painter.onForgotten()
        } finally {
            scope.coroutineContext[Job]?.cancel()
        }
    }

    @Test
    fun singleFrameFastPath_rendersFrameZeroStaticallyWithoutLaunchingLoop() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameClock = ManualMonotonicFrameClock()
        val scope = CoroutineScope(dispatcher + SupervisorJob() + frameClock)
        try {
            val frame0 = FakeImageBitmap(width = 20, height = 12, tag = 0)
            val drawer = RecordingFrameDrawer()
            val painter =
                AnimatedImagePainter(
                    frameSource =
                        FakeAnimatedImageFrameSource(
                            frames = listOf(FakeFrame(frame0, delayMillis = 100L)),
                            totalIterationCount = 1,
                        ),
                    scope = scope,
                    lifecycleState = null,
                    filterQuality = FilterQuality.Low,
                    onAnimationEnd = null,
                    frameDrawer = drawer,
                )

            painter.onRemembered()
            testScheduler.runCurrent()
            assertFalse(painter.isAnimationRunning)
            assertEquals(0, painter.currentFrameIndex)
            assertEquals(0, frameClock.waiterCount)
            assertTrue(scope.coroutineContext.job.children.toList().isEmpty())

            painter.startAnimation()
            testScheduler.runCurrent()
            assertFalse(painter.isAnimationRunning)
            assertEquals(0, frameClock.waiterCount)

            drawPainter(painter, Size(20f, 12f))
            assertSame(frame0, drawer.lastImage)

            painter.onForgotten()
        } finally {
            scope.coroutineContext[Job]?.cancel()
        }
    }

    @Test
    fun lifecycleState_pausesAndResumesFromPausedFrameWithoutSkipping() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameClock = ManualMonotonicFrameClock()
        val scope = CoroutineScope(dispatcher + SupervisorJob() + frameClock)
        try {
            val frames = createThreeUniformFrames(delayMillis = 100L)
            val lifecycle = GlideLifecycleState(GlideLifecycleStatus.STARTED)
            val painter =
                AnimatedImagePainter(
                    frameSource = FakeAnimatedImageFrameSource(frames, totalIterationCount = 0),
                    scope = scope,
                    lifecycleState = lifecycle,
                )

            painter.onRemembered()
            testScheduler.runCurrent()
            frameClock.sendFrame()
            testScheduler.runCurrent()

            advanceAndRun(frameClock, 100L)
            assertEquals(1, painter.currentFrameIndex)
            advanceAndRun(frameClock, 40L)
            assertEquals(1, painter.currentFrameIndex)

            lifecycle.stop()
            testScheduler.runCurrent()
            assertFalse(painter.isAnimationRunning)
            assertEquals(0, frameClock.waiterCount)

            // Advancing time while stopped must not advance frames or leap on resume.
            frameClock.advanceTimeOnly(10_000L * 1_000_000L)
            testScheduler.runCurrent()
            assertEquals(1, painter.currentFrameIndex)

            lifecycle.start()
            testScheduler.runCurrent()
            assertTrue(painter.isAnimationRunning)
            assertEquals(1, frameClock.waiterCount)

            // Re-baseline on resume, then finish remaining 60ms of frame 1.
            frameClock.sendFrame()
            testScheduler.runCurrent()
            assertEquals(1, painter.currentFrameIndex)
            advanceAndRun(frameClock, 60L)
            assertEquals(2, painter.currentFrameIndex)

            painter.onForgotten()
        } finally {
            scope.coroutineContext[Job]?.cancel()
        }
    }

    @Test
    fun lifecycleState_rememberedWhileStoppedRendersFrameZeroAndStartsOnOnStart() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameClock = ManualMonotonicFrameClock()
        val scope = CoroutineScope(dispatcher + SupervisorJob() + frameClock)
        try {
            val frames = createThreeUniformFrames(delayMillis = 100L)
            val stoppedLifecycle = GlideLifecycleState(GlideLifecycleStatus.STOPPED)
            val drawer = RecordingFrameDrawer()
            val painter =
                AnimatedImagePainter(
                    frameSource = FakeAnimatedImageFrameSource(frames, totalIterationCount = 0),
                    scope = scope,
                    lifecycleState = stoppedLifecycle,
                    filterQuality = FilterQuality.Low,
                    onAnimationEnd = null,
                    frameDrawer = drawer,
                )

            painter.onRemembered()
            testScheduler.runCurrent()
            assertFalse(painter.isAnimationRunning)
            assertEquals(0, frameClock.waiterCount)
            assertEquals(0, painter.currentFrameIndex)

            drawPainter(painter, Size(16f, 16f))
            assertSame(frames[0].bitmap, drawer.lastImage)

            stoppedLifecycle.start()
            testScheduler.runCurrent()
            assertTrue(painter.isAnimationRunning)
            assertEquals(1, frameClock.waiterCount)

            frameClock.sendFrame()
            testScheduler.runCurrent()
            advanceAndRun(frameClock, 100L)
            assertEquals(1, painter.currentFrameIndex)

            painter.onForgotten()
        } finally {
            scope.coroutineContext[Job]?.cancel()
        }
    }

    @Test
    fun drawPhaseOnlyInvalidation_triggersZeroCompositionInvalidationsAcrossFrames() = runTest {
        verifyDrawPhaseOnlyInvalidation()
    }

    @Test
    fun renderingPropertiesAndZeroBounds_forwardsFilterAlphaColorFilterAndGuardsZeroSize() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val scope = CoroutineScope(dispatcher + SupervisorJob())
            try {
                val frame0 = FakeImageBitmap(width = 64, height = 32, tag = 0)
                val drawer = RecordingFrameDrawer()
                val painter =
                    AnimatedImagePainter(
                        frameSource =
                            FakeAnimatedImageFrameSource(
                                frames = listOf(FakeFrame(frame0, delayMillis = 100L)),
                                totalIterationCount = 1,
                            ),
                        scope = scope,
                        lifecycleState = null,
                        filterQuality = FilterQuality.High,
                        onAnimationEnd = null,
                        frameDrawer = drawer,
                    )

                val tint = ColorFilter.tint(Color.Cyan)
                drawPainter(painter, Size(64f, 32f), alpha = 0.35f, colorFilter = tint)
                assertEquals(1, drawer.drawCount)
                assertSame(frame0, drawer.lastImage)
                assertEquals(IntSize(64, 32), drawer.lastDstSize)
                assertEquals(0.35f, drawer.lastAlpha)
                assertSame(tint, drawer.lastColorFilter)
                assertEquals(FilterQuality.High, drawer.lastFilterQuality)

                // Zero-width, zero-height, and sub-pixel FillBounds sizes never crash.
                drawPainter(painter, Size(0f, 32f))
                drawPainter(painter, Size(64f, 0f))
                drawPainter(painter, Size(0.4f, 0.4f))
                drawPainter(painter, Size.Zero)
                assertEquals(1, drawer.drawCount)

                painter.onForgotten()
            } finally {
                scope.coroutineContext[Job]?.cancel()
            }
        }

    @Test
    fun onForgottenAndOnAbandoned_cancelJobsDeterministicallyAndDisposeOwnedBuffers() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameClock = ManualMonotonicFrameClock()
        val scope = CoroutineScope(dispatcher + SupervisorJob() + frameClock)
        try {
            val frames = createThreeUniformFrames(delayMillis = 50L)
            val source1 = FakeAnimatedImageFrameSource(frames, totalIterationCount = 0)
            val painter1 =
                AnimatedImagePainter(
                    frameSource = source1,
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                )

            painter1.onRemembered()
            testScheduler.runCurrent()
            assertTrue(painter1.isAnimationRunning)
            assertEquals(2, scope.coroutineContext.job.children.toList().size)

            painter1.onForgotten()
            testScheduler.runCurrent()
            assertFalse(painter1.isAnimationRunning)
            assertTrue(painter1.isDisposed)
            assertEquals(1, source1.disposeCount)
            assertTrue(scope.coroutineContext.job.children.toList().isEmpty())

            painter1.onForgotten()
            painter1.startAnimation()
            painter1.restart()
            assertFalse(painter1.isAnimationRunning)
            assertEquals(1, source1.disposeCount)

            val source2 = FakeAnimatedImageFrameSource(frames, totalIterationCount = 0)
            val painter2 =
                AnimatedImagePainter(
                    frameSource = source2,
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                )
            painter2.onRemembered()
            testScheduler.runCurrent()
            assertEquals(2, scope.coroutineContext.job.children.toList().size)

            painter2.onAbandoned()
            testScheduler.runCurrent()
            assertFalse(painter2.isAnimationRunning)
            assertTrue(painter2.isDisposed)
            assertEquals(1, source2.disposeCount)
            assertTrue(scope.coroutineContext.job.children.toList().isEmpty())
        } finally {
            scope.coroutineContext[Job]?.cancel()
        }
    }

    @Test
    fun coreGifDecoderBridge_honorsDisposalPreviousAndFiniteNetscapeLoop() = runTest {
        val red = 0xFFFF0000.toInt()
        val green = 0xFF00FF00.toInt()
        val blue = 0xFF0000FF.toInt()
        val black = 0xFF000000.toInt()
        val gifBytes =
            buildThreeFrameDisposalPreviousGif(red, green, blue, black, netscapeLoopCount = 1)
        val header = CoreGifHeaderParser().setData(gifBytes).parseHeader()
        assertEquals(CoreGifDecoder.STATUS_OK, header.status)

        val sharedDecoder = CoreGifDecoder(header, gifBytes)
        val borrowedSource =
            CoreGifFrameSource(
                decoder = sharedDecoder,
                ownsDecoder = false,
                frameToImageBitmap = { buf -> FakeImageBitmap(buf.width, buf.height, buf.pixels) },
            )
        assertEquals(2, borrowedSource.totalIterationCount)

        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameClock = ManualMonotonicFrameClock()
        val scope = CoroutineScope(dispatcher + SupervisorJob() + frameClock)
        try {
            var ended = 0
            val drawer = RecordingFrameDrawer()
            val painter =
                AnimatedImagePainter(
                    frameSource = borrowedSource,
                    scope = scope,
                    lifecycleState = null,
                    filterQuality = FilterQuality.None,
                    onAnimationEnd = { ended++ },
                    frameDrawer = drawer,
                )

            assertBitmapPixel(painter, drawer, 0, 0, red)
            painter.onRemembered()
            testScheduler.runCurrent()
            frameClock.sendFrame()
            testScheduler.runCurrent()

            advanceAndRun(frameClock, 100L)
            assertBitmapPixel(painter, drawer, 1, 1, blue)
            assertBitmapPixel(painter, drawer, 0, 0, red)

            advanceAndRun(frameClock, 100L)
            assertBitmapPixel(painter, drawer, 0, 0, green)
            assertBitmapPixel(painter, drawer, 1, 1, red)

            repeat(4) { advanceAndRun(frameClock, 100L) }
            assertFalse(painter.isAnimationRunning)
            assertEquals(2, painter.completedLoops)
            assertEquals(1, ended)

            // ownsDecoder = false preserves sharedDecoder state on disposal.
            painter.onForgotten()
            assertEquals(3, sharedDecoder.frameCount)
            sharedDecoder.clear()
        } finally {
            scope.coroutineContext[Job]?.cancel()
        }
    }

    @Test
    fun coreGifDecoderBridge_honorsDisposalBackgroundAndInfiniteLoopAndDispose() {
        val red = 0xFFFF0000.toInt()
        val blue = 0xFF0000FF.toInt()
        val bgGif = buildTwoFrameDisposalBackgroundGif(red = red, blue = blue)
        val bgSource =
            assertNotNull(
                CoreGifFrameSource.fromBytesInternal(bgGif) { buf ->
                    FakeImageBitmap(buf.width, buf.height, buf.pixels)
                }
            )
        assertEquals(
            AnimatedImagePainter.TOTAL_ITERATION_COUNT_FOREVER,
            bgSource.totalIterationCount,
        )

        bgSource.advance()
        val bgFrame0 = assertNotNull(bgSource.decodeCurrentFrameBuffer())
        assertEquals(red, bgFrame0.getPixel(0, 0))
        assertEquals(red, bgFrame0.getPixel(1, 1))

        bgSource.advance()
        val bgFrame1 = assertNotNull(bgSource.decodeCurrentFrameBuffer())
        assertEquals(blue, bgFrame1.getPixel(0, 0))
        assertEquals(0, bgFrame1.getPixel(1, 1))

        bgSource.dispose()
        assertEquals(-1, bgSource.currentFrameIndex)
        assertNull(bgSource.decodeCurrentFrameBuffer())
    }

    private fun assertBitmapPixel(
        painter: AnimatedImagePainter,
        drawer: RecordingFrameDrawer,
        x: Int,
        y: Int,
        expectedArgb: Int,
    ) {
        drawPainter(painter, Size(4f, 4f))
        val bmp = assertIs<FakeImageBitmap>(drawer.lastImage)
        assertEquals(expectedArgb, bmp.pixelAt(x, y))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class AnimatedImagePainterLifecycleTest {
    @Test
    fun dualLifecycleSignals_ignoresClearScopeAndTracksIsAnimationStarted() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameClock = ManualMonotonicFrameClock()
        val scope = CoroutineScope(dispatcher + SupervisorJob() + frameClock)
        try {
            val frames = createThreeUniformFrames(delayMillis = 100L)
            val lifecycle = GlideLifecycleState(GlideLifecycleStatus.STARTED)
            val painter =
                AnimatedImagePainter(
                    frameSource = FakeAnimatedImageFrameSource(frames, totalIterationCount = 0),
                    scope = scope,
                    lifecycleState = lifecycle,
                )

            painter.onRemembered()
            testScheduler.runCurrent()
            frameClock.sendFrame()
            testScheduler.runCurrent()
            assertTrue(painter.isAnimationRunning)

            // Stopping clearScope alone must not pause AnimatedImagePainter.
            lifecycle.setClearScopeStatus(GlideLifecycleStatus.STOPPED)
            testScheduler.runCurrent()
            assertTrue(painter.isAnimationRunning)
            advanceAndRun(frameClock, 100L)
            assertEquals(1, painter.currentFrameIndex)

            // Stopping animation signal pauses playback and keeps restart() paused.
            lifecycle.setAnimationStatus(GlideLifecycleStatus.STOPPED)
            testScheduler.runCurrent()
            assertFalse(painter.isAnimationRunning)

            painter.restart()
            testScheduler.runCurrent()
            assertFalse(painter.isAnimationRunning)

            lifecycle.setClearScopeStatus(GlideLifecycleStatus.STARTED)
            testScheduler.runCurrent()
            assertFalse(painter.isAnimationRunning)

            // Starting animation signal resumes playback.
            lifecycle.setAnimationStatus(GlideLifecycleStatus.STARTED)
            testScheduler.runCurrent()
            assertTrue(painter.isAnimationRunning)

            painter.onForgotten()
        } finally {
            scope.coroutineContext[Job]?.cancel()
        }
    }

    @Test
    fun stopImmediatelyAfterRemember_staysStoppedWhenStartedLifecycleEmitsInitialValue() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameClock = ManualMonotonicFrameClock()
        val scope = CoroutineScope(dispatcher + SupervisorJob() + frameClock)
        try {
            val frames = createThreeUniformFrames(delayMillis = 100L)
            val lifecycle = GlideLifecycleState(GlideLifecycleStatus.STARTED)
            val painter =
                AnimatedImagePainter(
                    frameSource = FakeAnimatedImageFrameSource(frames, totalIterationCount = 0),
                    scope = scope,
                    lifecycleState = lifecycle,
                )

            painter.onRemembered()
            painter.stopAnimation()
            testScheduler.runCurrent()
            assertFalse(painter.isAnimationRunning)
            assertEquals(0, frameClock.waiterCount)

            painter.onForgotten()
        } finally {
            scope.coroutineContext[Job]?.cancel()
        }
    }

    @Test
    fun frameAdvanceCommitsSnapshotAtomicallyOnPacingClockAndSkipsOnExternalClock() = runTest {
        verifyFrameAdvanceSnapshotSemantics()
    }

    @Test
    fun snapshotCommitObservers_remainDeterministicUnderConcurrentSendApplyNotifications() =
        runTest {
            val drainSignals = Channel<Unit>(Channel.CONFLATED)
            val drainScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
            val unrelatedState = mutableIntStateOf(0)
            val drainJob =
                drainScope.launch {
                    for (ignored in drainSignals) {
                        Snapshot.sendApplyNotifications()
                    }
                }
            val globalWriteHandle =
                Snapshot.registerGlobalWriteObserver { drainSignals.trySend(Unit) }
            try {
                // Verify snapshotCommitRunner hook directly for both clock types inside an active
                // MutableSnapshot before running repeated concurrent GlobalSnapshot drain
                // iterations.
                verifySnapshotCommitRunnerHookBehavior()
                repeat(25) { iteration ->
                    unrelatedState.intValue = iteration + 1
                    Snapshot.sendApplyNotifications()
                    verifyFrameAdvanceSnapshotSemantics()
                    verifyDrawPhaseOnlyInvalidation()
                    unrelatedState.intValue = -(iteration + 1)
                    Snapshot.sendApplyNotifications()
                }
            } finally {
                globalWriteHandle.dispose()
                drainSignals.close()
                drainJob.cancelAndJoin()
                drainScope.cancel()
            }
        }

    @Test
    fun infiniteLoopObeysInfiniteAnimationPolicyWithoutBlockingTestIdle() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var autoAdvance = true
        val policy =
            object : InfiniteAnimationPolicy {
                override suspend fun <R> onInfiniteOperation(block: suspend () -> R): R {
                    if (autoAdvance) {
                        throw CancellationException("Infinite animations are disabled on tests")
                    }
                    return block()
                }
            }
        val frameClock = ManualMonotonicFrameClock()
        val scope = CoroutineScope(dispatcher + SupervisorJob() + frameClock + policy)
        try {
            val frames = createThreeUniformFrames(delayMillis = 100L)
            val infiniteLoops = AnimatedImagePainter.TOTAL_ITERATION_COUNT_FOREVER
            val drawer = RecordingFrameDrawer()
            val infinitePainter =
                AnimatedImagePainter(
                    frameSource =
                        FakeAnimatedImageFrameSource(frames, totalIterationCount = infiniteLoops),
                    scope = scope,
                    lifecycleState = null,
                    filterQuality = FilterQuality.Low,
                    onAnimationEnd = null,
                    frameDrawer = drawer,
                )

            infinitePainter.onRemembered()
            testScheduler.runCurrent()
            assertFalse(infinitePainter.isAnimationRunning)
            assertEquals(0, frameClock.waiterCount)
            assertTrue(scope.isActive)
            drawPainter(infinitePainter, Size(16f, 16f))
            assertSame(frames[0].bitmap, drawer.lastImage)

            // Finite loop GIFs still run through completion under the same test policy.
            val finitePainter =
                AnimatedImagePainter(
                    frameSource = FakeAnimatedImageFrameSource(frames, totalIterationCount = 1),
                    scope = scope,
                )
            finitePainter.onRemembered()
            testScheduler.runCurrent()
            assertTrue(finitePainter.isAnimationRunning)
            assertEquals(1, frameClock.waiterCount)
            finitePainter.onForgotten()

            // When autoAdvance is disabled, the infinite animation advances normally.
            autoAdvance = false
            infinitePainter.startAnimation()
            testScheduler.runCurrent()
            assertTrue(infinitePainter.isAnimationRunning)
            assertEquals(1, frameClock.waiterCount)
            frameClock.sendFrame()
            testScheduler.runCurrent()
            advanceAndRun(frameClock, 100L)
            assertEquals(1, infinitePainter.currentFrameIndex)
            infinitePainter.onForgotten()
        } finally {
            scope.coroutineContext[Job]?.cancel()
        }
    }
}

private fun TestScope.advanceAndRun(clock: ManualMonotonicFrameClock, millis: Long) {
    clock.advanceByMillis(millis)
    testScheduler.runCurrent()
}

private fun observeSnapshotReads(block: () -> Unit): Set<Any> {
    val reads = mutableSetOf<Any>()
    Snapshot.observe(readObserver = { reads.add(it) }, block = block)
    return reads.toSet()
}

private fun createObservedLoopPainter(
    scope: CoroutineScope,
    drawer: RecordingFrameDrawer,
): AnimatedImagePainter =
    AnimatedImagePainter(
        frameSource =
            FakeAnimatedImageFrameSource(
                frames = createThreeUniformFrames(delayMillis = 50L, width = 12, height = 10),
                totalIterationCount = 0,
            ),
        scope = scope,
        lifecycleState = null,
        filterQuality = FilterQuality.Low,
        onAnimationEnd = null,
        frameDrawer = drawer,
    )

private fun TestScope.verifyDrawPhaseOnlyInvalidation() {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val frameClock = ManualMonotonicFrameClock()
    val scope = CoroutineScope(dispatcher + SupervisorJob() + frameClock)
    var applyHandle: ObserverHandle? = null
    try {
        val drawer = RecordingFrameDrawer()
        val painter = createObservedLoopPainter(scope, drawer)
        val observedCompositionReads = observeSnapshotReads {
            painter.onRemembered()
            assertEquals(Size(12f, 10f), painter.intrinsicSize)
            assertTrue(painter.isAnimationRunning)
            assertEquals(0, painter.currentFrameIndex)
        }
        testScheduler.runCurrent()

        val observedDrawReads = observeSnapshotReads { drawPainter(painter, Size(12f, 10f)) }
        assertTrue(observedCompositionReads.isEmpty())
        assertTrue(observedDrawReads.isNotEmpty())
        // Flush painter's initial GlobalSnapshot write and freeze read sets before observing.
        Snapshot.sendApplyNotifications()

        var compositionInvalidations = 0
        var drawInvalidations = 0
        applyHandle =
            Snapshot.registerApplyObserver { changed, _ ->
                if (changed.any { it in observedCompositionReads }) compositionInvalidations++
                if (changed.any { it in observedDrawReads }) drawInvalidations++
            }

        Snapshot.withMutableSnapshot {
            frameClock.sendFrame()
            testScheduler.runCurrent()
        }
        repeat(5) {
            Snapshot.withMutableSnapshot { advanceAndRun(frameClock, 50L) }
            drawPainter(painter, Size(12f, 10f))
        }

        assertEquals(0, compositionInvalidations)
        assertEquals(5, drawInvalidations)
        assertEquals(6, drawer.drawCount)
        applyHandle.dispose()
        applyHandle = null
        painter.onForgotten()
    } finally {
        applyHandle?.dispose()
        scope.coroutineContext[Job]?.cancel()
    }
}

private fun TestScope.verifyFrameAdvanceSnapshotSemantics() {
    val frames = createThreeUniformFrames(delayMillis = 100L)
    verifyPacingClockAtomicSnapshotCommit(frames)
    verifyExternalClockSkipsMutableSnapshot(frames)
}

private fun createTestPacingClock(delegate: ManualMonotonicFrameClock): PacingMonotonicFrameClock =
    object : PacingMonotonicFrameClock(tickDelayMillis = 0L) {
        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R =
            delegate.withFrameNanos(onFrame)
    }

private fun TestScope.verifyPacingClockAtomicSnapshotCommit(frames: List<FakeFrame>) {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val pacingDelegate = ManualMonotonicFrameClock()
    val pacingClock = createTestPacingClock(pacingDelegate)
    val pacingScope = CoroutineScope(dispatcher + SupervisorJob() + pacingClock)
    var handle: ObserverHandle? = null
    try {
        val drawer = RecordingFrameDrawer()
        val pacingPainter =
            AnimatedImagePainter(
                frameSource = FakeAnimatedImageFrameSource(frames, totalIterationCount = 0),
                scope = pacingScope,
                lifecycleState = null,
                filterQuality = FilterQuality.Low,
                onAnimationEnd = null,
                frameDrawer = drawer,
            )
        pacingPainter.onRemembered()
        testScheduler.runCurrent()
        val pacingFrameState =
            observeSnapshotReads { drawPainter(pacingPainter, Size(16f, 16f)) }.single()
        // Flush pacingPainter's initial GlobalSnapshot write before registering an apply observer.
        Snapshot.sendApplyNotifications()

        var applyNotifications = 0
        handle =
            Snapshot.registerApplyObserver { changed, _ ->
                if (pacingFrameState in changed) {
                    applyNotifications++
                }
            }

        // Baseline and non-advancing ticks must not trigger Snapshot apply notifications.
        pacingDelegate.sendFrame()
        testScheduler.runCurrent()
        advanceAndRun(pacingDelegate, 30L)
        advanceAndRun(pacingDelegate, 30L)
        assertEquals(0, pacingPainter.currentFrameIndex)
        assertEquals(0, applyNotifications)

        // Advancing across 100ms on PacingMonotonicFrameClock commits in one snapshot apply.
        advanceAndRun(pacingDelegate, 40L)
        assertEquals(1, pacingPainter.currentFrameIndex)
        assertEquals(1, applyNotifications)
        handle.dispose()
        handle = null
        pacingPainter.onForgotten()
    } finally {
        handle?.dispose()
        pacingScope.coroutineContext[Job]?.cancel()
    }
}

private fun TestScope.verifyExternalClockSkipsMutableSnapshot(frames: List<FakeFrame>) {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val externalClock = ManualMonotonicFrameClock()
    val externalScope = CoroutineScope(dispatcher + SupervisorJob() + externalClock)
    val externalSnapshot = Snapshot.takeMutableSnapshot()
    try {
        externalSnapshot.enter {
            var externalSnapshotCommits = 0
            val drawer = RecordingFrameDrawer()
            val externalPainter =
                AnimatedImagePainter(
                    frameSource = FakeAnimatedImageFrameSource(frames, totalIterationCount = 0),
                    scope = externalScope,
                    lifecycleState = null,
                    filterQuality = FilterQuality.Low,
                    onAnimationEnd = null,
                    frameDrawer = drawer,
                    snapshotCommitRunner = { block ->
                        externalSnapshotCommits++
                        Snapshot.withMutableSnapshot(block)
                    },
                )
            externalPainter.onRemembered()
            testScheduler.runCurrent()
            externalClock.sendFrame()
            testScheduler.runCurrent()
            advanceAndRun(externalClock, 100L)
            assertEquals(1, externalPainter.currentFrameIndex)
            assertEquals(0, externalSnapshotCommits)
            drawPainter(externalPainter, Size(16f, 16f))
            assertSame(frames[1].bitmap, drawer.lastImage)
            externalPainter.onForgotten()
        }
    } finally {
        externalSnapshot.dispose()
        externalScope.coroutineContext[Job]?.cancel()
    }
}

private fun TestScope.verifySnapshotCommitRunnerHookBehavior() {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val pacingDelegate = ManualMonotonicFrameClock()
    val pacingClock = createTestPacingClock(pacingDelegate)
    val pacingScope = CoroutineScope(dispatcher + SupervisorJob() + pacingClock)
    val activeSnapshot = Snapshot.takeMutableSnapshot()
    try {
        activeSnapshot.enter {
            var commitCalls = 0
            val frames = createThreeUniformFrames(delayMillis = 100L)
            val painter =
                AnimatedImagePainter(
                    frameSource = FakeAnimatedImageFrameSource(frames, totalIterationCount = 0),
                    scope = pacingScope,
                    lifecycleState = null,
                    filterQuality = FilterQuality.Low,
                    onAnimationEnd = null,
                    frameDrawer = RecordingFrameDrawer(),
                    snapshotCommitRunner = { block ->
                        commitCalls++
                        Snapshot.withMutableSnapshot(block)
                    },
                )
            painter.onRemembered()
            testScheduler.runCurrent()
            pacingDelegate.sendFrame()
            testScheduler.runCurrent()
            advanceAndRun(pacingDelegate, 50L)
            assertEquals(0, commitCalls)

            advanceAndRun(pacingDelegate, 50L)
            assertEquals(1, painter.currentFrameIndex)
            assertEquals(1, commitCalls)
            painter.onForgotten()
        }
    } finally {
        activeSnapshot.dispose()
        pacingScope.coroutineContext[Job]?.cancel()
    }
}

private fun createThreeUniformFrames(
    delayMillis: Long,
    width: Int = 16,
    height: Int = 16,
): List<FakeFrame> =
    listOf(
        FakeFrame(FakeImageBitmap(width, height, tag = 0), delayMillis),
        FakeFrame(FakeImageBitmap(width, height, tag = 1), delayMillis),
        FakeFrame(FakeImageBitmap(width, height, tag = 2), delayMillis),
    )

private fun drawPainter(
    painter: AnimatedImagePainter,
    size: Size,
    alpha: Float = DefaultAlpha,
    colorFilter: ColorFilter? = null,
) {
    CanvasDrawScope().draw(
        density = Density(1f),
        layoutDirection = LayoutDirection.Ltr,
        canvas = NoOpCanvas,
        size = size,
    ) {
        with(painter) { draw(size = size, alpha = alpha, colorFilter = colorFilter) }
    }
}

private class ManualMonotonicFrameClock(initialTimeNanos: Long = 0L) : MonotonicFrameClock {
    var currentTimeNanos: Long = initialTimeNanos
        private set

    private val waiters = mutableListOf<Pair<CancellableContinuation<Any?>, (Long) -> Any?>>()

    val waiterCount: Int
        get() = waiters.size

    @Suppress("UNCHECKED_CAST")
    override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R =
        suspendCancellableCoroutine { cont ->
            val entry = (cont as CancellableContinuation<Any?>) to (onFrame as (Long) -> Any?)
            waiters.add(entry)
            cont.invokeOnCancellation { waiters.remove(entry) }
        }

    fun sendFrame(frameTimeNanos: Long = currentTimeNanos) {
        currentTimeNanos = frameTimeNanos
        val snapshot = waiters.toList()
        waiters.clear()
        for ((cont, onFrame) in snapshot) {
            if (cont.isActive) {
                val result = runCatching { onFrame(frameTimeNanos) }
                cont.resumeWith(result)
            }
        }
    }

    fun advanceByMillis(millis: Long) {
        sendFrame(currentTimeNanos + millis * 1_000_000L)
    }

    fun advanceTimeOnly(deltaNanos: Long) {
        currentTimeNanos += deltaNanos
    }
}

private class RecordingFrameDrawer : AnimatedFrameDrawer {
    var drawCount: Int = 0
    var lastImage: ImageBitmap? = null
    var lastDstSize: IntSize? = null
    var lastAlpha: Float = DefaultAlpha
    var lastColorFilter: ColorFilter? = null
    var lastFilterQuality: FilterQuality = FilterQuality.Low

    override fun androidx.compose.ui.graphics.drawscope.DrawScope.drawFrame(
        image: ImageBitmap,
        dstSize: IntSize,
        alpha: Float,
        colorFilter: ColorFilter?,
        filterQuality: FilterQuality,
    ) {
        drawCount++
        lastImage = image
        lastDstSize = dstSize
        lastAlpha = alpha
        lastColorFilter = colorFilter
        lastFilterQuality = filterQuality
    }
}

private data class FakeFrame(val bitmap: ImageBitmap, val delayMillis: Long)

private class FakeAnimatedImageFrameSource(
    private val frames: List<FakeFrame>,
    override val totalIterationCount: Int,
) : AnimatedImageFrameSource {
    private var pointer: Int = -1
    var disposeCount: Int = 0
        private set

    override val intrinsicWidth: Int
        get() = frames.firstOrNull()?.bitmap?.width ?: 0

    override val intrinsicHeight: Int
        get() = frames.firstOrNull()?.bitmap?.height ?: 0

    override val frameCount: Int
        get() = frames.size

    override val currentFrameIndex: Int
        get() = pointer

    override fun advance() {
        if (frames.isNotEmpty()) {
            pointer = (pointer + 1) % frames.size
        }
    }

    override fun nextDelayMillis(): Long = frames.getOrNull(pointer)?.delayMillis ?: 0L

    override fun decodeCurrentFrameBitmap(): ImageBitmap? = frames.getOrNull(pointer)?.bitmap

    override fun reset() {
        pointer = -1
    }

    override fun dispose() {
        disposeCount++
    }
}

private class FakeImageBitmap(
    override val width: Int = 16,
    override val height: Int = 16,
    private val pixels: IntArray = IntArray(width * height),
    val tag: Int = 0,
) : ImageBitmap {
    override val colorSpace: ColorSpace = ColorSpaces.Srgb
    override val hasAlpha: Boolean = true
    override val config: ImageBitmapConfig = ImageBitmapConfig.Argb8888

    fun pixelAt(x: Int, y: Int): Int = pixels[y * width + x]

    override fun readPixels(
        buffer: IntArray,
        startX: Int,
        startY: Int,
        width: Int,
        height: Int,
        bufferOffset: Int,
        stride: Int,
    ) {
        for (row in 0 until height) {
            val srcStart = (startY + row) * this.width + startX
            pixels.copyInto(
                destination = buffer,
                destinationOffset = bufferOffset + row * stride,
                startIndex = srcStart,
                endIndex = srcStart + width,
            )
        }
    }

    override fun prepareToDraw() = Unit
}

@Suppress("TooManyFunctions")
private object NoOpCanvas : Canvas {
    override fun save() = Unit

    override fun restore() = Unit

    override fun saveLayer(bounds: Rect, paint: Paint) = Unit

    override fun translate(dx: Float, dy: Float) = Unit

    override fun scale(sx: Float, sy: Float) = Unit

    override fun rotate(degrees: Float) = Unit

    override fun skew(sx: Float, sy: Float) = Unit

    override fun concat(matrix: androidx.compose.ui.graphics.Matrix) = Unit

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

    override fun drawVertices(
        vertices: Vertices,
        blendMode: androidx.compose.ui.graphics.BlendMode,
        paint: Paint,
    ) = Unit

    override fun enableZ() = Unit

    override fun disableZ() = Unit
}

private fun buildThreeFrameDisposalPreviousGif(
    red: Int,
    green: Int,
    blue: Int,
    black: Int,
    netscapeLoopCount: Int,
): ByteArray {
    val buf = Buffer()
    writeHeaderAndLsd(buf, width = 4, height = 4, gctSizeExponent = 1)
    writeRgbColorTable(buf, intArrayOf(red, green, blue, black))
    writeNetscapeExtension(buf, netscapeLoopCount)

    writeGce(buf, delayCentiseconds = 10, disposal = CoreGifFrame.DISPOSAL_NONE)
    writeImageDescriptor(buf, 0, 0, 4, 4)
    writeLzwImageData(buf, minCodeSize = 2, ByteArray(16) { 0 })

    writeGce(buf, delayCentiseconds = 10, disposal = CoreGifFrame.DISPOSAL_PREVIOUS)
    writeImageDescriptor(buf, 1, 1, 2, 2)
    writeLzwImageData(buf, minCodeSize = 2, ByteArray(4) { 2 })

    writeGce(buf, delayCentiseconds = 10, disposal = CoreGifFrame.DISPOSAL_NONE)
    writeImageDescriptor(buf, 0, 0, 1, 1)
    writeLzwImageData(buf, minCodeSize = 2, byteArrayOf(1))

    buf.writeByte(0x3B)
    return buf.readByteArray()
}

private fun buildTwoFrameDisposalBackgroundGif(red: Int, blue: Int): ByteArray {
    val buf = Buffer()
    writeHeaderAndLsd(buf, width = 2, height = 2, gctSizeExponent = 1)
    writeRgbColorTable(buf, intArrayOf(0x00000000, red, blue, 0xFF000000.toInt()))
    writeNetscapeExtension(buf, loopCount = 0)

    writeGce(
        buf,
        delayCentiseconds = 5,
        disposal = CoreGifFrame.DISPOSAL_BACKGROUND,
        hasTransparency = true,
        transparentIndex = 0,
    )
    writeImageDescriptor(buf, 0, 0, 2, 2)
    writeLzwImageData(buf, minCodeSize = 2, ByteArray(4) { 1 })

    writeGce(
        buf,
        delayCentiseconds = 5,
        disposal = CoreGifFrame.DISPOSAL_NONE,
        hasTransparency = true,
        transparentIndex = 0,
    )
    writeImageDescriptor(buf, 0, 0, 1, 1)
    writeLzwImageData(buf, minCodeSize = 2, byteArrayOf(2))

    buf.writeByte(0x3B)
    return buf.readByteArray()
}

private fun writeHeaderAndLsd(out: Buffer, width: Int, height: Int, gctSizeExponent: Int) {
    out.writeUtf8("GIF89a")
    out.writeShortLe(width)
    out.writeShortLe(height)
    val packed = 0x80 or (1 shl 5) or (gctSizeExponent and 0x07)
    out.writeByte(packed)
    out.writeByte(0)
    out.writeByte(0)
}

private fun writeRgbColorTable(out: Buffer, rgbColors: IntArray) {
    for (color in rgbColors) {
        out.writeByte((color shr 16) and 0xFF)
        out.writeByte((color shr 8) and 0xFF)
        out.writeByte(color and 0xFF)
    }
}

private fun writeNetscapeExtension(out: Buffer, loopCount: Int) {
    out.writeByte(0x21)
    out.writeByte(0xFF)
    out.writeByte(11)
    out.writeUtf8("NETSCAPE2.0")
    out.writeByte(3)
    out.writeByte(1)
    out.writeShortLe(loopCount)
    out.writeByte(0)
}

private fun writeGce(
    out: Buffer,
    delayCentiseconds: Int,
    disposal: Int,
    hasTransparency: Boolean = false,
    transparentIndex: Int = 0,
) {
    out.writeByte(0x21)
    out.writeByte(0xF9)
    out.writeByte(0x04)
    val packed = ((disposal and 0x07) shl 2) or (if (hasTransparency) 1 else 0)
    out.writeByte(packed)
    out.writeShortLe(delayCentiseconds)
    out.writeByte(transparentIndex)
    out.writeByte(0x00)
}

private fun writeImageDescriptor(out: Buffer, left: Int, top: Int, width: Int, height: Int) {
    out.writeByte(0x2C)
    out.writeShortLe(left)
    out.writeShortLe(top)
    out.writeShortLe(width)
    out.writeShortLe(height)
    out.writeByte(0)
}

private fun writeLzwImageData(out: Buffer, minCodeSize: Int, pixelIndices: ByteArray) {
    out.writeByte(minCodeSize)
    val clearCode = 1 shl minCodeSize
    val eoiCode = clearCode + 1
    val codeSize = minCodeSize + 1
    val maxEntriesBeforeResize = (1 shl codeSize) - (clearCode + 2)

    val bitStream = mutableListOf<Byte>()
    var bitBuffer = 0
    var bitCount = 0

    fun emitCode(code: Int) {
        bitBuffer = bitBuffer or (code shl bitCount)
        bitCount += codeSize
        while (bitCount >= 8) {
            bitStream.add((bitBuffer and 0xFF).toByte())
            bitBuffer = bitBuffer ushr 8
            bitCount -= 8
        }
    }

    emitCode(clearCode)
    var emittedSinceClear = 0
    for (pixel in pixelIndices) {
        emitCode(pixel.toInt() and 0xFF)
        emittedSinceClear++
        if (emittedSinceClear >= maxEntriesBeforeResize) {
            emitCode(clearCode)
            emittedSinceClear = 0
        }
    }
    emitCode(eoiCode)
    if (bitCount > 0) {
        bitStream.add((bitBuffer and 0xFF).toByte())
    }

    var offset = 0
    while (offset < bitStream.size) {
        val chunk = minOf(255, bitStream.size - offset)
        out.writeByte(chunk)
        for (i in 0 until chunk) {
            out.writeByte(bitStream[offset + i].toInt() and 0xFF)
        }
        offset += chunk
    }
    out.writeByte(0x00)
}
