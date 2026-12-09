package com.bumptech.glide.samples.kmpgallery

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.GlideSize
import com.bumptech.glide.compose.LocalGlideRequestManager
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.CoreGifHeaderParser
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest

/** Pure-KMP tests verifying embedded offline fixtures and Ktor `MockEngine` routing. */
class SampleFixturesAndMockEngineTest {
    @Test
    fun embeddedFixtures_haveValidHeadersAndMultiFrameAnimatedGif() {
        val png = SampleFixtures.pngTealBytes
        assertTrue(png.size > PNG_HEADER_BYTES.size)
        for (i in PNG_HEADER_BYTES.indices) {
            assertEquals(PNG_HEADER_BYTES[i], png[i], "PNG magic byte mismatch at index $i")
        }

        val jpeg = SampleFixtures.jpegCoralBytes
        assertTrue(jpeg.size > JPEG_MIN_BYTES)
        assertEquals(JPEG_SOI_FIRST, jpeg[0])
        assertEquals(JPEG_SOI_SECOND, jpeg[1])

        val gif = SampleFixtures.animatedGifBytes
        val header = CoreGifHeaderParser().setData(gif).parseHeader()
        assertEquals(CoreGifDecoder.STATUS_OK, header.status)
        assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, header.width)
        assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, header.height)
        assertEquals(SampleFixtures.ANIMATED_GIF_FRAME_COUNT, header.frameCount)

        val decoder = CoreGifDecoder(header = header, rawData = gif)
        try {
            repeat(SampleFixtures.ANIMATED_GIF_FRAME_COUNT) { frameIndex ->
                decoder.advance()
                val frame = assertNotNull(decoder.getNextFrame(), "Frame $frameIndex was null")
                assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, frame.width)
                assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, frame.height)
            }
        } finally {
            decoder.clear()
        }
    }

    @Test
    fun offlineMockEngine_servesPngJpegGifAndDeterministicError() = runTest {
        val tracker = GalleryRequestTracker()
        val client = createOfflineHttpClient(tracker = tracker)
        try {
            val catalog = SampleFixtures.defaultCatalog()
            val pngItem = catalog.first { it.id == SampleFixtures.PRIMARY_PNG_ITEM_ID }
            val jpgItem = catalog.first { it.id == SampleFixtures.PRIMARY_JPEG_ITEM_ID }
            val gifItem = catalog.first { it.id == SampleFixtures.ANIMATED_GIF_ITEM_ID }
            val errorItem = catalog.first { it.id == SampleFixtures.ERROR_ITEM_ID }

            val pngResponse = client.get(pngItem.url)
            assertEquals(HttpStatusCode.OK, pngResponse.status)
            assertEquals(ContentType.Image.PNG, pngResponse.contentType())
            assertTrue(pngResponse.readRawBytes().isNotEmpty())

            val jpgResponse = client.get(jpgItem.url)
            assertEquals(HttpStatusCode.OK, jpgResponse.status)
            assertEquals(ContentType.Image.JPEG, jpgResponse.contentType())
            assertTrue(jpgResponse.readRawBytes().isNotEmpty())

            val gifResponse = client.get(gifItem.url)
            assertEquals(HttpStatusCode.OK, gifResponse.status)
            assertEquals(ContentType.Image.GIF, gifResponse.contentType())
            assertTrue(gifResponse.readRawBytes().isNotEmpty())

            val errResponse = client.get(errorItem.url)
            assertEquals(HttpStatusCode.InternalServerError, errResponse.status)

            assertEquals(EXPECTED_FOUR_REQUESTS, tracker.totalRequests)
            assertEquals(1, tracker.failedRequests)
            assertEquals(
                listOf(pngItem.url, jpgItem.url, gifItem.url, errorItem.url),
                tracker.requestedUrls,
            )
        } finally {
            client.close()
        }
    }

    @Test
    fun liveCatalog_usesHostedAssetUrlsWithoutOfflineSampleHost() {
        val baseUrl = "https://cdn.glide.test/gallery/"
        val liveItems = SampleFixtures.liveCatalog(baseUrl = baseUrl)
        assertEquals(SampleFixtures.defaultCatalog().size, liveItems.size)
        assertEquals(liveItems.size, liveItems.map { it.url }.toSet().size)
        for (item in liveItems) {
            assertFalse(item.url.contains(SampleFixtures.OFFLINE_HOST))
            assertTrue(
                item.url.startsWith("https://cdn.glide.test/gallery/live-assets/"),
                "Unexpected live URL: ${item.url}",
            )
        }
        val errorItem = liveItems.first { it.id == SampleFixtures.ERROR_ITEM_ID }
        assertTrue(errorItem.url.contains("missing-error"))
    }

    @Test
    fun withGalleryRequestTracker_recordsSuccessFailureAndSkipsCancellation() = runTest {
        val tracker = GalleryRequestTracker()
        val client =
            HttpClient(
                    MockEngine { request ->
                        when (request.url.encodedPath) {
                            "/ok.png" ->
                                respond(
                                    content = SampleFixtures.pngTealBytes,
                                    status = HttpStatusCode.OK,
                                    headers =
                                        headersOf(
                                            HttpHeaders.ContentType,
                                            SampleImageFormat.PNG.contentType,
                                        ),
                                )
                            "/missing.png" ->
                                respond(content = "missing", status = HttpStatusCode.NotFound)
                            "/cancel" -> throw CancellationException("cancelled")
                            else -> throw IllegalStateException("network failure")
                        }
                    }
                )
                .withGalleryRequestTracker(tracker)
        try {
            assertEquals(HttpStatusCode.OK, client.get("https://live.test/ok.png").status)
            assertEquals(
                HttpStatusCode.NotFound,
                client.get("https://live.test/missing.png").status,
            )
            assertFailsWith<CancellationException> { client.get("https://live.test/cancel") }
            assertFailsWith<IllegalStateException> { client.get("https://live.test/boom") }

            assertEquals(EXPECTED_THREE_REQUESTS, tracker.totalRequests)
            assertEquals(EXPECTED_TWO_FAILURES, tracker.failedRequests)
            assertEquals(
                listOf(
                    "https://live.test/ok.png",
                    "https://live.test/missing.png",
                    "https://live.test/boom",
                ),
                tracker.requestedUrls,
            )
        } finally {
            client.close()
        }
    }

    private companion object {
        private val PNG_HEADER_BYTES =
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        private const val JPEG_SOI_FIRST: Byte = 0xFF.toByte()
        private const val JPEG_SOI_SECOND: Byte = 0xD8.toByte()
        private const val JPEG_MIN_BYTES = 16
        private const val EXPECTED_TWO_FAILURES = 2
        private const val EXPECTED_THREE_REQUESTS = 3
        private const val EXPECTED_FOUR_REQUESTS = 4
    }
}

/**
 * Shared offline Compose Multiplatform UI test suite executed across Desktop JVM (`desktopTest`),
 * Android host tests (`androidHostTest` under Robolectric), WasmJs Chromium (`wasmJsTest`), and iOS
 * Simulator (`iosTest`).
 */
@OptIn(ExperimentalTestApi::class)
abstract class KmpGalleryUiTest {
    protected abstract fun createPlatformContext(): GalleryPlatformContext

    protected open fun cleanupPlatformContext(context: GalleryPlatformContext) = Unit

    @Test
    fun gridRendersItemsAndScrollingTriggersLazyGridPreloader() = runComposeUiTest {
        val platformContext = createPlatformContext()
        val tracker = GalleryRequestTracker()
        val client = createOfflineHttpClient(tracker = tracker)
        val core =
            createSampleGlideCore(
                platformContext = platformContext,
                httpClient = client,
                closeClientOnShutdown = true,
            )
        val manager = GlideRequestManager(core)
        val items = SampleFixtures.defaultCatalog()
        try {
            setContent {
                KmpGalleryApp(items = items, requestManager = manager, requestTracker = tracker)
            }

            onNodeWithTag(KmpGalleryTestTags.ROOT).assertIsDisplayed()
            onNodeWithTag(KmpGalleryTestTags.GRID).assertIsDisplayed()
            onNodeWithTag(KmpGalleryTestTags.gridItem(SampleFixtures.PRIMARY_PNG_ITEM_ID))
                .assertIsDisplayed()
            onNodeWithTag(KmpGalleryTestTags.gridItem(SampleFixtures.PRIMARY_JPEG_ITEM_ID))
                .assertIsDisplayed()
            onNodeWithTag(
                    KmpGalleryTestTags.animatedBadge(SampleFixtures.ANIMATED_GIF_ITEM_ID),
                    useUnmergedTree = true,
                )
                .assertIsDisplayed()

            awaitGalleryUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) { tracker.totalRequests > 0 }
            val requestsBeforeScroll = tracker.totalRequests

            onNodeWithTag(KmpGalleryTestTags.GRID).performScrollToIndex(SCROLL_TARGET_INDEX)
            waitForIdle()

            // Scrolling down must trigger additional requests including preloaded items ahead of
            // the visible scroll index via rememberGlideLazyGridPreloader.
            val aheadItemUrls =
                items.drop(SCROLL_TARGET_INDEX + 1).take(AHEAD_CHECK_COUNT).map { it.url }.toSet()
            awaitGalleryUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                tracker.totalRequests > requestsBeforeScroll &&
                    tracker.requestedUrls.any { it in aheadItemUrls }
            }
            assertTrue(
                tracker.requestedUrls.any { it in aheadItemUrls },
                "Expected rememberGlideLazyGridPreloader to request ahead items from " +
                    "$aheadItemUrls, saw: ${tracker.requestedUrls}",
            )
        } finally {
            core.shutdown()
            cleanupPlatformContext(platformContext)
        }
    }

    @Test
    fun clickingValidItemsOpensDetailViewWithSubcompositionSuccessAndBackNavigation() =
        runComposeUiTest {
            val platformContext = createPlatformContext()
            val tracker = GalleryRequestTracker()
            val client = createOfflineHttpClient(tracker = tracker)
            val core =
                createSampleGlideCore(
                    platformContext = platformContext,
                    httpClient = client,
                    closeClientOnShutdown = true,
                )
            val manager = GlideRequestManager(core)
            val items = SampleFixtures.defaultCatalog()
            try {
                setContent {
                    KmpGalleryApp(items = items, requestManager = manager, requestTracker = tracker)
                }

                onNodeWithTag(KmpGalleryTestTags.gridItem(SampleFixtures.PRIMARY_PNG_ITEM_ID))
                    .performClick()
                onNodeWithTag(KmpGalleryTestTags.DETAIL_SCREEN).assertIsDisplayed()
                onNodeWithTag(KmpGalleryTestTags.DETAIL_SUBCOMPOSITION).assertIsDisplayed()

                awaitGalleryUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                    onAllNodesWithTag(KmpGalleryTestTags.DETAIL_STATE_SUCCESS)
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
                onNodeWithTag(KmpGalleryTestTags.DETAIL_STATE_SUCCESS).assertIsDisplayed()

                onNodeWithTag(KmpGalleryTestTags.DETAIL_BACK_BUTTON).performClick()
                onNodeWithTag(KmpGalleryTestTags.GRID).assertIsDisplayed()

                // Also verify opening the animated GIF item succeeds cleanly.
                onNodeWithTag(KmpGalleryTestTags.gridItem(SampleFixtures.ANIMATED_GIF_ITEM_ID))
                    .performClick()
                awaitGalleryUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                    onAllNodesWithTag(KmpGalleryTestTags.DETAIL_STATE_SUCCESS)
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
                onNodeWithTag(KmpGalleryTestTags.DETAIL_STATE_SUCCESS).assertIsDisplayed()
            } finally {
                core.shutdown()
                cleanupPlatformContext(platformContext)
            }
        }

    @Test
    fun detailSubcompositionTransitionsLoadingToSuccessDeterministically() = runComposeUiTest {
        val platformContext = createPlatformContext()
        val tracker = GalleryRequestTracker()
        val gate = CompletableDeferred<Unit>()
        val gatedClient =
            HttpClient(
                MockEngine { request ->
                    val urlString = request.url.toString()
                    val payload =
                        requireNotNull(SampleFixtures.payloadForPath(request.url.encodedPath))
                    gate.await()
                    tracker.record(url = urlString, succeeded = true)
                    respond(
                        content = payload.first,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, payload.second),
                    )
                }
            )
        val core =
            createSampleGlideCore(
                platformContext = platformContext,
                httpClient = gatedClient,
                closeClientOnShutdown = true,
            )
        val manager = GlideRequestManager(core)
        val items = listOf(SampleFixtures.defaultCatalog().first())
        try {
            setContent {
                KmpGalleryApp(items = items, requestManager = manager, requestTracker = tracker)
            }

            onNodeWithTag(KmpGalleryTestTags.gridItem(items.first().id)).performClick()
            onNodeWithTag(KmpGalleryTestTags.DETAIL_STATE_LOADING).assertIsDisplayed()

            gate.complete(Unit)

            awaitGalleryUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                onAllNodesWithTag(KmpGalleryTestTags.DETAIL_STATE_SUCCESS)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            onNodeWithTag(KmpGalleryTestTags.DETAIL_STATE_SUCCESS).assertIsDisplayed()
        } finally {
            gate.complete(Unit)
            core.shutdown()
            cleanupPlatformContext(platformContext)
        }
    }

    @Test
    fun clickingErrorItemTransitionsDetailSubcompositionToFailure() = runComposeUiTest {
        val platformContext = createPlatformContext()
        val tracker = GalleryRequestTracker()
        val client = createOfflineHttpClient(tracker = tracker)
        val core =
            createSampleGlideCore(
                platformContext = platformContext,
                httpClient = client,
                closeClientOnShutdown = true,
            )
        val manager = GlideRequestManager(core)
        val items = SampleFixtures.defaultCatalog()
        try {
            setContent {
                KmpGalleryApp(items = items, requestManager = manager, requestTracker = tracker)
            }

            onNodeWithTag(KmpGalleryTestTags.gridItem(SampleFixtures.ERROR_ITEM_ID)).performClick()
            onNodeWithTag(KmpGalleryTestTags.DETAIL_SCREEN).assertIsDisplayed()

            awaitGalleryUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                onAllNodesWithTag(KmpGalleryTestTags.DETAIL_STATE_FAILURE)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            onNodeWithTag(KmpGalleryTestTags.DETAIL_STATE_FAILURE).assertIsDisplayed()
            assertTrue(tracker.failedRequests > 0)
        } finally {
            core.shutdown()
            cleanupPlatformContext(platformContext)
        }
    }

    @Test
    fun trimMemoryAndClearMemoryActionsUpdateUiStatusAndEvictCache() = runComposeUiTest {
        val platformContext = createPlatformContext()
        val tracker = GalleryRequestTracker()
        val client = createOfflineHttpClient(tracker = tracker)
        val core =
            createSampleGlideCore(
                platformContext = platformContext,
                httpClient = client,
                closeClientOnShutdown = true,
            )
        val manager = GlideRequestManager(core)
        val items = listOf(SampleFixtures.defaultCatalog().first())
        try {
            setContent {
                KmpGalleryApp(items = items, requestManager = manager, requestTracker = tracker)
            }

            awaitGalleryUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) { tracker.totalRequests > 0 }

            // Open detail view and wait for load success, then navigate back so the detail
            // resource is deterministically released into core.memoryCache with zero background
            // preloads racing against clearMemory().
            onNodeWithTag(KmpGalleryTestTags.gridItem(items.first().id)).performClick()
            awaitGalleryUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                onAllNodesWithTag(KmpGalleryTestTags.DETAIL_STATE_SUCCESS)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            onNodeWithTag(KmpGalleryTestTags.DETAIL_BACK_BUTTON).performClick()
            awaitGalleryUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                core.memoryCache.currentSize > 0L
            }
            waitForIdle()
            assertTrue(
                core.memoryCache.currentSize > 0L,
                "Expected memoryCache to be populated before trim/clear",
            )

            onNodeWithTag(KmpGalleryTestTags.TRIM_MEMORY_BUTTON).performClick()
            onNodeWithTag(KmpGalleryTestTags.CACHE_ACTION_STATUS).assertTextContains("Trimmed #1")

            onNodeWithTag(KmpGalleryTestTags.CLEAR_MEMORY_BUTTON).performClick()
            onNodeWithTag(KmpGalleryTestTags.CACHE_ACTION_STATUS).assertTextContains("Cleared #1")
            onNodeWithTag(KmpGalleryTestTags.STATS_BAR)
                .assertTextContains("Mem: 0B", substring = true)
            assertEquals(0L, core.memoryCache.currentSize)
        } finally {
            core.shutdown()
            cleanupPlatformContext(platformContext)
        }
    }

    @Test
    fun composeResourcesShowcaseLoadsDrawableResourceAndRendersPlaceholders() = runComposeUiTest {
        val platformContext = createPlatformContext()
        val tracker = GalleryRequestTracker()
        val client = createOfflineHttpClient(tracker = tracker)
        val core =
            createSampleGlideCore(
                platformContext = platformContext,
                httpClient = client,
                closeClientOnShutdown = true,
            )
        val manager = GlideRequestManager(core)
        val items = SampleFixtures.defaultCatalog().take(2)
        try {
            setContent {
                KmpGalleryApp(items = items, requestManager = manager, requestTracker = tracker)
            }

            onNodeWithTag(KmpGalleryTestTags.COMPOSE_RESOURCES_CARD, useUnmergedTree = true)
                .assertIsDisplayed()
            onNodeWithTag(KmpGalleryTestTags.COMPOSE_RESOURCE_IMAGE, useUnmergedTree = true)
                .assertIsDisplayed()
            onNodeWithTag(KmpGalleryTestTags.COMPOSE_RESOURCE_DIRECT_IMAGE, useUnmergedTree = true)
                .assertIsDisplayed()

            awaitGalleryUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                onAllNodesWithTag(
                        KmpGalleryTestTags.COMPOSE_RESOURCE_STATUS,
                        useUnmergedTree = true,
                    )
                    .fetchSemanticsNodes()
                    .any { node ->
                        node.config.getOrNull(SemanticsProperties.Text)?.any {
                            it.text.contains("Loaded")
                        } == true
                    }
            }
            onNodeWithTag(KmpGalleryTestTags.COMPOSE_RESOURCE_STATUS, useUnmergedTree = true)
                .assertIsDisplayed()
                .assertTextContains("Loaded", substring = true)
        } finally {
            core.shutdown()
            cleanupPlatformContext(platformContext)
        }
    }

    @Test
    fun localInspectionModeRendersWithoutInitializingGlideCore() = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalInspectionMode provides true) {
                KmpGalleryApp(items = SampleFixtures.defaultCatalog().take(2))
            }
        }
        waitForIdle()
        onNodeWithTag(KmpGalleryTestTags.ROOT).assertIsDisplayed()
        onNodeWithTag(KmpGalleryTestTags.COMPOSE_RESOURCES_CARD, useUnmergedTree = true)
            .assertIsDisplayed()
        onNodeWithTag(KmpGalleryTestTags.GRID).assertIsDisplayed()
    }

    @Test
    fun rememberActiveGridPreloadCount_forwardsExplicitRequestManagerAndTracksReactivity() =
        runComposeUiTest {
            val (explicitContext, explicitTracker, explicitCore) = createTrackedOfflineCore()
            val (localContext, localTracker, localCore) = createTrackedOfflineCore()
            val explicitManager = GlideRequestManager(explicitCore)
            val localManager = GlideRequestManager(localCore)
            var itemsState by mutableStateOf(SampleFixtures.defaultCatalog())
            var observedPreloadCount = -1
            var hostRecompositions = 0
            try {
                setContent {
                    TrackedPreloadRegressionGrid(
                        localManager = localManager,
                        explicitManager = explicitManager,
                        items = itemsState,
                        onPreloadCount = { count ->
                            hostRecompositions++
                            observedPreloadCount = count
                        },
                    )
                }
                awaitGalleryUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                    observedPreloadCount == PRELOAD_TEST_MAX && explicitTracker.totalRequests > 0
                }
                assertEquals(0, localTracker.totalRequests)
                assertEquals(PRELOAD_TEST_MAX, observedPreloadCount)
                val recompsAfterInit = hostRecompositions

                // Scrolling across middle indices where activePreloadCount stays constant must not
                // trigger extra recompositions of the host reading activePreloadCount.
                onNodeWithTag(PRELOAD_TEST_GRID_TAG).performScrollToIndex(MID_SCROLL_INDEX)
                waitForIdle()
                assertEquals(PRELOAD_TEST_MAX, observedPreloadCount)
                assertEquals(recompsAfterInit, hostRecompositions)

                // Scrolling to the end of the grid drops ahead items to 0 reactively.
                onNodeWithTag(PRELOAD_TEST_GRID_TAG).performScrollToIndex(itemsState.lastIndex)
                awaitGalleryUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                    observedPreloadCount == 0
                }

                // Scrolling back up to an interior row preloads backward ahead of first visible,
                // then clearing items drops activePreloadCount to 0.
                onNodeWithTag(PRELOAD_TEST_GRID_TAG).performScrollToIndex(BACKWARD_SCROLL_INDEX)
                awaitGalleryUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                    observedPreloadCount == PRELOAD_TEST_MAX
                }
                itemsState = emptyList()
                waitForIdle()
                awaitGalleryUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                    observedPreloadCount == 0
                }
                assertEquals(0, localTracker.totalRequests)
            } finally {
                explicitCore.shutdown()
                localCore.shutdown()
                cleanupPlatformContext(explicitContext)
                cleanupPlatformContext(localContext)
            }
        }

    private fun createTrackedOfflineCore():
        Triple<GalleryPlatformContext, GalleryRequestTracker, com.bumptech.glide.core.GlideCore> {
        val context = createPlatformContext()
        val tracker = GalleryRequestTracker()
        val core =
            createSampleGlideCore(
                platformContext = context,
                httpClient = createOfflineHttpClient(tracker = tracker),
                closeClientOnShutdown = true,
            )
        return Triple(context, tracker, core)
    }

    @androidx.compose.runtime.Composable
    private fun TrackedPreloadRegressionGrid(
        localManager: GlideRequestManager,
        explicitManager: GlideRequestManager,
        items: List<GalleryItem>,
        onPreloadCount: (Int) -> Unit,
    ) {
        val gridState = rememberLazyGridState()
        CompositionLocalProvider(LocalGlideRequestManager provides localManager) {
            onPreloadCount(
                rememberActiveGridPreloadCount(
                    requestManager = explicitManager,
                    gridState = gridState,
                    items = items,
                    preloadSize = GlideSize(PRELOAD_TEST_PX, PRELOAD_TEST_PX),
                    maxPreload = PRELOAD_TEST_MAX,
                )
            )
            Column(modifier = Modifier.size(TEST_HOST_W_DP.dp, TEST_HOST_H_DP.dp)) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    state = gridState,
                    modifier = Modifier.fillMaxSize().testTag(PRELOAD_TEST_GRID_TAG),
                ) {
                    items(items = items, key = { it.id }) {
                        Box(modifier = Modifier.fillMaxWidth().height(TEST_CELL_H_DP.dp))
                    }
                }
            }
        }
    }

    @Test
    fun statsBarPreloadCountUpdatesReactivelyWithoutNetworkTraffic() = runComposeUiTest {
        val platformContext = createPlatformContext()
        val tracker = GalleryRequestTracker()
        val core =
            createSampleGlideCore(
                platformContext = platformContext,
                httpClient = createOfflineHttpClient(tracker = tracker),
                closeClientOnShutdown = true,
            )
        val manager = GlideRequestManager(core)
        val items = SampleFixtures.defaultCatalog().filter { it.format != SampleImageFormat.ERROR }
        try {
            // Pre-populate memory cache so initial load & scroll trigger zero network updates.
            for (item in items) {
                val result =
                    core.execute(
                        ImageRequest.builder(item.url, PlatformImage::class)
                            .config {
                                override(PRELOAD_TEST_PX, PRELOAD_TEST_PX)
                                option(
                                    CoreDownsampleStrategy.OPTION,
                                    CoreDownsampleStrategy.CENTER_OUTSIDE,
                                )
                            }
                            .build()
                    )
                if (result is GlideResult.Success) {
                    result.release()
                }
            }
            tracker.reset()

            setContent { KmpGalleryApp(items = items, requestManager = manager) }

            awaitGalleryUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                statsBarTextContains("Preload: 6")
            }
            onNodeWithTag(KmpGalleryTestTags.STATS_BAR)
                .assertTextContains("Preload: 6", substring = true)

            onNodeWithTag(KmpGalleryTestTags.GRID).performScrollToIndex(items.lastIndex)
            awaitGalleryUiCondition(timeoutMillis = WAIT_TIMEOUT_MS) {
                statsBarTextContains("Preload: 0")
            }
            onNodeWithTag(KmpGalleryTestTags.STATS_BAR)
                .assertTextContains("Preload: 0", substring = true)
            assertEquals(0, tracker.totalRequests)
        } finally {
            core.shutdown()
            cleanupPlatformContext(platformContext)
        }
    }

    private fun androidx.compose.ui.test.ComposeUiTest.statsBarTextContains(
        expected: String
    ): Boolean =
        onAllNodesWithTag(KmpGalleryTestTags.STATS_BAR).fetchSemanticsNodes().any { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.contains(expected) } ==
                true
        }

    private companion object {
        private const val WAIT_TIMEOUT_MS = 10_000L
        private const val SCROLL_TARGET_INDEX = 12
        private const val MID_SCROLL_INDEX = 4
        private const val BACKWARD_SCROLL_INDEX = 8
        private const val AHEAD_CHECK_COUNT = 8
        private const val PRELOAD_TEST_PX = 160
        private const val PRELOAD_TEST_MAX = 6
        private const val TEST_HOST_W_DP = 400
        private const val TEST_HOST_H_DP = 600
        private const val TEST_CELL_H_DP = 120
        private const val PRELOAD_TEST_GRID_TAG = "preload_regression_grid"
    }
}
