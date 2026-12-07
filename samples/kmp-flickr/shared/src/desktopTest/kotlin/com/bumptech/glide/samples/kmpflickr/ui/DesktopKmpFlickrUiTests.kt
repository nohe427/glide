@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.samples.kmpflickr.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import com.bumptech.glide.samples.kmpflickr.DesktopFlickrPlatformContext
import com.bumptech.glide.samples.kmpflickr.FlickrPlatformContext
import com.bumptech.glide.samples.kmpflickr.KmpFlickrApp
import com.bumptech.glide.samples.kmpflickr.api.FlickrFixtures
import java.nio.file.Files
import kotlin.test.Test
import okio.Path.Companion.toOkioPath

private fun createTempDesktopContext(prefix: String): FlickrPlatformContext {
    val tempDir = Files.createTempDirectory(prefix).toFile()
    return DesktopFlickrPlatformContext(cacheDirectory = tempDir.toOkioPath())
}

private fun cleanupTempDesktopContext(context: FlickrPlatformContext) {
    (context as? DesktopFlickrPlatformContext)?.cacheDirectory?.toFile()?.deleteRecursively()
}

/**
 * Executes [KmpFlickrBrowseAndSearchUiTestBase] on Desktop JVM under headless Skiko software
 * rendering (`-Djava.awt.headless=true`).
 */
class DesktopKmpFlickrBrowseAndSearchUiTest : KmpFlickrBrowseAndSearchUiTestBase() {
    override fun createPlatformContext(): FlickrPlatformContext =
        createTempDesktopContext("kmp-flickr-ui-browse-desktop-")

    override fun cleanupPlatformContext(context: FlickrPlatformContext) =
        cleanupTempDesktopContext(context)
}

/**
 * Executes [KmpFlickrProgressiveAndFullscreenUiTestBase] and default zero-arg `KmpFlickrApp()` host
 * integration on Desktop JVM under headless Skiko software rendering (`-Djava.awt.headless=true`).
 */
class DesktopKmpFlickrProgressiveAndFullscreenUiTest :
    KmpFlickrProgressiveAndFullscreenUiTestBase() {
    override fun createPlatformContext(): FlickrPlatformContext =
        createTempDesktopContext("kmp-flickr-ui-fullscreen-desktop-")

    override fun cleanupPlatformContext(context: FlickrPlatformContext) =
        cleanupTempDesktopContext(context)

    @Test
    fun defaultOfflineAppWithOwnedClientRendersPrimaryCatalogOnDesktop() = runComposeUiTest {
        setContent { KmpFlickrApp(isOfflineByDefault = true) }

        onNodeWithTag(KmpFlickrTestTags.ROOT).assertIsDisplayed()
        onNodeWithTag(KmpFlickrTestTags.TITLE).assertTextContains("Glide Flickr Demo")
        awaitTagPresent(KmpFlickrTestTags.photoItem(FlickrFixtures.PRIMARY_AIRPLANE_PHOTO_ID))
    }
}
