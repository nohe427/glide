@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.samples.kmpsvg

import android.content.Context
import android.graphics.Color
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.PlatformImage
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

private val androidTestCacheCounter = AtomicInteger(0)

internal actual fun createTempPlatformContext(): SvgPlatformContext {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val cacheId = androidTestCacheCounter.incrementAndGet()
    return AndroidSvgPlatformContext(
        context = context,
        diskCacheDirectoryName = "kmp_svg_android_test_$cacheId",
    )
}

internal actual fun cleanupPlatformContext(context: SvgPlatformContext) {
    val androidContext = context as? AndroidSvgPlatformContext ?: return
    val baseContext = androidContext.context.applicationContext ?: androidContext.context
    File(baseContext.cacheDir, androidContext.diskCacheDirectoryName).deleteRecursively()
}

internal actual fun countNonTransparentPixels(image: PlatformImage): Int {
    val bitmapImage =
        requireNotNull(image as? AndroidPlatformImage.BitmapImage) {
            "Expected AndroidPlatformImage.BitmapImage on Android, got $image"
        }
    val bitmap = bitmapImage.bitmap
    var count = 0
    for (y in 0 until bitmap.height) {
        for (x in 0 until bitmap.width) {
            if (Color.alpha(bitmap.getPixel(x, y)) != 0) {
                count++
            }
        }
    }
    return count
}

internal actual suspend fun ComposeUiTest.awaitSvgUiCondition(
    timeoutMillis: Long,
    condition: () -> Boolean,
) {
    waitUntil(timeoutMillis = timeoutMillis, condition = condition)
}
