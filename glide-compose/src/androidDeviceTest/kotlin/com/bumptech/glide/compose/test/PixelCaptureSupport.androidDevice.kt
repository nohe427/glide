@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.compose.test

import android.content.Context
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.load.engine.cache.NoOpDiskCache
import com.bumptech.glide.core.withAndroidDefaults

internal actual fun isBrowserOrNativePixelEnvironmentAvailable(): Boolean = true

internal actual fun SemanticsNodeInteraction.captureNodeToImage(): ImageBitmap = captureToImage()

internal actual fun createRealPlatformGlideCore(): GlideCore {
    val context = ApplicationProvider.getApplicationContext<Context>()
    return GlideCore.Builder()
        .withAndroidDefaults(
            context = context,
            diskCacheDirectoryName = "pixel_test_cache_${System.nanoTime()}",
            registerMemoryPressureBridge = false,
        )
        .diskCache(NoOpDiskCache())
        .build()
}

internal actual suspend fun ComposeUiTest.awaitUiCondition(
    timeoutMillis: Long,
    condition: () -> Boolean,
) {
    waitUntil(timeoutMillis = timeoutMillis, condition = condition)
}
