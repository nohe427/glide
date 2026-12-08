@file:OptIn(ExperimentalTestApi::class, ExperimentalWasmJsInterop::class)

package com.bumptech.glide.samples.kmpgallery

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import kotlin.coroutines.resume
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlinx.coroutines.suspendCancellableCoroutine

internal const val BROWSER_UI_TIMEOUT_MS = 10_000L
private const val BROWSER_UI_POLL_MS = 16

internal suspend fun ComposeUiTest.verifyDetailSubcompositionNavigation(itemId: String) {
    onNodeWithTag(KmpGalleryTestTags.gridItem(itemId)).performClick()
    onNodeWithTag(KmpGalleryTestTags.DETAIL_SCREEN).assertIsDisplayed()
    onNodeWithTag(KmpGalleryTestTags.DETAIL_SUBCOMPOSITION).assertIsDisplayed()
    awaitPollingCondition(pollTick = { waitForIdle() }) {
        onAllNodesWithTag(KmpGalleryTestTags.DETAIL_STATE_SUCCESS)
            .fetchSemanticsNodes()
            .isNotEmpty()
    }
    onNodeWithTag(KmpGalleryTestTags.DETAIL_STATE_SUCCESS).assertIsDisplayed()
    onNodeWithTag(KmpGalleryTestTags.DETAIL_BACK_BUTTON).performClick()
    onNodeWithTag(KmpGalleryTestTags.GRID).assertIsDisplayed()
}

internal suspend fun awaitPollingCondition(
    timeoutMillis: Long = BROWSER_UI_TIMEOUT_MS,
    pollTick: (suspend () -> Unit)? = null,
    condition: () -> Boolean,
) {
    val startMs = jsEpochNowMs()
    while (!condition()) {
        pollTick?.invoke()
        if (condition()) {
            return
        }
        val elapsed = jsEpochNowMs() - startMs
        check(elapsed < timeoutMillis) {
            "Timed out after $timeoutMillis ms waiting for browser condition"
        }
        awaitBrowserDelayMs(BROWSER_UI_POLL_MS)
    }
}

internal suspend fun awaitBrowserDelayMs(ms: Int) {
    suspendCancellableCoroutine { continuation ->
        jsScheduleTimeout(ms) {
            if (continuation.isActive) {
                continuation.resume(Unit)
            }
        }
    }
}

internal fun jsEpochNowMs(): Double = js("Date.now()")

private fun jsScheduleTimeout(ms: Int, action: () -> Unit): Unit =
    js("{ globalThis.setTimeout(action, ms); }")

internal class BrowserErrorRecorder private constructor(private val state: JsAny) {
    fun assertZeroErrors() {
        val summary = jsErrorRecorderOp(state, restore = false)
        if (summary.isNotEmpty()) {
            throw AssertionError("Expected zero browser/WASM console errors:\n$summary")
        }
    }

    fun restore() {
        jsErrorRecorderOp(state, restore = true)
    }

    companion object {
        fun install(): BrowserErrorRecorder = BrowserErrorRecorder(jsInstallBrowserErrorRecorder())
    }
}

private fun jsInstallBrowserErrorRecorder(): JsAny =
    js(
        """(() => {
            const errors = [];
            const origConsoleError = console.error;
            const onError = (ev) => {
                const msg = ev && (ev.message || (ev.error && ev.error.message)) || String(ev);
                errors.push('window.error: ' + msg);
            };
            const onRejection = (ev) => {
                const reason = ev && ev.reason;
                const msg = reason && reason.message ? reason.message : String(reason);
                errors.push('unhandledrejection: ' + msg);
            };
            const knownDeprecation =
                'Accessing `memory` via `wasmExports` is deprecated';
            console.error = function(...args) {
                const msg = args.map((a) => String(a)).join(' ');
                if (!msg.includes(knownDeprecation)) {
                    errors.push('console.error: ' + msg);
                }
                return origConsoleError.apply(console, args);
            };
            window.addEventListener('error', onError);
            window.addEventListener('unhandledrejection', onRejection);
            return { errors, origConsoleError, onError, onRejection };
        })()"""
    )

private fun jsErrorRecorderOp(state: JsAny, restore: Boolean): String =
    js(
        """(() => {
        if (restore) {
            console.error = state.origConsoleError;
            window.removeEventListener('error', state.onError);
            window.removeEventListener('unhandledrejection', state.onRejection);
            return '';
        }
        return state.errors.length > 0 ? state.errors.join('\n') : '';
    })()"""
    )
