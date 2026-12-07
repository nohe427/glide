@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.samples.kmpflickr.ui

import android.content.Context
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.samples.kmpflickr.AndroidFlickrPlatformContext
import com.bumptech.glide.samples.kmpflickr.FlickrPlatformContext
import com.bumptech.glide.samples.kmpflickr.KmpFlickrApp
import com.bumptech.glide.samples.kmpflickr.api.FlickrFixtures
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private val androidUiCacheCounter = AtomicInteger(0)

private fun createAndroidUiTestContext(prefix: String): FlickrPlatformContext {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val cacheId = androidUiCacheCounter.incrementAndGet()
    return AndroidFlickrPlatformContext(
        context = context,
        diskCacheDirectoryName = "${prefix}_$cacheId",
    )
}

/**
 * Executes [KmpFlickrBrowseAndSearchUiTestBase] under Robolectric SDK 34 with native bitmap
 * graphics.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidKmpFlickrBrowseAndSearchUiTest : KmpFlickrBrowseAndSearchUiTestBase() {
    override fun createPlatformContext(): FlickrPlatformContext =
        createAndroidUiTestContext("kmp_flickr_ui_browse_android")
}

/**
 * Executes [KmpFlickrProgressiveAndFullscreenUiTestBase] and default zero-arg `KmpFlickrApp()` host
 * integration under Robolectric SDK 34.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidKmpFlickrProgressiveAndFullscreenUiTest :
    KmpFlickrProgressiveAndFullscreenUiTestBase() {
    override fun createPlatformContext(): FlickrPlatformContext =
        createAndroidUiTestContext("kmp_flickr_ui_fullscreen_android")

    @Test
    fun defaultOfflineAppWithOwnedClientRendersPrimaryCatalogOnAndroid() = runComposeUiTest {
        setContent { KmpFlickrApp(isOfflineByDefault = true) }

        onNodeWithTag(KmpFlickrTestTags.ROOT).assertIsDisplayed()
        onNodeWithTag(KmpFlickrTestTags.TITLE).assertTextContains("Glide Flickr Demo")
        awaitTagPresent(KmpFlickrTestTags.photoItem(FlickrFixtures.PRIMARY_AIRPLANE_PHOTO_ID))
    }
}
