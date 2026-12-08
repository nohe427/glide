@file:OptIn(ExperimentalTestApi::class, ExperimentalWasmJsInterop::class)

package com.bumptech.glide.parity

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import kotlin.coroutines.resume
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js
import kotlinx.coroutines.suspendCancellableCoroutine

internal actual fun SemanticsNodeInteraction.captureParityNodeToImage(): ImageBitmap =
    captureToImage()

internal actual suspend fun ComposeUiTest.awaitParityCondition(
    timeoutMillis: Long,
    condition: () -> Boolean,
) {
    val startMs = jsEpochNowMs()
    while (!condition()) {
        waitForIdle()
        if (condition()) {
            return
        }
        val elapsed = jsEpochNowMs() - startMs
        check(elapsed < timeoutMillis) {
            "Timed out after $timeoutMillis ms waiting for parity UI condition"
        }
        awaitRealDelayMs(WASM_POLL_INTERVAL_MS)
    }
}

internal actual suspend fun ComposeUiTest.awaitParityConditionWithManualClock(
    timeoutMillis: Long,
    condition: () -> Boolean,
) {
    val startMs = jsEpochNowMs()
    while (!condition()) {
        mainClock.advanceTimeByFrame()
        waitForIdle()
        if (condition()) {
            return
        }
        val elapsed = jsEpochNowMs() - startMs
        check(elapsed < timeoutMillis) {
            "Timed out after $timeoutMillis ms waiting for parity UI condition"
        }
        awaitRealDelayMs(WASM_POLL_INTERVAL_MS)
    }
}

internal actual suspend fun ComposeUiTest.advanceParityGifAnimation(stepMillis: Long) {
    mainClock.advanceTimeBy(stepMillis)
    waitForIdle()
}

private suspend fun awaitRealDelayMs(ms: Int) {
    suspendCancellableCoroutine { continuation ->
        jsScheduleRealTimeout(ms) {
            if (continuation.isActive) {
                continuation.resume(Unit)
            }
        }
    }
}

private fun jsEpochNowMs(): Double = js("Date.now()")

private fun jsScheduleRealTimeout(ms: Int, action: () -> Unit): Unit =
    js("{ globalThis.setTimeout(action, ms); }")

private const val WASM_POLL_INTERVAL_MS = 10
