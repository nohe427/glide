@file:OptIn(ExperimentalTestApi::class, ExperimentalWasmJsInterop::class)

package com.bumptech.glide.compose.resources

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.withWasmDefaults
import kotlin.coroutines.resume
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js
import kotlinx.coroutines.suspendCancellableCoroutine

internal actual fun installSyncTestEnvironment(): Any? {
    jsEnsureTestWindowAndDocument()
    jsEnsureTestCacheAndBitmapMocks()
    jsEnsureNodeDomParser()
    return null
}

internal actual fun teardownSyncTestEnvironment(token: Any?) = Unit

internal actual suspend fun <T> withTestComposeResourcesEnvironment(block: suspend () -> T): T {
    jsEnsureTestWindowAndDocument()
    jsEnsureTestCacheAndBitmapMocks()
    jsEnsureNodeDomParser()
    awaitJsSetupPromise(jsEnsureNodeFetchMock())
    return block()
}

internal actual fun createPlatformTestGlideCore(
    customize: GlideCore.Builder.() -> Unit
): GlideCore =
    GlideCore.builder().withWasmDefaults().installComposeResources().apply(customize).build()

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

private fun jsEpochNowMs(): Double = js("Date.now()")

private fun jsScheduleRealTimeout(ms: Int, action: () -> Unit): Unit =
    js("{ globalThis.setTimeout(action, ms); }")

private const val WASM_POLL_INTERVAL_MS = 10
