@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.parity

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal actual fun SemanticsNodeInteraction.captureParityNodeToImage(): ImageBitmap =
    captureToImage()

internal actual suspend fun ComposeUiTest.awaitParityCondition(
    timeoutMillis: Long,
    condition: () -> Boolean,
) {
    waitUntil(timeoutMillis = timeoutMillis, condition = condition)
}

internal actual suspend fun ComposeUiTest.awaitParityConditionWithManualClock(
    timeoutMillis: Long,
    condition: () -> Boolean,
) {
    val startMark = TimeSource.Monotonic.markNow()
    while (!condition()) {
        mainClock.advanceTimeByFrame()
        waitForIdle()
        if (condition()) {
            return
        }
        check(startMark.elapsedNow().inWholeMilliseconds < timeoutMillis) {
            "Timed out after $timeoutMillis ms waiting for parity UI condition"
        }
        withContext(Dispatchers.Default) { delay(MANUAL_CLOCK_POLL_MS.milliseconds) }
    }
}

internal actual suspend fun ComposeUiTest.advanceParityGifAnimation(stepMillis: Long) {
    mainClock.advanceTimeBy(stepMillis)
    waitForIdle()
}

private const val MANUAL_CLOCK_POLL_MS = 10L
