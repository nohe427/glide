package com.bumptech.glide.samples.kmpgallery

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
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
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.CoreGifHeaderParser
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
import kotlin.test.Test
import kotlin.test.assertEquals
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

    private companion object {
        private val PNG_HEADER_BYTES =
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        private const val JPEG_SOI_FIRST: Byte = 0xFF.toByte()
        private const val JPEG_SOI_SECOND: Byte = 0xD8.toByte()
        private const val JPEG_MIN_BYTES = 16
        private const val EXPECTED_FOUR_REQUESTS = 4
    }
}

/**
 * Shared offline Compose Multiplatform UI test suite executed across Desktop JVM (`desktopTest`),
 * Android host tests (`androidHostTest` under Robolectric), and WasmJs Chromium (`wasmJsTest`).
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

    private companion object {
        private const val WAIT_TIMEOUT_MS = 10_000L
        private const val SCROLL_TARGET_INDEX = 12
        private const val AHEAD_CHECK_COUNT = 8
    }
}
