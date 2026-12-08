@file:OptIn(ExperimentalTestApi::class, ExperimentalWasmJsInterop::class)

package com.bumptech.glide.samples.kmpgallery

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import com.bumptech.glide.core.load.engine.cache.isCacheStorageAvailable
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import kotlin.coroutines.resume
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.runTest

class WasmGalleryLiveModeSmokeTest {
    @Test
    fun resolveWasmLiveBaseUrlResolvesHttpOriginsAndFallsBackSafely() {
        assertEquals(
            "http://localhost:9876",
            resolveWasmLiveBaseUrl("http://localhost:9876/context.html"),
        )
        assertEquals(
            "http://localhost:8080",
            resolveWasmLiveBaseUrl("http://localhost:8080/?mode=live"),
        )
        assertEquals(
            "https://example.com/gallery",
            resolveWasmLiveBaseUrl("https://example.com/gallery/index.html?mode=live"),
        )
        assertEquals("http://localhost", resolveWasmLiveBaseUrl("file:///tmp/index.html"))
        assertEquals("http://localhost", resolveWasmLiveBaseUrl(""))
    }

    @Test
    fun createPlatformHttpClientWiresRequestTrackerAcrossFetchOutcomes() = runTest {
        val originalFetch = jsSwapGlobalFetch(null)
        val tracker = GalleryRequestTracker()
        val client = createPlatformHttpClient(tracker = tracker)
        try {
            val okResp = client.get("https://live.glide.test/ok.png")
            assertEquals(HttpStatusCode.OK, okResp.status)

            val missingResp = client.get("https://live.glide.test/missing.png")
            assertEquals(HttpStatusCode.NotFound, missingResp.status)

            assertFailsWith<Throwable> { client.get("https://live.glide.test/reject.png") }

            assertEquals(EXPECTED_LIVE_TRACKED_REQUESTS, tracker.totalRequests)
            assertEquals(EXPECTED_LIVE_TRACKED_FAILURES, tracker.failedRequests)
            assertEquals(
                listOf(
                    "https://live.glide.test/ok.png",
                    "https://live.glide.test/missing.png",
                    "https://live.glide.test/reject.png",
                ),
                tracker.requestedUrls,
            )
        } finally {
            client.close()
            jsSwapGlobalFetch(originalFetch)
        }
    }

    @Test
    fun wasmGalleryRootModeToggleIsolatesCacheStorageAndLoadsLiveStaticAssets() = runComposeUiTest {
        val errorRecorder = BrowserErrorRecorder.install()
        val tracker = GalleryRequestTracker()
        val cachePrefix = "kmp-gallery-mode-isolation-${++cacheCounter}"
        val offlineBucket = wasmCacheNameForMode(GalleryLaunchMode.OFFLINE.queryValue, cachePrefix)
        val liveBucket = wasmCacheNameForMode(GalleryLaunchMode.LIVE.queryValue, cachePrefix)
        jsDeleteCacheBucket(offlineBucket)
        jsDeleteCacheBucket(liveBucket)
        try {
            setContent {
                WasmGalleryRoot(
                    initialMode = GalleryLaunchMode.OFFLINE,
                    cacheNamePrefix = cachePrefix,
                    requestTracker = tracker,
                )
            }
            onNodeWithTag(WasmGalleryTestTags.MODE_STATUS)
                .assertTextContains("Offline MockEngine", substring = true)
            awaitPollingCondition(pollTick = { waitForIdle() }) { tracker.totalRequests > 0 }
            assertTrue(tracker.requestedUrls.all { it.startsWith(SampleFixtures.OFFLINE_HOST) })
            if (isCacheStorageAvailable()) {
                awaitCacheBucketExists(offlineBucket)
                assertFalse(jsCacheBucketExists(liveBucket))
            }

            // Open detail view in Offline mode so mode switch verifies selection reset cleanly.
            verifyDetailSubcompositionNavigation(SampleFixtures.PRIMARY_PNG_ITEM_ID)
            onNodeWithTag(KmpGalleryTestTags.gridItem(SampleFixtures.PRIMARY_PNG_ITEM_ID))
                .performClick()
            onNodeWithTag(KmpGalleryTestTags.DETAIL_SCREEN).assertIsDisplayed()

            onNodeWithTag(WasmGalleryTestTags.MODE_TOGGLE_BUTTON).performClick()
            onNodeWithTag(WasmGalleryTestTags.MODE_STATUS)
                .assertTextContains("Live Ktor Fetch", substring = true)
            onNodeWithTag(KmpGalleryTestTags.GRID).assertIsDisplayed()
            verifyLiveModeFetchAndBuckets(tracker, offlineBucket, liveBucket)
            errorRecorder.assertZeroErrors()
        } finally {
            jsDeleteCacheBucket(offlineBucket)
            jsDeleteCacheBucket(liveBucket)
            errorRecorder.restore()
        }
    }

    @Test
    fun wasmGalleryRootDirectLiveLaunchLoadsAndTracksAndCanSwitchToOffline() = runComposeUiTest {
        val errorRecorder = BrowserErrorRecorder.install()
        val tracker = GalleryRequestTracker()
        val cachePrefix = "kmp-gallery-direct-live-${++cacheCounter}"
        val offlineBucket = wasmCacheNameForMode(GalleryLaunchMode.OFFLINE.queryValue, cachePrefix)
        val liveBucket = wasmCacheNameForMode(GalleryLaunchMode.LIVE.queryValue, cachePrefix)
        jsDeleteCacheBucket(offlineBucket)
        jsDeleteCacheBucket(liveBucket)
        try {
            setContent {
                WasmGalleryRoot(
                    initialMode = GalleryLaunchMode.LIVE,
                    cacheNamePrefix = cachePrefix,
                    requestTracker = tracker,
                )
            }
            onNodeWithTag(WasmGalleryTestTags.MODE_STATUS)
                .assertTextContains("Live Ktor Fetch", substring = true)
            awaitPollingCondition(pollTick = { waitForIdle() }) {
                tracker.totalRequests > 0 &&
                    tracker.requestedUrls.any { it.contains("/live-assets/") }
            }
            assertTrue(tracker.requestedUrls.none { it.contains(SampleFixtures.OFFLINE_HOST) })

            onNodeWithTag(WasmGalleryTestTags.MODE_TOGGLE_BUTTON).performClick()
            onNodeWithTag(WasmGalleryTestTags.MODE_STATUS)
                .assertTextContains("Offline MockEngine", substring = true)
            awaitPollingCondition(pollTick = { waitForIdle() }) {
                tracker.totalRequests > 0 &&
                    tracker.requestedUrls.any { it.startsWith(SampleFixtures.OFFLINE_HOST) }
            }
            assertTrue(tracker.requestedUrls.all { it.startsWith(SampleFixtures.OFFLINE_HOST) })
            errorRecorder.assertZeroErrors()
        } finally {
            jsDeleteCacheBucket(offlineBucket)
            jsDeleteCacheBucket(liveBucket)
            errorRecorder.restore()
        }
    }

    private suspend fun ComposeUiTest.verifyLiveModeFetchAndBuckets(
        tracker: GalleryRequestTracker,
        offlineBucket: String,
        liveBucket: String,
    ) {
        awaitPollingCondition(pollTick = { waitForIdle() }) {
            tracker.totalRequests > 0 && tracker.requestedUrls.any { it.contains("/live-assets/") }
        }
        assertTrue(tracker.requestedUrls.none { it.contains(SampleFixtures.OFFLINE_HOST) })
        onNodeWithTag(KmpGalleryTestTags.STATS_BAR)
            .assertTextContains("Requests: ${tracker.totalRequests}", substring = true)

        verifyDetailSubcompositionNavigation(SampleFixtures.PRIMARY_PNG_ITEM_ID)
        verifyDetailSubcompositionNavigation(SampleFixtures.ANIMATED_GIF_ITEM_ID)

        onNodeWithTag(KmpGalleryTestTags.gridItem(SampleFixtures.ERROR_ITEM_ID)).performClick()
        awaitPollingCondition(pollTick = { waitForIdle() }) {
            onAllNodesWithTag(KmpGalleryTestTags.DETAIL_STATE_FAILURE)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        onNodeWithTag(KmpGalleryTestTags.DETAIL_STATE_FAILURE).assertIsDisplayed()
        assertTrue(tracker.failedRequests > 0, "Expected live HTTP 404 to be tracked")
        onNodeWithTag(KmpGalleryTestTags.DETAIL_BACK_BUTTON).performClick()

        if (isCacheStorageAvailable()) {
            awaitCacheBucketExists(liveBucket)
            assertTrue(jsCacheBucketExists(offlineBucket), "Expected offline cache bucket")
            assertTrue(jsCacheBucketExists(liveBucket), "Expected isolated live cache bucket")
            assertFalse(offlineBucket == liveBucket)
        }
    }

    private companion object {
        private var cacheCounter: Int = 0
        private const val EXPECTED_LIVE_TRACKED_REQUESTS = 3
        private const val EXPECTED_LIVE_TRACKED_FAILURES = 2
    }
}

private const val CACHE_POLL_MS = 16

private fun jsSwapGlobalFetch(restoreFetch: JsAny?): JsAny? =
    js(
        """(() => {
        if (restoreFetch != null) {
            globalThis.fetch = restoreFetch;
            return null;
        }
        const prev = globalThis.fetch;
        globalThis.fetch = function(input) {
            const url = typeof input === 'string' ?
                input :
                (input && input.url ? input.url : String(input));
            if (url.indexOf('/reject.png') >= 0) {
                return Promise.reject(new TypeError('Simulated network rejection'));
            }
            if (url.indexOf('/missing.png') >= 0) {
                return Promise.resolve(
                    new Response('missing', { status: 404, statusText: 'Not Found' })
                );
            }
            return Promise.resolve(
                new Response(new Uint8Array([1, 2, 3, 4]), { status: 200, statusText: 'OK' })
            );
        };
        return prev;
    })()"""
    )

private suspend fun awaitCacheBucketExists(
    name: String,
    timeoutMillis: Long = BROWSER_UI_TIMEOUT_MS,
) {
    val startMs = jsEpochNowMs()
    while (!jsCacheBucketExists(name)) {
        val elapsed = jsEpochNowMs() - startMs
        check(elapsed < timeoutMillis) {
            "Timed out after $timeoutMillis ms waiting for CacheStorage bucket '$name'"
        }
        awaitBrowserDelayMs(CACHE_POLL_MS)
    }
}

private suspend fun jsCacheBucketExists(name: String): Boolean {
    if (!isCacheStorageAvailable()) {
        return false
    }
    return suspendCancellableCoroutine { continuation ->
        jsCheckCacheHas(name) { exists ->
            if (continuation.isActive) {
                continuation.resume(exists)
            }
        }
    }
}

private fun jsCheckCacheHas(name: String, onDone: (Boolean) -> Unit): Unit =
    js(
        """{
        globalThis.caches.has(name).then(
            function(result) { onDone(Boolean(result)); },
            function() { onDone(false); }
        );
    }"""
    )

private fun jsDeleteCacheBucket(name: String): Unit =
    js(
        """{
        if (typeof globalThis.caches !== 'undefined' && typeof globalThis.caches.delete === 'function') {
            globalThis.caches.delete(name);
        }
    }"""
    )
