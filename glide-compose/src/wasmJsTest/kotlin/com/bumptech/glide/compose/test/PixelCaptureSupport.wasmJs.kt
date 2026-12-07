@file:OptIn(ExperimentalTestApi::class, ExperimentalWasmJsInterop::class)

package com.bumptech.glide.compose.test

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.load.engine.cache.NoOpDiskCache
import com.bumptech.glide.core.withWasmDefaults
import kotlin.coroutines.resume
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js
import kotlinx.coroutines.suspendCancellableCoroutine

internal actual fun isBrowserOrNativePixelEnvironmentAvailable(): Boolean =
    jsHasBrowserCanvasAndImageBitmap()

internal actual fun SemanticsNodeInteraction.captureNodeToImage(): ImageBitmap = captureToImage()

internal actual fun createRealPlatformGlideCore(): GlideCore =
    GlideCore.Builder().withWasmDefaults().diskCache(NoOpDiskCache()).build()

internal actual suspend fun ComposeUiTest.awaitUiCondition(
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
            "Timed out after $timeoutMillis ms waiting for UI condition"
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

private fun jsHasBrowserCanvasAndImageBitmap(): Boolean =
    js(
        "typeof globalThis.window !== 'undefined' && " +
            "typeof globalThis.document !== 'undefined' && " +
            "typeof globalThis.document.createElement === 'function' && " +
            "typeof globalThis.createImageBitmap === 'function' && " +
            "typeof globalThis.Blob === 'function'"
    )

private fun jsEpochNowMs(): Double = js("Date.now()")

private fun jsScheduleRealTimeout(ms: Int, action: () -> Unit): Unit =
    js("{ globalThis.setTimeout(action, ms); }")

private const val WASM_POLL_INTERVAL_MS = 10
