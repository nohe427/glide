@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.samples.kmpflickr.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.bumptech.glide.samples.kmpflickr.KmpFlickrApp
import com.bumptech.glide.samples.kmpflickr.api.FlickrFixtures
import com.bumptech.glide.samples.kmpflickr.api.FlickrPhotoFixture
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Shared Compose UI contract tests verifying search filtering, Grid <-> List tab toggling, and
 * `rememberGlideLazyGridPreloader` / `rememberGlideLazyListPreloader` memory cache preloading.
 */
abstract class KmpFlickrBrowseAndSearchUiTestBase : FlickrUiTestDriver {
    @Test
    fun defaultLaunchLoadsAirplaneCatalogAndSwitchesSmallMediumAndListTabs() = runComposeUiTest {
        val scenario = createOfflineUiScenario(driver = this@KmpFlickrBrowseAndSearchUiTestBase)
        try {
            setContent { KmpFlickrApp(client = scenario.client) }

            onNodeWithTag(KmpFlickrTestTags.ROOT).assertIsDisplayed()
            onNodeWithTag(KmpFlickrTestTags.TITLE).assertTextContains("Glide Flickr Demo")
            awaitTagPresent(KmpFlickrTestTags.photoItem(FlickrFixtures.PRIMARY_AIRPLANE_PHOTO_ID))

            onNodeWithTag(KmpFlickrTestTags.TAB_SMALL).assertIsSelected()
            onNodeWithTag(KmpFlickrTestTags.GRID).assertIsDisplayed()
            assertFalse(hasNodeWithTag(KmpFlickrTestTags.photoItem(SUNSET_ONLY_PHOTO_ID)))

            onNodeWithTag(KmpFlickrTestTags.TAB_MEDIUM).performClick()
            onNodeWithTag(KmpFlickrTestTags.TAB_MEDIUM).assertIsSelected()
            onNodeWithTag(KmpFlickrTestTags.GRID).assertIsDisplayed()
            awaitTagPresent(KmpFlickrTestTags.photoItem(FlickrFixtures.PRIMARY_AIRPLANE_PHOTO_ID))

            onNodeWithTag(KmpFlickrTestTags.TAB_LIST).performClick()
            onNodeWithTag(KmpFlickrTestTags.TAB_LIST).assertIsSelected()
            onNodeWithTag(KmpFlickrTestTags.LIST).assertIsDisplayed()
            assertFalse(hasNodeWithTag(KmpFlickrTestTags.GRID))
            onNodeWithText("Airplane Over Pacific Coast").assertIsDisplayed()

            onNodeWithTag(KmpFlickrTestTags.TAB_SMALL).performClick()
            onNodeWithTag(KmpFlickrTestTags.TAB_SMALL).assertIsSelected()
            onNodeWithTag(KmpFlickrTestTags.GRID).assertIsDisplayed()
            assertFalse(hasNodeWithTag(KmpFlickrTestTags.LIST))
        } finally {
            scenario.dispose()
        }
    }

    @Test
    fun searchFiltersBySunsetRecentEmptyAndApiErrorWithRetry() = runComposeUiTest {
        val scenario = createOfflineUiScenario(driver = this@KmpFlickrBrowseAndSearchUiTestBase)
        try {
            setContent { KmpFlickrApp(client = scenario.client) }
            awaitTagPresent(KmpFlickrTestTags.photoItem(FlickrFixtures.PRIMARY_AIRPLANE_PHOTO_ID))

            // Search "sunset": sunset-only item appears, airplane-only item disappears.
            onNodeWithTag(KmpFlickrTestTags.SEARCH_FIELD).performTextInput("sunset")
            onNodeWithTag(KmpFlickrTestTags.SEARCH_BUTTON).performClick()
            awaitTagPresent(KmpFlickrTestTags.photoItem(SUNSET_ONLY_PHOTO_ID))
            assertFalse(
                hasNodeWithTag(
                    KmpFlickrTestTags.photoItem(FlickrFixtures.PRIMARY_AIRPLANE_PHOTO_ID)
                )
            )

            // Tap Recent: returns all 24 catalog entries including primary airplane photo.
            onNodeWithTag(KmpFlickrTestTags.RECENT_BUTTON).performClick()
            awaitTagPresent(KmpFlickrTestTags.photoItem(FlickrFixtures.PRIMARY_AIRPLANE_PHOTO_ID))

            // Empty search submit clears list and shows empty-query prompt.
            onNodeWithTag(KmpFlickrTestTags.SEARCH_BUTTON).performClick()
            awaitTagPresent(KmpFlickrTestTags.EMPTY_STATE)
            onNodeWithTag(KmpFlickrTestTags.EMPTY_STATE)
                .assertTextContains("Enter a search term", substring = true)

            // Submitting "api-error" shows error banner and Retry button re-executes query.
            onNodeWithTag(KmpFlickrTestTags.SEARCH_FIELD)
                .performTextInput(FlickrFixtures.SIMULATED_API_ERROR_QUERY)
            onNodeWithTag(KmpFlickrTestTags.SEARCH_FIELD).performImeAction()
            awaitTagPresent(KmpFlickrTestTags.ERROR_BANNER)
            onNodeWithTag(KmpFlickrTestTags.ERROR_BANNER)
                .assertTextContains("Search for \"api-error\" failed", substring = true)
            val failedCountBeforeRetry = scenario.tracker.failedRequests
            onNodeWithTag(KmpFlickrTestTags.RETRY_BUTTON).performClick()
            waitUntil(timeoutMillis = DEFAULT_UI_WAIT_TIMEOUT_MS) {
                scenario.tracker.failedRequests > failedCountBeforeRetry
            }
        } finally {
            scenario.dispose()
        }
    }

    @Test
    fun scrollingGridAndListEnqueuesPreloadWindowIntoMemoryCache() = runComposeUiTest {
        val largeCatalog = buildLargeAirplaneCatalog(PRELOAD_CATALOG_SIZE)
        val scenario =
            createOfflineUiScenario(
                driver = this@KmpFlickrBrowseAndSearchUiTestBase,
                catalog = largeCatalog,
            )
        try {
            setContent {
                Box(
                    modifier =
                        Modifier.size(width = VIEWPORT_WIDTH_DP.dp, height = VIEWPORT_HEIGHT_DP.dp)
                ) {
                    KmpFlickrApp(client = scenario.client)
                }
            }
            verifyGridPreloaderEnqueuesAheadItems(scenario, largeCatalog)
            verifyListPreloaderEnqueuesAheadItems(scenario, largeCatalog)
        } finally {
            scenario.dispose()
        }
    }

    private fun ComposeUiTest.verifyGridPreloaderEnqueuesAheadItems(
        scenario: FlickrUiScenario,
        catalog: List<FlickrPhotoFixture>,
    ) {
        awaitTagPresent(KmpFlickrTestTags.photoItem(catalog.first().photo.id))
        onNodeWithTag(KmpFlickrTestTags.TAB_MEDIUM).performClick()
        waitUntil(timeoutMillis = DEFAULT_UI_WAIT_TIMEOUT_MS) { scenario.tracker.imageRequests > 0 }
        val requestsBeforeScroll = scenario.tracker.totalRequests
        onNodeWithTag(KmpFlickrTestTags.GRID).performScrollToIndex(GRID_SCROLL_INDEX)
        waitForIdle()

        val aheadIds =
            catalog.drop(GRID_SCROLL_INDEX + GRID_AHEAD_OFFSET).take(AHEAD_CHECK_COUNT).map {
                it.photo.id
            }
        waitUntil(timeoutMillis = DEFAULT_UI_WAIT_TIMEOUT_MS) {
            scenario.tracker.totalRequests > requestsBeforeScroll &&
                aheadIds.any { id ->
                    scenario.tracker.requestedUrls.any { url -> url.contains(id) }
                } &&
                scenario.client.requestManager.glideCore.memoryCache.currentSize > 0L
        }
        assertTrue(
            aheadIds.any { id -> scenario.tracker.requestedUrls.any { url -> url.contains(id) } },
            "Expected Medium grid preloader to request ahead items from $aheadIds",
        )
        assertTrue(scenario.client.requestManager.glideCore.memoryCache.currentSize > 0L)
    }

    private fun ComposeUiTest.verifyListPreloaderEnqueuesAheadItems(
        scenario: FlickrUiScenario,
        catalog: List<FlickrPhotoFixture>,
    ) {
        onNodeWithTag(KmpFlickrTestTags.TAB_LIST).performClick()
        awaitTagPresent(KmpFlickrTestTags.LIST)
        waitForIdle()
        val requestsBeforeScroll = scenario.tracker.totalRequests

        onNodeWithTag(KmpFlickrTestTags.LIST).performScrollToIndex(LIST_SCROLL_INDEX)
        waitForIdle()

        val aheadIds =
            catalog.drop(LIST_SCROLL_INDEX + LIST_AHEAD_OFFSET).take(AHEAD_CHECK_COUNT).map {
                it.photo.id
            }
        waitUntil(timeoutMillis = DEFAULT_UI_WAIT_TIMEOUT_MS) {
            scenario.tracker.totalRequests > requestsBeforeScroll &&
                aheadIds.any { id ->
                    scenario.tracker.requestedUrls.any { url -> url.contains(id) }
                } &&
                scenario.client.requestManager.glideCore.memoryCache.currentSize > 0L
        }
        assertTrue(
            aheadIds.any { id -> scenario.tracker.requestedUrls.any { url -> url.contains(id) } },
            "Expected List preloader to request ahead items from $aheadIds",
        )
        assertTrue(scenario.client.requestManager.glideCore.memoryCache.currentSize > 0L)
    }

    @Test
    fun inspectionModeRendersPreviewCatalogWithoutInitializingNetworkRequests() = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalInspectionMode provides true) { KmpFlickrApp() }
        }

        onNodeWithTag(KmpFlickrTestTags.ROOT).assertIsDisplayed()
        onNodeWithTag(KmpFlickrTestTags.TITLE).assertTextContains("Glide Flickr Demo")
        awaitTagPresent(KmpFlickrTestTags.photoItem(FlickrFixtures.PRIMARY_AIRPLANE_PHOTO_ID))
    }

    private companion object {
        private const val SUNSET_ONLY_PHOTO_ID = "5002001"
        private const val PRELOAD_CATALOG_SIZE = 48
        private const val VIEWPORT_WIDTH_DP = 360
        private const val VIEWPORT_HEIGHT_DP = 460
        private const val GRID_SCROLL_INDEX = 20
        private const val GRID_AHEAD_OFFSET = 7
        private const val LIST_SCROLL_INDEX = 10
        private const val LIST_AHEAD_OFFSET = 3
        private const val AHEAD_CHECK_COUNT = 5
    }
}
