@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.samples.kmpgiphy

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import com.bumptech.glide.compose.AnimatedImagePainter
import com.bumptech.glide.samples.kmpgiphy.data.GiphyApi
import com.bumptech.glide.samples.kmpgiphy.data.GiphyImage
import com.bumptech.glide.samples.kmpgiphy.data.GiphyPlatformContext
import com.bumptech.glide.samples.kmpgiphy.data.GiphyRequestTracker
import com.bumptech.glide.samples.kmpgiphy.data.GiphyResult
import com.bumptech.glide.samples.kmpgiphy.data.GiphyUrlSet
import io.ktor.client.HttpClient
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Shared Compose Multiplatform UI regression suite verifying `FullscreenGifPlayer` falls back from
 * empty `original.url` to `fixedWidth.url`, then `fixedHeight.url`, and fails cleanly when all URLs
 * are empty.
 */
abstract class KmpGiphyFullscreenFallbackUiTest {
    protected abstract fun createPlatformContext(): GiphyPlatformContext

    protected open fun cleanupPlatformContext(context: GiphyPlatformContext) = Unit

    @Test
    fun fullscreenFallsBackToFixedWidthWhenOriginalUrlIsEmpty() = runComposeUiTest {
        val template = firstValidGiphyItem(GiphyApi.defaultTrendingCatalog())
        val tracker = GiphyRequestTracker()
        val fwFallbackItem =
            GiphyResult(
                id = "fallback-fw",
                title = "Fallback FixedWidth",
                tags = template.tags,
                images = template.images.copy(original = GiphyImage("", 0, 0)),
            )
        val client = createRouteGifClient { url ->
            val bytes =
                when (url) {
                    fwFallbackItem.images.fixedWidth.url ->
                        giphyPayloadBytesForUrl(fwFallbackItem.images.fixedWidth.url)
                    fwFallbackItem.images.fixedHeight.url ->
                        giphyPayloadBytesForUrl(fwFallbackItem.images.fixedHeight.url)
                    else -> null
                }
            tracker.record(url, succeeded = bytes != null)
            bytes
        }
        val harness = createHarness(client)
        var observedPainter: AnimatedImagePainter? = null
        try {
            setFullscreenContent(harness, fwFallbackItem) { observedPainter = it }
            awaitGiphyUiCondition(timeoutMillis = GIPHY_WAIT_TIMEOUT_MS) {
                observedPainter != null &&
                    nodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS).isNotEmpty()
            }
            assertFullscreenSuccessViewsDisplayed()
            assertTrue(fwFallbackItem.images.fixedWidth.url in tracker.requestedUrls)
        } finally {
            harness.shutdown()
        }
    }

    @Test
    fun fullscreenFallsBackToFixedHeightWhenOriginalAndFixedWidthAreEmpty() = runComposeUiTest {
        val template = firstValidGiphyItem(GiphyApi.defaultTrendingCatalog())
        val tracker = GiphyRequestTracker()
        val fhFallbackItem =
            GiphyResult(
                id = "fallback-fh",
                title = "Fallback FixedHeight",
                tags = template.tags,
                images =
                    template.images.copy(
                        original = GiphyImage("", 0, 0),
                        fixedWidth = GiphyImage("", 0, 0),
                    ),
            )
        val client = createRouteGifClient { url ->
            val bytes =
                if (url == fhFallbackItem.images.fixedHeight.url) {
                    giphyPayloadBytesForUrl(fhFallbackItem.images.fixedHeight.url)
                } else {
                    null
                }
            tracker.record(url, succeeded = bytes != null)
            bytes
        }
        val harness = createHarness(client)
        var observedPainter: AnimatedImagePainter? = null
        try {
            setFullscreenContent(harness, fhFallbackItem) { observedPainter = it }
            awaitGiphyUiCondition(timeoutMillis = GIPHY_WAIT_TIMEOUT_MS) {
                observedPainter != null &&
                    nodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS).isNotEmpty()
            }
            assertFullscreenSuccessViewsDisplayed()
            assertTrue(tracker.requestedUrls.isNotEmpty())
            assertTrue(tracker.requestedUrls.all { it == fhFallbackItem.images.fixedHeight.url })
        } finally {
            harness.shutdown()
        }
    }

    @Test
    fun fullscreenShowsFailureWithoutRequestsWhenAllUrlsAreEmpty() = runComposeUiTest {
        val template = firstValidGiphyItem(GiphyApi.defaultTrendingCatalog())
        val tracker = GiphyRequestTracker()
        val allEmptyItem =
            GiphyResult(
                id = "all-empty",
                title = "All Empty",
                tags = template.tags,
                images =
                    GiphyUrlSet(
                        original = GiphyImage("", 0, 0),
                        fixedWidth = GiphyImage("", 0, 0),
                        fixedHeight = GiphyImage("", 0, 0),
                    ),
            )
        val client = createRouteGifClient { url ->
            tracker.record(url, succeeded = false)
            null
        }
        val harness = createHarness(client)
        try {
            setFullscreenContent(harness, allEmptyItem) {}
            awaitGiphyUiCondition(timeoutMillis = GIPHY_WAIT_TIMEOUT_MS) {
                nodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_FAILURE).isNotEmpty()
            }
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_FAILURE).assertIsDisplayed()
            assertTrue(tracker.requestedUrls.isEmpty())
        } finally {
            harness.shutdown()
        }
    }

    private fun createHarness(httpClient: HttpClient): GiphyTestHarness =
        createGiphyTestHarness(
            createContext = ::createPlatformContext,
            cleanupContext = ::cleanupPlatformContext,
            httpClient = httpClient,
        )
}
