@file:OptIn(
    kotlinx.coroutines.ExperimentalCoroutinesApi::class,
    androidx.compose.ui.test.ExperimentalTestApi::class,
)

package com.bumptech.glide.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.paint
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.cache.NoOpDiskCache
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.withJvmDefaults
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

class JvmGlideSubcompositionAndTransitionTest : GlideSubcompositionAndTransitionTest() {
    @Test
    fun glidePainter_animatedGifUsesRememberedScopeClockAndLifecycleWithoutOffThreadWrites() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val core = createDeterministicJvmCore(dispatcher)
            val defaultDispatcherNotifs = AtomicInteger(0)
            val observer = registerDefaultDispatcherSnapshotObserver(defaultDispatcherNotifs)
            val clock = WiringTestManualClock()
            val scopeJob = SupervisorJob()
            val scope = CoroutineScope(dispatcher + scopeJob + clock)
            val lifecycle = GlideLifecycleState(GlideLifecycleStatus.STOPPED)
            try {
                val manager = GlideRequestManager(core)
                val painter = createGifPainter(manager, scope, lifecycle, skipMemoryCache = true)
                painter.onRemembered()
                testScheduler.runCurrent()

                assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
                val animated = assertIs<ManagedAnimatedImagePainter>(painter.activeDelegatePainter)
                assertAnimatedWiringLifecycleAndClock(
                    painter = painter,
                    animated = animated,
                    lifecycle = lifecycle,
                    clock = clock,
                    runPending = { testScheduler.runCurrent() },
                    defaultDispatcherNotifs = defaultDispatcherNotifs,
                )
            } finally {
                observer.dispose()
                scopeJob.cancel()
                core.shutdown()
            }
        }

    @Test
    fun glidePainter_syncMemoryCacheHit_wiresScopeAndLifecycleToAnimatedPainter() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val core = createDeterministicJvmCore(dispatcher)
        val defaultDispatcherNotifs = AtomicInteger(0)
        val observer = registerDefaultDispatcherSnapshotObserver(defaultDispatcherNotifs)
        val clock = WiringTestManualClock()
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(dispatcher + scopeJob + clock)
        val lifecycle = GlideLifecycleState(GlideLifecycleStatus.STOPPED)
        try {
            val manager = GlideRequestManager(core)
            val gifBytes = createRedBlueTwoFrameGifBytes()
            val priming = createGifPainter(manager, scope, lifecycle, false, gifBytes)
            priming.onRemembered()
            testScheduler.runCurrent()
            assertEquals(GlidePainterStatus.SUCCEEDED, priming.status)
            priming.onForgotten()
            testScheduler.runCurrent()

            val hitPainter = createGifPainter(manager, scope, lifecycle, false, gifBytes)
            hitPainter.onRemembered()
            assertEquals(GlidePainterStatus.SUCCEEDED, hitPainter.status)
            val success = assertIs<RequestState.Success>(hitPainter.requestState)
            assertEquals(CoreDataSource.MEMORY_CACHE, success.dataSource)

            val animated = assertIs<ManagedAnimatedImagePainter>(hitPainter.activeDelegatePainter)
            assertAnimatedWiringLifecycleAndClock(
                painter = hitPainter,
                animated = animated,
                lifecycle = lifecycle,
                clock = clock,
                runPending = { testScheduler.runCurrent() },
                defaultDispatcherNotifs = defaultDispatcherNotifs,
            )
        } finally {
            observer.dispose()
            scopeJob.cancel()
            core.shutdown()
        }
    }

    @Test
    fun rememberGlidePainter_animatedGifInComposition_runsOnComposeClockWithoutExtraRecomposes() =
        runComposeUiTest {
            mainClock.autoAdvance = false
            val core = GlideCore.Builder().withJvmDefaults().diskCache(NoOpDiskCache()).build()
            val defaultDispatcherNotifs = AtomicInteger(0)
            val observer = registerDefaultDispatcherSnapshotObserver(defaultDispatcherNotifs)
            var active by mutableStateOf(true)
            var capturedPainter: GlidePainter? = null
            var compositions = 0
            try {
                val manager = GlideRequestManager(core)
                val gifBytes = createRedBlueTwoFrameGifBytes()
                setContent {
                    compositions++
                    if (active) {
                        val painter =
                            rememberGlidePainter(model = gifBytes, requestManager = manager)
                        capturedPainter = painter
                        Box(modifier = Modifier.size(COMPOSE_BOX_DP.dp).paint(painter))
                    }
                }
                mainClock.advanceTimeByFrame()
                var attempts = 0
                while (
                    capturedPainter?.status != GlidePainterStatus.SUCCEEDED &&
                        attempts < MAX_UI_POLL_ATTEMPTS
                ) {
                    attempts++
                    withContext(Dispatchers.Default) { delay(POLL_STEP_MS) }
                    mainClock.advanceTimeByFrame()
                }
                assertEquals(GlidePainterStatus.SUCCEEDED, capturedPainter?.status)
                val animated =
                    assertIs<ManagedAnimatedImagePainter>(capturedPainter?.activeDelegatePainter)
                val compositionsAtReady = compositions
                repeat(COMPOSE_PLAYBACK_STEPS) { mainClock.advanceTimeBy(COMPOSE_STEP_MS) }

                assertEquals(compositionsAtReady, compositions)
                assertEquals(0, defaultDispatcherNotifs.get())

                active = false
                mainClock.advanceTimeByFrame()
                waitForIdle()
                assertTrue(animated.isDisposed)
                assertFalse(animated.isAnimationRunning)
            } finally {
                observer.dispose()
                core.shutdown()
            }
        }

    private fun createGifPainter(
        manager: GlideRequestManager,
        scope: CoroutineScope,
        lifecycle: GlideLifecycleState,
        skipMemoryCache: Boolean,
        gifBytes: ByteArray = createRedBlueTwoFrameGifBytes(),
    ): GlidePainter =
        GlidePainter(
            requestBuilder =
                manager
                    .load(gifBytes)
                    .override(GIF_SIZE_PX, GIF_SIZE_PX)
                    .skipMemoryCache(skipMemoryCache),
            size = ImmediateGlideSize(GlideSize(GIF_SIZE_PX, GIF_SIZE_PX)),
            scope = scope,
            lifecycleState = lifecycle,
        )

    private suspend fun assertAnimatedWiringLifecycleAndClock(
        painter: GlidePainter,
        animated: ManagedAnimatedImagePainter,
        lifecycle: GlideLifecycleState,
        clock: WiringTestManualClock,
        runPending: () -> Unit,
        defaultDispatcherNotifs: AtomicInteger,
    ) {
        assertFalse(animated.isAnimationRunning)
        assertEquals(0, clock.waiterCount)
        withContext(Dispatchers.Default) { delay(IDLE_WAIT_MS) }
        runPending()
        assertEquals(0, defaultDispatcherNotifs.get())
        assertEquals(RED_PIXEL, readTopLeftPixel(painter))

        lifecycle.start()
        runPending()
        assertTrue(animated.isAnimationRunning)
        assertEquals(1, clock.waiterCount)

        clock.sendFrame(deltaMillis = 0L)
        runPending()
        clock.sendFrame(deltaMillis = FRAME_ADVANCE_MS)
        runPending()
        assertEquals(BLUE_PIXEL, readTopLeftPixel(painter))
        assertEquals(0, defaultDispatcherNotifs.get())

        painter.onForgotten()
        runPending()
        assertTrue(animated.isDisposed)
        assertFalse(animated.isAnimationRunning)
    }

    private fun readTopLeftPixel(painter: GlidePainter): Int {
        val targetBitmap = ImageBitmap(GIF_SIZE_PX, GIF_SIZE_PX)
        CanvasDrawScope().draw(
            density = Density(1f),
            layoutDirection = LayoutDirection.Ltr,
            canvas = Canvas(targetBitmap),
            size = Size(GIF_SIZE_PX.toFloat(), GIF_SIZE_PX.toFloat()),
        ) {
            painter.drawForTest(this)
        }
        val pixels = IntArray(GIF_SIZE_PX * GIF_SIZE_PX)
        targetBitmap.readPixels(pixels)
        return pixels[0]
    }
}

private fun createDeterministicJvmCore(dispatcher: TestDispatcher): GlideCore =
    GlideCore.Builder()
        .withJvmDefaults()
        .diskCache(NoOpDiskCache())
        .dispatchers(
            GlideDispatchers(
                diskDispatcher = dispatcher,
                sourceDispatcher = dispatcher,
                sourceUnlimitedDispatcher = dispatcher,
                animationDispatcher = dispatcher,
            )
        )
        .mainFrameScheduler { action -> action() }
        .build()

private fun registerDefaultDispatcherSnapshotObserver(
    counter: AtomicInteger
): androidx.compose.runtime.snapshots.ObserverHandle =
    Snapshot.registerApplyObserver { _, _ ->
        if (Thread.currentThread().name.contains("DefaultDispatcher")) {
            counter.incrementAndGet()
        }
    }

private class WiringTestManualClock : MonotonicFrameClock {
    private var nextWaiter: CancellableContinuation<Long>? = null
    var waiterCount: Int = 0
        private set

    var currentTimeNanos: Long = 0L
        private set

    override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
        val frameTime = suspendCancellableCoroutine { cont ->
            waiterCount++
            nextWaiter = cont
            cont.invokeOnCancellation {
                if (nextWaiter === cont) {
                    nextWaiter = null
                }
            }
        }
        return onFrame(frameTime)
    }

    fun sendFrame(deltaMillis: Long) {
        currentTimeNanos += deltaMillis * NANOS_PER_MILLI
        val waiter = nextWaiter ?: return
        nextWaiter = null
        waiter.resume(currentTimeNanos)
    }
}

private const val GIF_SIZE_PX = 2
private const val COMPOSE_BOX_DP = 16
private const val IDLE_WAIT_MS = 50L
private const val FRAME_ADVANCE_MS = 60L
private const val COMPOSE_STEP_MS = 30L
private const val COMPOSE_PLAYBACK_STEPS = 4
private const val POLL_STEP_MS = 5L
private const val MAX_UI_POLL_ATTEMPTS = 200
private const val NANOS_PER_MILLI = 1_000_000L
private const val RED_PIXEL = 0xFFFF0000.toInt()
private const val BLUE_PIXEL = 0xFF0000FF.toInt()
