@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.bumptech.glide.compose

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.load.engine.cache.NoOpDiskCache
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.withWasmDefaults
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest

class WasmGlideSubcompositionAndTransitionTest : GlideSubcompositionAndTransitionTest() {
    @Test
    fun glidePainterAnimatedGifUsesRememberedScopeClockAndLifecycleOnWasm() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val core =
            GlideCore.Builder()
                .withWasmDefaults()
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
        val clock = WasmWiringManualClock()
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(dispatcher + scopeJob + clock)
        val lifecycle = GlideLifecycleState(GlideLifecycleStatus.STOPPED)
        try {
            val manager = GlideRequestManager(core)
            val painter =
                GlidePainter(
                    requestBuilder =
                        manager
                            .load(createRedBlueTwoFrameGifBytes())
                            .override(WASM_GIF_SIZE_PX, WASM_GIF_SIZE_PX),
                    size = ImmediateGlideSize(GlideSize(WASM_GIF_SIZE_PX, WASM_GIF_SIZE_PX)),
                    scope = scope,
                    lifecycleState = lifecycle,
                )
            painter.onRemembered()
            testScheduler.runCurrent()

            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            val animated = assertIs<ManagedAnimatedImagePainter>(painter.activeDelegatePainter)
            assertFalse(animated.isAnimationRunning)
            assertEquals(0, clock.waiterCount)
            assertEquals(WASM_RED_PIXEL, readWasmTopLeftPixel(painter))

            lifecycle.start()
            testScheduler.runCurrent()
            assertTrue(animated.isAnimationRunning)
            assertEquals(1, clock.waiterCount)

            clock.sendFrame(0L)
            testScheduler.runCurrent()
            clock.sendFrame(WASM_FRAME_ADVANCE_MS)
            testScheduler.runCurrent()
            assertEquals(WASM_BLUE_PIXEL, readWasmTopLeftPixel(painter))

            painter.onForgotten()
            testScheduler.runCurrent()
            assertTrue(animated.isDisposed)
            assertFalse(animated.isAnimationRunning)
        } finally {
            scopeJob.cancel()
            core.shutdown()
        }
    }

    private fun readWasmTopLeftPixel(painter: GlidePainter): Int {
        val targetBitmap = ImageBitmap(WASM_GIF_SIZE_PX, WASM_GIF_SIZE_PX)
        CanvasDrawScope().draw(
            density = Density(1f),
            layoutDirection = LayoutDirection.Ltr,
            canvas = Canvas(targetBitmap),
            size = Size(WASM_GIF_SIZE_PX.toFloat(), WASM_GIF_SIZE_PX.toFloat()),
        ) {
            painter.drawForTest(this)
        }
        val pixels = IntArray(WASM_GIF_SIZE_PX * WASM_GIF_SIZE_PX)
        targetBitmap.readPixels(pixels)
        return pixels[0]
    }
}

private class WasmWiringManualClock : MonotonicFrameClock {
    private var nextWaiter: CancellableContinuation<Long>? = null
    var waiterCount: Int = 0
        private set

    private var currentTimeNanos: Long = 0L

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
        currentTimeNanos += deltaMillis * WASM_NANOS_PER_MILLI
        val waiter = nextWaiter ?: return
        nextWaiter = null
        waiter.resume(currentTimeNanos)
    }
}

private const val WASM_GIF_SIZE_PX = 2
private const val WASM_FRAME_ADVANCE_MS = 60L
private const val WASM_NANOS_PER_MILLI = 1_000_000L
private const val WASM_RED_PIXEL = 0xFFFF0000.toInt()
private const val WASM_BLUE_PIXEL = 0xFF0000FF.toInt()
