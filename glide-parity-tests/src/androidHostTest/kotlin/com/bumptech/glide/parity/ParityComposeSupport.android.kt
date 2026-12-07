@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.parity

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage

internal actual fun SemanticsNodeInteraction.captureParityNodeToImage(): ImageBitmap =
    captureToImage()

internal actual suspend fun ComposeUiTest.awaitParityCondition(
    timeoutMillis: Long,
    condition: () -> Boolean,
) {
    waitUntil(timeoutMillis = timeoutMillis, condition = condition)
}
