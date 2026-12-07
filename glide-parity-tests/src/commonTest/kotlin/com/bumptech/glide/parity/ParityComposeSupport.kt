@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.parity

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction

internal expect fun SemanticsNodeInteraction.captureParityNodeToImage(): ImageBitmap

internal expect suspend fun ComposeUiTest.awaitParityCondition(
    timeoutMillis: Long = DEFAULT_PARITY_UI_TIMEOUT_MS,
    condition: () -> Boolean,
)

private const val DEFAULT_PARITY_UI_TIMEOUT_MS = 20_000L
