@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.samples.kmpflickr.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.bumptech.glide.samples.kmpflickr.FlickrPlatformContext
import com.bumptech.glide.samples.kmpflickr.FlickrSampleClient
import com.bumptech.glide.samples.kmpflickr.KmpFlickrApp
import com.bumptech.glide.samples.kmpflickr.KmpFlickrAppHost
import com.bumptech.glide.samples.kmpflickr.api.FlickrFixtures
import com.bumptech.glide.samples.kmpflickr.api.FlickrPhoto
import com.bumptech.glide.samples.kmpflickr.api.FlickrPhotoFixture
import com.bumptech.glide.samples.kmpflickr.api.FlickrRequestTracker
import com.bumptech.glide.samples.kmpflickr.api.createOfflineFlickrMockEngine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred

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

    @Test
    fun duplicatePhotoIdsInViewsAndSearchResultsDoNotCrashLazyKeys() = runComposeUiTest {
        val dupPrimary = FlickrFixtures.PRIMARY_PHOTO
        val dupSecondary = FlickrFixtures.defaultCatalog()[1].photo
        val duplicatePhotos =
            listOf(dupPrimary, dupPrimary.copy(title = "Duplicate Primary Title"), dupSecondary)
        var selectedTab by mutableStateOf(FlickrDisplayTab.SMALL)
        setContent {
            CompositionLocalProvider(LocalInspectionMode provides true) {
                when (selectedTab) {
                    FlickrDisplayTab.SMALL ->
                        SmallPhotoGrid(
                            photos = duplicatePhotos,
                            gridState = rememberLazyGridState(),
                            onPhotoClick = {},
                            onImageStateChanged = {},
                        )
                    FlickrDisplayTab.MEDIUM ->
                        MediumPhotoGrid(
                            photos = duplicatePhotos,
                            gridState = rememberLazyGridState(),
                            onPhotoClick = {},
                            onImageStateChanged = {},
                        )
                    FlickrDisplayTab.LIST ->
                        PhotoListView(
                            photos = duplicatePhotos,
                            listState = rememberLazyListState(),
                            onPhotoClick = {},
                            onImageStateChanged = {},
                        )
                }
            }
        }
        for (tab in FlickrDisplayTab.entries) {
            selectedTab = tab
            waitForIdle()
            assertEquals(
                1,
                onAllNodesWithTag(KmpFlickrTestTags.photoItem(dupPrimary.id))
                    .fetchSemanticsNodes()
                    .size,
            )
            onNodeWithTag(KmpFlickrTestTags.photoItem(dupSecondary.id)).assertIsDisplayed()
        }
    }

    @Test
    fun duplicateCatalogFromSearchServiceRendersWithoutCrashingAcrossTabs() = runComposeUiTest {
        val primary = FlickrFixtures.defaultCatalog().first()
        val secondary = FlickrFixtures.defaultCatalog()[1]
        val dupCatalog = listOf(primary, primary.copy(), secondary)
        val scenario =
            createOfflineUiScenario(
                driver = this@KmpFlickrBrowseAndSearchUiTestBase,
                catalog = dupCatalog,
            )
        try {
            setContent { KmpFlickrApp(client = scenario.client) }
            awaitTagPresent(KmpFlickrTestTags.photoItem(primary.photo.id))
            onNodeWithTag(KmpFlickrTestTags.photoItem(secondary.photo.id)).assertIsDisplayed()

            onNodeWithTag(KmpFlickrTestTags.TAB_MEDIUM).performClick()
            awaitTagPresent(KmpFlickrTestTags.photoItem(primary.photo.id))

            onNodeWithTag(KmpFlickrTestTags.TAB_LIST).performClick()
            awaitTagPresent(KmpFlickrTestTags.photoItem(primary.photo.id))
        } finally {
            scenario.dispose()
        }
    }

    @Test
    fun switchingClientClearsOldPhotosImmediatelyBeforeNewSearchCompletes() = runComposeUiTest {
        val catalogA = listOf(singleAirplaneFixture(id = "clienta-only-1", title = "Client A"))
        val catalogB = listOf(singleAirplaneFixture(id = "clientb-only-1", title = "Client B"))
        val searchGateB = CompletableDeferred<Unit>()
        val scenarioA =
            createOfflineUiScenario(
                driver = this@KmpFlickrBrowseAndSearchUiTestBase,
                catalog = catalogA,
            )
        val scenarioB =
            createOfflineUiScenario(
                driver = this@KmpFlickrBrowseAndSearchUiTestBase,
                catalog = catalogB,
                onBeforeResponse = { req ->
                    if (req.url.host == "api.flickr.com") {
                        searchGateB.await()
                    }
                },
            )
        var currentClient by mutableStateOf(scenarioA.client)
        try {
            setContent { KmpFlickrApp(client = currentClient, enableBackgroundPrefetch = true) }
            awaitTagPresent(KmpFlickrTestTags.photoItem("clienta-only-1"))
            waitUntil(timeoutMillis = DEFAULT_UI_WAIT_TIMEOUT_MS) {
                scenarioA.tracker.imageRequests > 0
            }

            currentClient = scenarioB.client
            waitForIdle()
            mainClock.advanceTimeBy(PREFETCH_SETTLE_DELAY_MS)
            waitForIdle()

            assertFalse(hasNodeWithTag(KmpFlickrTestTags.photoItem("clienta-only-1")))
            onNodeWithTag(KmpFlickrTestTags.LOADING_BANNER).assertIsDisplayed()
            assertEquals(0, scenarioB.tracker.imageRequests)

            searchGateB.complete(Unit)
            awaitTagPresent(KmpFlickrTestTags.photoItem("clientb-only-1"))
        } finally {
            searchGateB.complete(Unit)
            scenarioA.dispose()
            scenarioB.dispose()
        }
    }

    @Test
    open fun togglingOfflineAndLiveModesIsolatesCachesReusesClientsAndClearsOldPhotos() =
        runComposeUiTest {
            val liveGate = CompletableDeferred<Unit>()
            val offlineTracker = FlickrRequestTracker()
            val liveTracker = FlickrRequestTracker()
            val offlineEngine =
                createOfflineFlickrMockEngine(
                    catalog = listOf(singleAirplaneFixture("offline-only-1", "Offline Plane")),
                    tracker = offlineTracker,
                )
            val liveEngine =
                createOfflineFlickrMockEngine(
                    catalog = listOf(singleAirplaneFixture("live-only-1", "Live Plane")),
                    tracker = liveTracker,
                    onBeforeResponse = { req ->
                        if (req.url.host == "api.flickr.com") {
                            liveGate.await()
                        }
                    },
                )
            val factoryCalls = mutableListOf<Pair<FlickrPlatformContext, Boolean>>()
            try {
                setContent {
                    KmpFlickrAppHost(
                        isOfflineByDefault = true,
                        enableBackgroundPrefetch = true,
                        ownedClientFactory = { modeContext, isOfflineMode ->
                            factoryCalls.add(modeContext to isOfflineMode)
                            FlickrSampleClient.create(
                                platformContext = modeContext,
                                isOfflineMode = isOfflineMode,
                                httpClientEngine = if (isOfflineMode) offlineEngine else liveEngine,
                                tracker = if (isOfflineMode) offlineTracker else liveTracker,
                            )
                        },
                    )
                }

                awaitTagPresent(KmpFlickrTestTags.photoItem("offline-only-1"))
                assertEquals(1, factoryCalls.size)

                // Toggle Offline -> Live while Live search is gated.
                onNodeWithTag(KmpFlickrTestTags.OFFLINE_TOGGLE).performClick()
                waitForIdle()
                mainClock.advanceTimeBy(PREFETCH_SETTLE_DELAY_MS)
                waitForIdle()
                assertEquals(2, factoryCalls.size)
                assertFalse(hasNodeWithTag(KmpFlickrTestTags.photoItem("offline-only-1")))
                assertEquals(0, liveTracker.imageRequests)
                onNodeWithTag(KmpFlickrTestTags.LOADING_BANNER).assertIsDisplayed()

                liveGate.complete(Unit)
                awaitTagPresent(KmpFlickrTestTags.photoItem("live-only-1"))

                // Toggle Live -> Offline: must reuse existing offline client without recreating.
                onNodeWithTag(KmpFlickrTestTags.OFFLINE_TOGGLE).performClick()
                awaitTagPresent(KmpFlickrTestTags.photoItem("offline-only-1"))
                assertEquals(2, factoryCalls.size)
                assertTrue(factoryCalls[0].second)
                assertFalse(factoryCalls[1].second)
                assertNotEquals(factoryCalls[0].first, factoryCalls[1].first)
            } finally {
                liveGate.complete(Unit)
                offlineEngine.close()
                liveEngine.close()
            }
        }

    private fun singleAirplaneFixture(id: String, title: String): FlickrPhotoFixture =
        FlickrPhotoFixture(
            photo =
                FlickrPhoto(
                    id = id,
                    owner = "test-owner",
                    title = title,
                    server = "65535",
                    farm = "66",
                    secret = "sec$id",
                ),
            tags = listOf(FlickrFixtures.DEFAULT_SEARCH_TERM),
            primaryRgb = TEST_PRIMARY_RGB,
            secondaryRgb = TEST_SECONDARY_RGB,
        )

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
        private const val PREFETCH_SETTLE_DELAY_MS = 200L
        private const val TEST_PRIMARY_RGB = 0x1D4ED8
        private const val TEST_SECONDARY_RGB = 0x0EA5E9
    }
}
