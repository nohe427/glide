@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.compose.test

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.load.engine.cache.NoOpDiskCache
import com.bumptech.glide.core.withAppleDefaults

internal actual fun isBrowserOrNativePixelEnvironmentAvailable(): Boolean = true

internal actual fun SemanticsNodeInteraction.captureNodeToImage(): ImageBitmap = captureToImage()

internal actual fun createRealPlatformGlideCore(): GlideCore =
    GlideCore.Builder()
        .withAppleDefaults(registerMemoryWarningObserver = false)
        .diskCache(NoOpDiskCache())
        .build()

internal actual suspend fun ComposeUiTest.awaitUiCondition(
    timeoutMillis: Long,
    condition: () -> Boolean,
) {
    waitUntil(timeoutMillis = timeoutMillis, condition = condition)
}
