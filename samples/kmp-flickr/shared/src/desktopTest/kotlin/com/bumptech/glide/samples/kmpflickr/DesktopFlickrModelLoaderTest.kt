package com.bumptech.glide.samples.kmpflickr

import com.bumptech.glide.core.JvmPlatformImage
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.samples.kmpflickr.api.FlickrPipelineIntegrationTestBase
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertIs
import okio.Path.Companion.toOkioPath

/**
 * Desktop JVM implementation of [FlickrPipelineIntegrationTestBase] validating decoded
 * [JvmPlatformImage] dimensions and tier marker pixels for `s` vs `b` fixtures.
 */
class DesktopFlickrModelLoaderTest : FlickrPipelineIntegrationTestBase() {
    override fun createPlatformContext(): FlickrPlatformContext {
        val tempDir = Files.createTempDirectory("kmp-flickr-loader-desktop-").toFile()
        return DesktopFlickrPlatformContext(cacheDirectory = tempDir.toOkioPath())
    }

    override fun cleanupPlatformContext(context: FlickrPlatformContext) {
        (context as? DesktopFlickrPlatformContext)?.cacheDirectory?.toFile()?.deleteRecursively()
    }

    override fun assertDecodedImage(
        image: PlatformImage,
        expectedWidth: Int,
        expectedHeight: Int,
        expectedMarkerArgb: Int,
    ) {
        val jvmImage = assertIs<JvmPlatformImage>(image)
        assertEquals(expectedWidth, jvmImage.width)
        assertEquals(expectedHeight, jvmImage.height)
        assertEquals(expectedMarkerArgb, jvmImage.image.getRGB(0, 0))
    }
}
