package com.bumptech.glide.samples.kmpflickr

import com.bumptech.glide.samples.kmpflickr.api.FlickrApi
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import okio.Path.Companion.toOkioPath

/** Executes [HttpsPolicyHttpClientEngineTest] on Desktop JVM. */
class DesktopHttpsPolicyHttpClientEngineTest : HttpsPolicyHttpClientEngineTest() {
    override fun createPlatformContext(): FlickrPlatformContext {
        val tempDir = Files.createTempDirectory("kmp-flickr-https-desktop-").toFile()
        return DesktopFlickrPlatformContext(cacheDirectory = tempDir.toOkioPath())
    }

    override fun cleanupPlatformContext(context: FlickrPlatformContext) {
        (context as? DesktopFlickrPlatformContext)?.cacheDirectory?.toFile()?.deleteRecursively()
    }
}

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

    @Test
    fun modeIsolationSeparatesDesktopDiskCacheDirectories() {
        val tempDir = Files.createTempDirectory("kmp-flickr-mode-iso-").toFile()
        try {
            val baseContext = DesktopFlickrPlatformContext(cacheDirectory = tempDir.toOkioPath())
            val offlineContext =
                assertIs<DesktopFlickrPlatformContext>(
                    baseContext.isolatedForMode(isOfflineMode = true)
                )
            val liveContext =
                assertIs<DesktopFlickrPlatformContext>(
                    baseContext.isolatedForMode(isOfflineMode = false)
                )
            assertNotEquals(offlineContext.cacheDirectory, liveContext.cacheDirectory)
            assertEquals(
                offlineContext.cacheDirectory,
                assertIs<DesktopFlickrPlatformContext>(offlineContext.isolatedForMode(true))
                    .cacheDirectory,
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun flickrApiReadsSystemPropertyOnResetAndClearsOverride() {
        try {
            System.setProperty("flickr.api.key", "  desktop-prop-key  ")
            FlickrApi.resetApiKeyForTest()
            assertEquals("desktop-prop-key", FlickrApi.getApiKey())
        } finally {
            System.clearProperty("flickr.api.key")
            FlickrApi.resetApiKeyForTest()
        }
    }
}
