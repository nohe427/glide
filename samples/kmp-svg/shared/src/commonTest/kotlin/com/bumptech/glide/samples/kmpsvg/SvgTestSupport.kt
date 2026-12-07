@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.samples.kmpsvg

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import com.bumptech.glide.core.PlatformImage

internal const val DEFAULT_SVG_UI_TIMEOUT_MS: Long = 10_000L

internal expect fun createTempPlatformContext(): SvgPlatformContext

internal expect fun cleanupPlatformContext(context: SvgPlatformContext)

internal expect fun countNonTransparentPixels(image: PlatformImage): Int

internal expect suspend fun ComposeUiTest.awaitSvgUiCondition(
    timeoutMillis: Long = DEFAULT_SVG_UI_TIMEOUT_MS,
    condition: () -> Boolean,
)
