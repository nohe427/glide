@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.samples.kmpsvg

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import com.bumptech.glide.core.JvmPlatformImage
import com.bumptech.glide.core.PlatformImage
import java.nio.file.Files
import okio.Path.Companion.toOkioPath

private const val ALPHA_SHIFT = 24
private const val ALPHA_MASK = 0xFF

internal actual fun createTempPlatformContext(): SvgPlatformContext {
    val tempDir = Files.createTempDirectory("kmp-svg-desktop-test-").toFile()
    return DesktopSvgPlatformContext(cacheDirectory = tempDir.toOkioPath())
}

internal actual fun cleanupPlatformContext(context: SvgPlatformContext) {
    (context as? DesktopSvgPlatformContext)?.cacheDirectory?.toFile()?.deleteRecursively()
}

internal actual fun countNonTransparentPixels(image: PlatformImage): Int {
    val jvmImage =
        requireNotNull(image as? JvmPlatformImage) {
            "Expected JvmPlatformImage on Desktop JVM, got $image"
        }
    val buffered = jvmImage.toBufferedImage()
    var count = 0
    for (y in 0 until buffered.height) {
        for (x in 0 until buffered.width) {
            val alpha = (buffered.getRGB(x, y) ushr ALPHA_SHIFT) and ALPHA_MASK
            if (alpha != 0) {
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
