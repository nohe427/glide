@file:OptIn(ExperimentalTestApi::class)
@file:Suppress("TooManyFunctions")

package com.bumptech.glide.samples.kmpgiphy

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.AnimatedImagePainter
import com.bumptech.glide.compose.DisplayedImageKey
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.GlideRequestStateKey
import com.bumptech.glide.compose.LocalGlideRequestManager
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.compose.resources.ProvideGlideResourcesRequestManager
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.samples.kmpgiphy.data.GiphyApi
import com.bumptech.glide.samples.kmpgiphy.data.GiphyImage
import com.bumptech.glide.samples.kmpgiphy.data.GiphyPlatformContext
import com.bumptech.glide.samples.kmpgiphy.data.GiphyRequestTracker
import com.bumptech.glide.samples.kmpgiphy.data.GiphyResult
import com.bumptech.glide.samples.kmpgiphy.data.GiphyUrlSet
import com.bumptech.glide.samples.kmpgiphy.data.createGiphyGlideCore
import com.bumptech.glide.samples.kmpgiphy.data.createGiphyOfflineHttpClient
import com.bumptech.glide.samples.kmpgiphy.ui.FullscreenGifPlayer
import com.bumptech.glide.samples.kmpgiphy.ui.GiphyCacheControlsState
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking

/**
 * Shared offline Compose Multiplatform UI test suite executed across Desktop JVM (`desktopTest`)
 * and Android host tests (`androidHostTest` under Robolectric).
 */
abstract class KmpGiphyUiTest {
    protected abstract fun createPlatformContext(): GiphyPlatformContext

    protected open fun cleanupPlatformContext(context: GiphyPlatformContext) = Unit

    @Test
    fun trendingFeedRendersAndSearchFilteringUpdatesFeed() = runComposeUiTest {
        val harness = createHarness()
        val catalog = GiphyApi.defaultTrendingCatalog()
        val validItem = firstValidItem(catalog)
        val brokenItem = catalog.first { it.id == GiphyApi.BROKEN_GIF_ID }
        try {
            setContent {
                KmpGiphyApp(
                    requestManager = harness.manager,
                    tracker = harness.tracker,
                    initialFeed = catalog,
                )
            }

            onNodeWithTag(KmpGiphyTestTags.ROOT).assertIsDisplayed()
            onNodeWithTag(KmpGiphyTestTags.FEED_LIST).assertIsDisplayed()
            onNodeWithTag(KmpGiphyTestTags.SEARCH_INPUT).assertIsDisplayed()
            onNodeWithTag(KmpGiphyTestTags.CLEAR_ON_STOP_TOGGLE).assertIsDisplayed()
            onNodeWithTag(KmpGiphyTestTags.feedItem(validItem.id)).assertIsDisplayed()

            onNodeWithTag(KmpGiphyTestTags.filterPill("Broken")).performClick()
            waitForIdle()
            onNodeWithTag(KmpGiphyTestTags.feedItem(brokenItem.id)).assertIsDisplayed()
            onNodeWithTag(KmpGiphyTestTags.feedItem(validItem.id)).assertDoesNotExist()

            onNodeWithTag(KmpGiphyTestTags.filterPill("All")).performClick()
            waitForIdle()
            onNodeWithTag(KmpGiphyTestTags.feedItem(validItem.id)).assertIsDisplayed()

            onNodeWithTag(KmpGiphyTestTags.SEARCH_INPUT).performTextReplacement("zzz-no-match")
            waitForIdle()
            onNodeWithTag(KmpGiphyTestTags.FEED_EMPTY_STATE).assertIsDisplayed()

            onNodeWithTag(KmpGiphyTestTags.SEARCH_CLEAR_BUTTON).performClick()
            waitForIdle()
            onNodeWithTag(KmpGiphyTestTags.feedItem(validItem.id)).assertIsDisplayed()
        } finally {
            harness.shutdown()
        }
    }

    @Test
    fun feedGlideImageAndLazyListPreloaderWarmMemoryCacheAndTrackRequests() = runComposeUiTest {
        val harness = createHarness()
        val feed = buildPreloadFeed(firstValidItem(GiphyApi.defaultTrendingCatalog()))
        try {
            setContent {
                KmpGiphyApp(
                    requestManager = harness.manager,
                    tracker = harness.tracker,
                    initialFeed = feed,
                )
            }

            awaitGiphyUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                harness.tracker.totalRequests > 0
            }
            val requestsBeforeScroll = harness.tracker.totalRequests

            onNodeWithTag(KmpGiphyTestTags.FEED_LIST).performScrollToIndex(SCROLL_TARGET_INDEX)
            waitForIdle()

            val aheadCandidateUrls = collectAheadCandidateUrls(feed)
            awaitGiphyUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                harness.tracker.totalRequests > requestsBeforeScroll &&
                    harness.tracker.requestedUrls.any { it in aheadCandidateUrls } &&
                    harness.core.memoryCache.currentSize > 0L
            }
            assertTrue(harness.core.memoryCache.currentSize > 0L)
            assertTrue(
                harness.tracker.requestedUrls.any { it in aheadCandidateUrls },
                "Expected rememberGlideLazyListPreloader to fetch ahead items from " +
                    "$aheadCandidateUrls, observed ${harness.tracker.requestedUrls}",
            )
        } finally {
            harness.shutdown()
        }
    }

    @Test
    fun clearOnStopToggleControlsLifecycleClearAndReload() = runComposeUiTest {
        val harness = createHarness()
        val lifecycleDriver = GiphyLifecycleTestDriver()
        val item = firstValidItem(GiphyApi.defaultTrendingCatalog())
        val feed = listOf(item)
        val itemImageTag = KmpGiphyTestTags.feedItemImage(item.id)
        try {
            setContent {
                lifecycleDriver.ProvideLifecycle {
                    KmpGiphyApp(
                        requestManager = harness.manager,
                        tracker = harness.tracker,
                        initialFeed = feed,
                    )
                }
            }

            onNodeWithTag(KmpGiphyTestTags.CLEAR_ON_STOP_TOGGLE)
                .assertTextContains("Clear on Stop: ON", substring = true)

            awaitGiphyUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                val node = findNodeOrNull(itemImageTag, useUnmergedTree = true)
                node?.requestStateOrNull() is RequestState.Success &&
                    node.displayedImageOrNull() != null
            }

            lifecycleDriver.stop()
            waitForIdle()
            awaitGiphyUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                val node = findNodeOrNull(itemImageTag, useUnmergedTree = true)
                node?.requestStateOrNull() == RequestState.Loading &&
                    node.displayedImageOrNull() == null
            }
            assertNull(findNodeOrNull(itemImageTag, useUnmergedTree = true)?.displayedImageOrNull())

            lifecycleDriver.start()
            waitForIdle()
            awaitGiphyUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                val node = findNodeOrNull(itemImageTag, useUnmergedTree = true)
                node?.requestStateOrNull() is RequestState.Success &&
                    node.displayedImageOrNull() != null
            }

            // Toggling clearOnStop off preserves the displayed image across stop().
            onNodeWithTag(KmpGiphyTestTags.CLEAR_ON_STOP_TOGGLE).performClick()
            waitForIdle()
            onNodeWithTag(KmpGiphyTestTags.CLEAR_ON_STOP_TOGGLE)
                .assertTextContains("Clear on Stop: OFF", substring = true)

            lifecycleDriver.stop()
            waitForIdle()
            val retainedNode = assertNotNull(findNodeOrNull(itemImageTag, useUnmergedTree = true))
            assertTrue(retainedNode.requestStateOrNull() is RequestState.Success)
            assertNotNull(retainedNode.displayedImageOrNull())
        } finally {
            lifecycleDriver.tearDown()
            harness.shutdown()
        }
    }

    @Test
    fun fullscreenSubcompositionTransitionsLoadingToSuccessAndBack() = runComposeUiTest {
        mainClock.autoAdvance = false
        val platformContext = createPlatformContext()
        val tracker = GiphyRequestTracker()
        val delegateClient = createGiphyOfflineHttpClient(tracker = tracker)
        val item = firstValidItem(GiphyApi.defaultTrendingCatalog())
        val gate = CompletableDeferred<Unit>()
        val gatedClient = createGatedGifClient(item.images.original.url, gate, delegateClient)
        val core =
            createGiphyGlideCore(
                platformContext = platformContext,
                httpClient = gatedClient,
                closeClientOnShutdown = true,
            )
        val manager = GlideRequestManager(core)
        try {
            setContent {
                KmpGiphyApp(requestManager = manager, tracker = tracker, initialFeed = listOf(item))
            }
            awaitManualClockReady { tracker.totalRequests > 0 }

            onNodeWithTag(KmpGiphyTestTags.feedItem(item.id)).performClick()
            mainClock.advanceTimeByFrame()
            waitForIdle()
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_SCREEN).assertIsDisplayed()
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_SUBCOMPOSITION).assertIsDisplayed()
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_LOADING).assertIsDisplayed()

            gate.complete(Unit)

            awaitManualClockReady {
                onAllNodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            assertFullscreenSuccessViewsDisplayed()

            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_BACK_BUTTON).performClick()
            mainClock.advanceTimeByFrame()
            waitForIdle()
            onNodeWithTag(KmpGiphyTestTags.FEED_LIST).assertIsDisplayed()
        } finally {
            gate.complete(Unit)
            delegateClient.close()
            core.shutdown()
            cleanupPlatformContext(platformContext)
        }
    }

    @Test
    fun fullscreenSubcompositionShowsFailureForCorruptAndHttpErrorGifs() = runComposeUiTest {
        val harness = createHarness()
        val catalog = GiphyApi.defaultTrendingCatalog()
        try {
            setContent {
                KmpGiphyApp(
                    requestManager = harness.manager,
                    tracker = harness.tracker,
                    initialFeed = catalog,
                )
            }

            onNodeWithTag(KmpGiphyTestTags.filterPill("Broken")).performClick()
            waitForIdle()
            onNodeWithTag(KmpGiphyTestTags.feedItem(GiphyApi.BROKEN_GIF_ID)).performClick()
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_SCREEN).assertIsDisplayed()

            awaitGiphyUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                onAllNodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_FAILURE)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_FAILURE).assertIsDisplayed()

            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_BACK_BUTTON).performClick()
            onNodeWithTag(KmpGiphyTestTags.filterPill("All")).performClick()
            waitForIdle()

            val httpErrorIndex = catalog.indexOfFirst { it.id == GiphyApi.HTTP_ERROR_GIF_ID }
            assertTrue(httpErrorIndex >= 0, "Expected HTTP_ERROR_GIF_ID in trending catalog")
            onNodeWithTag(KmpGiphyTestTags.FEED_LIST).performScrollToIndex(httpErrorIndex)
            waitForIdle()
            onNodeWithTag(KmpGiphyTestTags.feedItem(GiphyApi.HTTP_ERROR_GIF_ID)).performClick()

            awaitGiphyUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                onAllNodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_FAILURE)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_FAILURE).assertIsDisplayed()
            assertTrue(harness.tracker.failedRequests > 0)
        } finally {
            harness.shutdown()
        }
    }

    @Test
    fun fullscreenAnimatedGifAdvancesFramesAndPauseResumeTogglesIsAnimationRunning() =
        runComposeUiTest {
            mainClock.autoAdvance = false
            val harness = createHarness()
            val item = firstValidItem(GiphyApi.defaultTrendingCatalog())
            val cacheState = GiphyCacheControlsState(0L)
            var observedPainter: AnimatedImagePainter? = null
            try {
                setContent {
                    val requestStats by harness.tracker.stats.collectAsState()
                    ProvideGlideResourcesRequestManager(
                        glideCore = harness.core,
                        defaultConfig = harness.manager.defaultConfig,
                    ) {
                        FullscreenGifPlayer(
                            item = item,
                            requestManager = harness.manager,
                            requestStats = requestStats,
                            activePreloadCount = 0,
                            clearOnStopEnabled = true,
                            cacheState = cacheState,
                            onBack = {},
                            onAnimatedPainterChange = { observedPainter = it },
                        )
                    }
                }

                awaitManualClockReady {
                    observedPainter != null &&
                        onAllNodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS)
                            .fetchSemanticsNodes()
                            .isNotEmpty()
                }
                verifyAnimatedPauseResumeStepping(assertNotNull(observedPainter))
            } finally {
                harness.shutdown()
            }
        }

    @Test
    fun trimMemoryAndClearMemoryButtonsUpdateStatusAndResetMemoryCacheBytes() = runComposeUiTest {
        mainClock.autoAdvance = false
        val harness = createHarness()
        val item = firstValidItem(GiphyApi.defaultTrendingCatalog())
        try {
            setContent {
                KmpGiphyApp(
                    requestManager = harness.manager,
                    tracker = harness.tracker,
                    initialFeed = listOf(item),
                )
            }

            awaitManualClockReady { harness.tracker.totalRequests > 0 }

            onNodeWithTag(KmpGiphyTestTags.feedItem(item.id)).performClick()
            awaitManualClockReady {
                onAllNodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_BACK_BUTTON).performClick()

            awaitManualClockReady { harness.core.memoryCache.currentSize > 0L }
            mainClock.advanceTimeByFrame()
            waitForIdle()
            assertTrue(harness.core.memoryCache.currentSize > 0L)

            onNodeWithTag(KmpGiphyTestTags.TRIM_MEMORY_BUTTON).performClick()
            mainClock.advanceTimeByFrame()
            waitForIdle()
            onNodeWithTag(KmpGiphyTestTags.CACHE_ACTION_STATUS).assertTextContains("Trimmed #1")

            onNodeWithTag(KmpGiphyTestTags.CLEAR_MEMORY_BUTTON).performClick()
            mainClock.advanceTimeByFrame()
            waitForIdle()
            onNodeWithTag(KmpGiphyTestTags.CACHE_ACTION_STATUS).assertTextContains("Cleared #1")
            onNodeWithTag(KmpGiphyTestTags.STATS_BAR)
                .assertTextContains("Mem: 0B", substring = true)
            assertEquals(0L, harness.core.memoryCache.currentSize)
        } finally {
            harness.shutdown()
        }
    }

    @Test
    fun composeResourcesLogoLoadsViaProvideGlideResourcesAndInspectionModeSkipsGlideCore() =
        runComposeUiTest {
            val harness = createHarness()
            val catalog = GiphyApi.defaultTrendingCatalog().take(2)
            try {
                setContent {
                    KmpGiphyApp(
                        requestManager = harness.manager,
                        tracker = harness.tracker,
                        initialFeed = catalog,
                    )
                }

                onNodeWithTag(KmpGiphyTestTags.COMPOSE_RESOURCES_CARD, useUnmergedTree = true)
                    .assertIsDisplayed()
                onNodeWithTag(KmpGiphyTestTags.COMPOSE_RESOURCE_LOGO, useUnmergedTree = true)
                    .assertIsDisplayed()

                awaitGiphyUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                    onAllNodesWithTag(
                            KmpGiphyTestTags.COMPOSE_RESOURCE_STATUS,
                            useUnmergedTree = true,
                        )
                        .fetchSemanticsNodes()
                        .any { node ->
                            node.config.getOrNull(SemanticsProperties.Text)?.any {
                                it.text.contains("Loaded")
                            } == true
                        }
                }
                onNodeWithTag(KmpGiphyTestTags.COMPOSE_RESOURCE_STATUS, useUnmergedTree = true)
                    .assertIsDisplayed()
                    .assertTextContains("Loaded", substring = true)
            } finally {
                harness.shutdown()
            }
        }

    @Test
    fun localInspectionModeRendersPreviewWithoutInitializingGlideCore() = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalInspectionMode provides true) {
                KmpGiphyApp(initialFeed = GiphyApi.defaultTrendingCatalog().take(2))
            }
        }
        waitForIdle()
        onNodeWithTag(KmpGiphyTestTags.ROOT).assertIsDisplayed()
        onNodeWithTag(KmpGiphyTestTags.COMPOSE_RESOURCES_CARD, useUnmergedTree = true)
            .assertIsDisplayed()
        onNodeWithTag(KmpGiphyTestTags.FEED_LIST).assertIsDisplayed()
    }

    @Test
    fun rememberActiveFeedPreloadCountForwardsExplicitRequestManagerOverLocal() = runComposeUiTest {
        val localHarness = createHarness()
        val explicitHarness = createHarness()
        val feed = buildPreloadFeed(firstValidItem(GiphyApi.defaultTrendingCatalog()))
        try {
            setContent {
                CompositionLocalProvider(LocalGlideRequestManager provides localHarness.manager) {
                    val listState = rememberLazyListState()
                    val activeCount =
                        rememberActiveFeedPreloadCount(
                            requestManager = explicitHarness.manager,
                            listState = listState,
                            items = feed,
                            clearOnStopEnabled = true,
                        )
                    Box(
                        modifier =
                            Modifier.size(PRELOAD_TEST_WIDTH_DP.dp, PRELOAD_TEST_HEIGHT_DP.dp)
                    ) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.testTag(TEST_PRELOAD_LIST_TAG),
                        ) {
                            items(items = feed, key = { it.id }) {
                                Box(modifier = Modifier.size(PRELOAD_TEST_ROW_DP.dp))
                            }
                        }
                        BasicText(
                            text = "Preload: $activeCount",
                            modifier = Modifier.testTag(TEST_PRELOAD_COUNT_TAG),
                        )
                    }
                }
            }

            awaitGiphyUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                explicitHarness.tracker.totalRequests > 0 &&
                    nodeTextContains(TEST_PRELOAD_COUNT_TAG, "Preload: 4")
            }
            assertEquals(0, localHarness.tracker.totalRequests)
            onNodeWithTag(TEST_PRELOAD_COUNT_TAG).assertTextContains("Preload: 4")
        } finally {
            localHarness.shutdown()
            explicitHarness.shutdown()
        }
    }

    @Test
    fun preloadCountStatsBarUpdatesReactivelyOnCachedScrollAndDatasetClear() = runComposeUiTest {
        val harness = createHarness()
        val feed = buildPreloadFeed(firstValidItem(GiphyApi.defaultTrendingCatalog()))
        try {
            warmFeedThumbnailsInMemory(harness, feed)
            harness.tracker.reset()

            setContent {
                Box(modifier = Modifier.size(PRELOAD_TEST_WIDTH_DP.dp, PRELOAD_TEST_HEIGHT_DP.dp)) {
                    KmpGiphyApp(
                        requestManager = harness.manager,
                        tracker = harness.tracker,
                        initialFeed = feed,
                    )
                }
            }

            awaitGiphyUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                nodeTextContains(KmpGiphyTestTags.STATS_BAR, "Preload: 4")
            }
            assertEquals(0, harness.tracker.totalRequests)

            onNodeWithTag(KmpGiphyTestTags.FEED_LIST).performScrollToIndex(CACHED_SCROLL_END_INDEX)
            awaitGiphyUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                nodeTextContains(KmpGiphyTestTags.STATS_BAR, "Preload: 0")
            }
            assertEquals(0, harness.tracker.totalRequests)

            onNodeWithTag(KmpGiphyTestTags.FEED_LIST).performScrollToIndex(CACHED_SCROLL_MID_INDEX)
            awaitGiphyUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                nodeTextContains(KmpGiphyTestTags.STATS_BAR, "Preload: 4")
            }
            assertEquals(0, harness.tracker.totalRequests)

            onNodeWithTag(KmpGiphyTestTags.SEARCH_INPUT).performTextReplacement("zzz-no-match")
            awaitGiphyUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                nodeTextContains(KmpGiphyTestTags.STATS_BAR, "Preload: 0")
            }
        } finally {
            harness.shutdown()
        }
    }

    private fun warmFeedThumbnailsInMemory(harness: GiphyTestHarness, feed: List<GiphyResult>) {
        runBlocking {
            val preloadConfig =
                RequestConfig.DEFAULT.copy {
                    override(FEED_PRELOAD_W_PX, FEED_PRELOAD_H_PX)
                    option(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.CENTER_OUTSIDE)
                }
            for (item in feed) {
                val result =
                    harness.core.execute(
                        ImageRequest(
                            model = item,
                            transcodeClass = PlatformImage::class,
                            config = preloadConfig,
                        )
                    )
                if (result is GlideResult.Success) {
                    result.release()
                }
            }
        }
    }

    private fun ComposeUiTest.nodeTextContains(tag: String, substring: String): Boolean =
        onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().any { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.contains(substring) } ==
                true
        }

    private fun buildPreloadFeed(template: GiphyResult): List<GiphyResult> =
        List(PRELOAD_FEED_SIZE) { index ->
            GiphyResult(
                id = "preload-gif-$index",
                title = "${template.title} #$index",
                tags = template.tags,
                images =
                    GiphyUrlSet(
                        original = template.images.original.withSlot(index),
                        fixedWidth = template.images.fixedWidth.withSlot(index),
                        fixedHeight = template.images.fixedHeight.withSlot(index),
                    ),
            )
        }

    private fun collectAheadCandidateUrls(feed: List<GiphyResult>): Set<String> =
        feed
            .drop(SCROLL_TARGET_INDEX + 1)
            .take(AHEAD_CHECK_COUNT)
            .flatMap {
                listOf(it.images.fixedWidth.url, it.images.fixedHeight.url, it.images.original.url)
            }
            .toSet()

    private fun createGatedGifClient(
        gatedUrl: String,
        gate: CompletableDeferred<Unit>,
        delegateClient: HttpClient,
    ): HttpClient =
        HttpClient(
            MockEngine { request ->
                if (request.url.toString() == gatedUrl) {
                    gate.await()
                }
                val upstream = delegateClient.get(request.url)
                val bytes = upstream.readRawBytes()
                respond(
                    content = bytes,
                    status = upstream.status,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Image.GIF.toString()),
                )
            }
        )

    private fun ComposeUiTest.assertFullscreenSuccessViewsDisplayed() {
        onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS).assertIsDisplayed()
        onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATED_IMAGE).assertIsDisplayed()
        onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS)
            .assertIsDisplayed()
            .assertTextContains("Source:", substring = true)
        onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_FRAME_INDICATOR)
            .assertIsDisplayed()
            .assertTextContains("Frame ", substring = true)
    }

    private fun ComposeUiTest.verifyAnimatedPauseResumeStepping(painter: AnimatedImagePainter) {
        assertTrue(painter.isAnimationRunning)
        assertEquals(0, painter.currentFrameIndex)
        onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS)
            .assertTextContains("Playing", substring = true)
        onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_FRAME_INDICATOR)
            .assertTextContains("Frame 1 /", substring = true)

        mainClock.advanceTimeByFrame()
        waitForIdle()
        mainClock.advanceTimeBy(FRAME_STEP_ADVANCE_MS)
        waitForIdle()

        val advancedFrameIndex = painter.currentFrameIndex
        assertTrue(advancedFrameIndex > 0, "Expected frame index > 0, was $advancedFrameIndex")
        onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_FRAME_INDICATOR)
            .assertTextContains("Frame ${advancedFrameIndex + 1} /", substring = true)

        onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_PAUSE_RESUME_BUTTON).performClick()
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertFalse(painter.isAnimationRunning)
        onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS)
            .assertTextContains("Paused", substring = true)

        val pausedFrameIndex = painter.currentFrameIndex
        mainClock.advanceTimeBy(PAUSED_FREEZE_ADVANCE_MS)
        waitForIdle()
        assertEquals(pausedFrameIndex, painter.currentFrameIndex)

        onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_PAUSE_RESUME_BUTTON).performClick()
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertTrue(painter.isAnimationRunning)
        onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS)
            .assertTextContains("Playing", substring = true)

        mainClock.advanceTimeBy(FRAME_STEP_ADVANCE_MS)
        waitForIdle()
        assertNotEquals(pausedFrameIndex, painter.currentFrameIndex)

        if (painter.currentFrameIndex == 0) {
            mainClock.advanceTimeBy(SINGLE_FRAME_STEP_ADVANCE_MS)
            waitForIdle()
        }
        assertTrue(painter.currentFrameIndex > 0)
        onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_RESTART_BUTTON).performClick()
        mainClock.advanceTimeByFrame()
        waitForIdle()
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertEquals(0, painter.currentFrameIndex)
        onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_FRAME_INDICATOR)
            .assertTextContains("Frame 1 /", substring = true)
    }

    private fun ComposeUiTest.findNodeOrNull(
        tag: String,
        useUnmergedTree: Boolean = false,
    ): SemanticsNode? =
        onAllNodesWithTag(tag, useUnmergedTree = useUnmergedTree)
            .fetchSemanticsNodes()
            .firstOrNull()

    private fun SemanticsNode.requestStateOrNull(): RequestState? =
        config.getOrNull(GlideRequestStateKey)?.value

    private fun SemanticsNode.displayedImageOrNull() = config.getOrNull(DisplayedImageKey)?.value

    private fun GiphyImage.withSlot(slot: Int): GiphyImage = copy(url = "$url?slot=$slot")

    private fun firstValidItem(catalog: List<GiphyResult>): GiphyResult =
        firstValidGiphyItem(catalog)

    private fun createHarness(): GiphyTestHarness =
        createGiphyTestHarness(
            createContext = ::createPlatformContext,
            cleanupContext = ::cleanupPlatformContext,
        )

    private companion object {
        private const val WAIT_TIMEOUT_MS = GIPHY_WAIT_TIMEOUT_MS
        private const val PRELOAD_FEED_SIZE = 14
        private const val SCROLL_TARGET_INDEX = 8
        private const val AHEAD_CHECK_COUNT = 5
        private const val FRAME_STEP_ADVANCE_MS = 500L
        private const val SINGLE_FRAME_STEP_ADVANCE_MS = 150L
        private const val PAUSED_FREEZE_ADVANCE_MS = 1_000L
        private const val PRELOAD_TEST_WIDTH_DP = 480
        private const val PRELOAD_TEST_HEIGHT_DP = 640
        private const val PRELOAD_TEST_ROW_DP = 160
        private const val FEED_PRELOAD_W_PX = 200
        private const val FEED_PRELOAD_H_PX = 140
        private const val CACHED_SCROLL_MID_INDEX = 5
        private const val CACHED_SCROLL_END_INDEX = 13
        private const val TEST_PRELOAD_LIST_TAG = "test_preload_list"
        private const val TEST_PRELOAD_COUNT_TAG = "test_preload_count"
    }
}
