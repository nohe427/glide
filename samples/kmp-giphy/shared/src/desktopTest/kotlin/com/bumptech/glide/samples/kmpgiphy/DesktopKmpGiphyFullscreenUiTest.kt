package com.bumptech.glide.samples.kmpgiphy

import com.bumptech.glide.samples.kmpgiphy.data.DesktopGiphyPlatformContext
import com.bumptech.glide.samples.kmpgiphy.data.GiphyPlatformContext
import java.nio.file.Files
import okio.Path.Companion.toOkioPath

/** Executes [KmpGiphyFullscreenUiTest] on Desktop JVM (headless Skiko). */
class DesktopKmpGiphyFullscreenUiTest : KmpGiphyFullscreenUiTest() {
    override fun createPlatformContext(): GiphyPlatformContext {
        val tempDir = Files.createTempDirectory("kmp-giphy-desktop-fullscreen-test-").toFile()
        return DesktopGiphyPlatformContext(cacheDirectory = tempDir.toOkioPath())
    }

    override fun cleanupPlatformContext(context: GiphyPlatformContext) {
        (context as? DesktopGiphyPlatformContext)?.cacheDirectory?.toFile()?.deleteRecursively()
    }
}
