@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.samples.kmpflickr.ui

import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.v2.runComposeUiTest
import com.bumptech.glide.compose.GlideRequestStateKey
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.samples.kmpflickr.KmpFlickrApp
import com.bumptech.glide.samples.kmpflickr.api.FlickrFixtures
import com.bumptech.glide.samples.kmpflickr.api.FlickrRequestKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred

/**
 * Shared Compose UI contract tests verifying progressive thumbnail -> full-res loading with
 * deterministic [CompletableDeferred] gates, `GlideSubcomposition` state transitions (`Loading` ->
 * `Success` & `Failure` on `ERROR_PHOTO`), and `Clear Memory` cache stats reset.
 */
abstract class KmpFlickrProgressiveAndFullscreenUiTestBase : FlickrUiTestDriver {
    @Test
    fun progressiveLoadingWithMockEngineDelaysDeliversThumbnailBeforeFullRes() = runComposeUiTest {
        val singleCatalog = listOf(FlickrFixtures.defaultCatalog().first())
        val initialGridSettled = CompletableDeferred<Unit>()
        val fullResGate = CompletableDeferred<Unit>()
        val scenario =
            createOfflineUiScenario(
                driver = this@KmpFlickrProgressiveAndFullscreenUiTestBase,
                catalog = singleCatalog,
                onBeforeResponse = { request ->
                    val sizeKey = FlickrFixtures.extractSizeKey(request.url.encodedPath)
                    if (
                        initialGridSettled.isCompleted &&
                            sizeKey != null &&
                            !FlickrFixtures.isThumbnailSizeKey(sizeKey)
                    ) {
                        fullResGate.await()
                    }
                },
            )
        try {
            setContent { KmpFlickrApp(client = scenario.client) }
            val primaryId = singleCatalog.first().photo.id
            awaitTagPresent(KmpFlickrTestTags.photoItem(primaryId))

            // Wait for the initial grid request and its DATA disk-cache write to settle
            // (RequestState.Success) before arming the full-res gate, clearing disk cache, and
            // resetting tracker so both 75px thumbnail and full-res _b execute via MockEngine
            // rather than racing with SmallPhotoGrid's in-flight CoreSourceGenerator cache write.
            awaitInitialGridLoadAndClearCache(primaryId = primaryId, scenario = scenario)
            initialGridSettled.complete(Unit)

            onNodeWithTag(KmpFlickrTestTags.photoItem(primaryId)).performClick()
            onNodeWithTag(KmpFlickrTestTags.FULLSCREEN_VIEW).assertIsDisplayed()

            awaitTagTextEquals(KmpFlickrTestTags.FULLSCREEN_STATE, "Loading full image...")
            onNodeWithTag(KmpFlickrTestTags.FULLSCREEN_IMAGE).assertIsDisplayed()
            assertTrue(scenario.tracker.thumbnailRequests > 0)
            assertEquals(0, scenario.tracker.fullResRequests)

            fullResGate.complete(Unit)
            awaitTagTextEquals(KmpFlickrTestTags.FULLSCREEN_STATE, "Loaded")
            onNodeWithTag(KmpFlickrTestTags.FULLSCREEN_DATA_SOURCE)
                .assertTextContains("Source: REMOTE")
            val firstThumbIndex =
                scenario.tracker.records.indexOfFirst {
                    it.kind == FlickrRequestKind.PHOTO_THUMBNAIL
                }
            val firstFullIndex =
                scenario.tracker.records.indexOfFirst { it.kind == FlickrRequestKind.PHOTO_FULL }
            assertTrue(firstThumbIndex >= 0, "Expected at least one thumbnail request")
            assertTrue(
                firstFullIndex > firstThumbIndex,
                "Expected thumbnail request ($firstThumbIndex) before full-res ($firstFullIndex)",
            )
        } finally {
            initialGridSettled.complete(Unit)
            fullResGate.complete(Unit)
            scenario.dispose()
        }
    }

    @Test
    fun listViewProgressiveLoadingWithDelaysDeliversThumbnailBeforeRowImage() = runComposeUiTest {
        val singleCatalog = listOf(FlickrFixtures.defaultCatalog().first())
        val initialGridSettled = CompletableDeferred<Unit>()
        val primaryRowGate = CompletableDeferred<Unit>()
        val scenario =
            createOfflineUiScenario(
                driver = this@KmpFlickrProgressiveAndFullscreenUiTestBase,
                catalog = singleCatalog,
                onBeforeResponse = { request ->
                    val sizeKey = FlickrFixtures.extractSizeKey(request.url.encodedPath)
                    if (initialGridSettled.isCompleted && sizeKey != null && sizeKey != "s") {
                        primaryRowGate.await()
                    }
                },
            )
        try {
            setContent { KmpFlickrApp(client = scenario.client) }
            val primaryId = singleCatalog.first().photo.id
            awaitTagPresent(KmpFlickrTestTags.photoItem(primaryId))

            awaitInitialGridLoadAndClearCache(primaryId = primaryId, scenario = scenario)
            initialGridSettled.complete(Unit)

            onNodeWithTag(KmpFlickrTestTags.TAB_LIST).performClick()
            awaitTagPresent(KmpFlickrTestTags.LIST)

            waitUntil(timeoutMillis = DEFAULT_UI_WAIT_TIMEOUT_MS) {
                scenario.tracker.records.any { it.sizeKey == "s" }
            }
            assertTrue(
                scenario.tracker.records.none { it.sizeKey != null && it.sizeKey != "s" },
                "Expected primary row request to remain gated until thumbnail completed",
            )

            primaryRowGate.complete(Unit)
            waitUntil(timeoutMillis = DEFAULT_UI_WAIT_TIMEOUT_MS) {
                scenario.tracker.records.any { it.sizeKey != null && it.sizeKey != "s" }
            }

            val firstThumbIndex = scenario.tracker.records.indexOfFirst { it.sizeKey == "s" }
            val firstPrimaryIndex =
                scenario.tracker.records.indexOfFirst { it.sizeKey != null && it.sizeKey != "s" }
            assertTrue(firstThumbIndex >= 0, "Expected 75px 's' thumbnail request for List row")
            assertTrue(
                firstPrimaryIndex > firstThumbIndex,
                "Expected List 's' thumbnail ($firstThumbIndex) before row ($firstPrimaryIndex)",
            )
        } finally {
            initialGridSettled.complete(Unit)
            primaryRowGate.complete(Unit)
            scenario.dispose()
        }
    }

    @Test
    fun fullscreenSubcompositionTransitionsLoadingPreviewToSuccessDeterministically() =
        runComposeUiTest {
            val singleCatalog = listOf(FlickrFixtures.defaultCatalog().first())
            val thumbGate = CompletableDeferred<Unit>()
            val fullGate = CompletableDeferred<Unit>()
            val scenario =
                createOfflineUiScenario(
                    driver = this@KmpFlickrProgressiveAndFullscreenUiTestBase,
                    catalog = singleCatalog,
                    onBeforeResponse = { request ->
                        val sizeKey = FlickrFixtures.extractSizeKey(request.url.encodedPath)
                        if (sizeKey != null && FlickrFixtures.isThumbnailSizeKey(sizeKey)) {
                            thumbGate.await()
                        } else if (sizeKey != null) {
                            fullGate.await()
                        }
                    },
                )
            try {
                setContent { KmpFlickrApp(client = scenario.client) }
                val primaryId = singleCatalog.first().photo.id
                awaitTagPresent(KmpFlickrTestTags.photoItem(primaryId))

                onNodeWithTag(KmpFlickrTestTags.photoItem(primaryId)).performClick()
                onNodeWithTag(KmpFlickrTestTags.FULLSCREEN_VIEW).assertIsDisplayed()
                awaitTagTextEquals(KmpFlickrTestTags.FULLSCREEN_STATE, "Loading...")
                assertFalse(hasNodeWithTag(KmpFlickrTestTags.FULLSCREEN_IMAGE))

                // Unblock thumbnails while keeping full-res gated: thumbnail preview renders
                // inside FullscreenLoadingState before full-res finishes.
                thumbGate.complete(Unit)
                awaitTagTextEquals(KmpFlickrTestTags.FULLSCREEN_STATE, "Loading full image...")
                onNodeWithTag(KmpFlickrTestTags.FULLSCREEN_IMAGE).assertIsDisplayed()
                assertEquals(0, scenario.tracker.fullResRequests)

                // Unblock full-res: GlideSubcomposition transitions to Success(REMOTE).
                fullGate.complete(Unit)
                awaitTagTextEquals(KmpFlickrTestTags.FULLSCREEN_STATE, "Loaded")
                onNodeWithTag(KmpFlickrTestTags.FULLSCREEN_IMAGE).assertIsDisplayed()
                onNodeWithTag(KmpFlickrTestTags.FULLSCREEN_DATA_SOURCE)
                    .assertTextContains("Source: REMOTE")
            } finally {
                thumbGate.complete(Unit)
                fullGate.complete(Unit)
                scenario.dispose()
            }
        }

    @Test
    fun fullscreenErrorPhotoTransitionsToFailureWithFallbackDrawableAndRetry() = runComposeUiTest {
        val scenario =
            createOfflineUiScenario(driver = this@KmpFlickrProgressiveAndFullscreenUiTestBase)
        try {
            setContent { KmpFlickrApp(client = scenario.client) }
            val errorTag = KmpFlickrTestTags.photoItem(FlickrFixtures.ERROR_PHOTO_ID)
            awaitTagPresent(errorTag)
            onNodeWithTag(KmpFlickrTestTags.GRID).performScrollToNode(hasTestTag(errorTag))
            onNodeWithTag(errorTag).performClick()

            onNodeWithTag(KmpFlickrTestTags.FULLSCREEN_VIEW).assertIsDisplayed()
            awaitTagTextContains(KmpFlickrTestTags.FULLSCREEN_STATE, "Failed:")
            onNodeWithContentDescription("Image load failure").assertIsDisplayed()
            onNodeWithTag(KmpFlickrTestTags.FULLSCREEN_RETRY_BUTTON).assertIsDisplayed()

            val failedBeforeRetry = scenario.tracker.failedRequests
            onNodeWithTag(KmpFlickrTestTags.FULLSCREEN_RETRY_BUTTON).performClick()
            waitUntil(timeoutMillis = DEFAULT_UI_WAIT_TIMEOUT_MS) {
                scenario.tracker.failedRequests > failedBeforeRetry
            }
        } finally {
            scenario.dispose()
        }
    }

    @Test
    fun clearMemoryButtonResetsMemoryCacheToZeroAndUpdatesStatsUi() = runComposeUiTest {
        val singleCatalog = listOf(FlickrFixtures.defaultCatalog().first())
        val scenario =
            createOfflineUiScenario(
                driver = this@KmpFlickrProgressiveAndFullscreenUiTestBase,
                catalog = singleCatalog,
            )
        try {
            setContent { KmpFlickrApp(client = scenario.client) }
            val primaryId = singleCatalog.first().photo.id
            awaitTagPresent(KmpFlickrTestTags.photoItem(primaryId))

            // Load fullscreen image and navigate back so its full-res resource is released into
            // memoryCache with zero competing preloads.
            onNodeWithTag(KmpFlickrTestTags.photoItem(primaryId)).performClick()
            awaitTagTextEquals(KmpFlickrTestTags.FULLSCREEN_STATE, "Loaded")
            onNodeWithTag(KmpFlickrTestTags.FULLSCREEN_BACK).performClick()

            awaitTagPresent(KmpFlickrTestTags.GRID)
            waitUntil(timeoutMillis = DEFAULT_UI_WAIT_TIMEOUT_MS) {
                scenario.client.requestManager.glideCore.memoryCache.currentSize > 0L &&
                    semanticsTextForTag(KmpFlickrTestTags.CACHE_STATS)?.contains("(0B)") == false
            }
            assertTrue(scenario.client.requestManager.glideCore.memoryCache.currentSize > 0L)

            onNodeWithTag(KmpFlickrTestTags.CLEAR_MEMORY_BUTTON).performClick()
            awaitTagTextContains(KmpFlickrTestTags.CACHE_STATS, "(0B)")
            onNodeWithTag(KmpFlickrTestTags.CACHE_STATS)
                .assertTextContains("Mem: 0 B", substring = true)
            assertEquals(0L, scenario.client.requestManager.glideCore.memoryCache.currentSize)
            assertEquals(0L, scenario.client.cacheStats().memoryCacheCurrentSizeBytes)
        } finally {
            scenario.dispose()
        }
    }

    private suspend fun ComposeUiTest.awaitInitialGridLoadAndClearCache(
        primaryId: String,
        scenario: FlickrUiScenario,
    ) {
        val itemTag = KmpFlickrTestTags.photoItem(primaryId)
        waitUntil(timeoutMillis = DEFAULT_UI_WAIT_TIMEOUT_MS) {
            val itemState =
                onAllNodesWithTag(itemTag)
                    .fetchSemanticsNodes()
                    .firstOrNull()
                    ?.config
                    ?.getOrNull(GlideRequestStateKey)
                    ?.value
            scenario.tracker.imageRequests > 0 && itemState is RequestState.Success
        }
        scenario.client.clearDiskCache()
        scenario.tracker.reset()
    }
}
