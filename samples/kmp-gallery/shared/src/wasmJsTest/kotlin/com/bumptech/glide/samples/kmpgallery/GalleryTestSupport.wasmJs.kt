@file:OptIn(ExperimentalTestApi::class, ExperimentalWasmJsInterop::class)

package com.bumptech.glide.samples.kmpgallery

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import kotlin.coroutines.resume
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js
import kotlinx.coroutines.suspendCancellableCoroutine

internal actual suspend fun ComposeUiTest.awaitGalleryUiCondition(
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
            "Timed out after $timeoutMillis ms waiting for gallery UI condition"
        }
        awaitRealDelayMs(WASM_POLL_INTERVAL_MS)
    }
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
