package com.bumptech.glide.samples.kmpflickr

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertNotNull
import okio.Path.Companion.toOkioPath

/**
 * Desktop JVM implementation of [FlickrSampleClientTestBase] validating [FlickrSampleClient],
 * [DesktopFlickrPlatformContext], and CIO engine creation.
 */
class DesktopFlickrSampleClientTest : FlickrSampleClientTestBase() {
    override fun createPlatformContext(): FlickrPlatformContext {
        val tempDir = Files.createTempDirectory("kmp-flickr-client-desktop-").toFile()
        return DesktopFlickrPlatformContext(cacheDirectory = tempDir.toOkioPath())
    }

    override fun cleanupPlatformContext(context: FlickrPlatformContext) {
        (context as? DesktopFlickrPlatformContext)?.cacheDirectory?.toFile()?.deleteRecursively()
    }

    @Test
    fun createPlatformHttpClientEngineCreatesCloseableEngineOnDesktop() {
        val engine = createPlatformHttpClientEngine()
        assertNotNull(engine)
        engine.close()
    }
}
