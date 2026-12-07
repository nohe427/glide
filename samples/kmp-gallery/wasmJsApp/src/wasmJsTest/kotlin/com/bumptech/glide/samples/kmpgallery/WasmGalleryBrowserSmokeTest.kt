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
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.WasmPlatformImage
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.CoreGifHeaderParser
import com.bumptech.glide.core.gifdecoder.WasmGifImageAdapter
import com.bumptech.glide.core.load.CoreDataSource
import kotlin.coroutines.resume
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.browser.document
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.runTest
import org.w3c.dom.HTMLElement

class WasmGalleryBrowserSmokeTest {
    @Test
    fun queryParameterParsingSelectsOfflineAndLiveModes() {
        assertEquals(GalleryLaunchMode.OFFLINE, parseGalleryLaunchMode(""))
        assertEquals(GalleryLaunchMode.OFFLINE, parseGalleryLaunchMode("?mode=offline"))
        assertEquals(GalleryLaunchMode.OFFLINE, parseGalleryLaunchMode("?foo=1&MODE=OFFLINE"))
        assertEquals(GalleryLaunchMode.LIVE, parseGalleryLaunchMode("?mode=live"))
        assertEquals(GalleryLaunchMode.LIVE, parseGalleryLaunchMode("?foo=bar&mode=LIVE"))
    }

    @Test
    fun composeViewportMountsCanvasInsideDocumentBodyWithZeroBrowserErrors() = runTest {
        val errorRecorder = BrowserErrorRecorder.install()
        val container = document.createElement("div") as HTMLElement
        container.id = "wasm-gallery-viewport-smoke"
        container.style.width = "800px"
        container.style.height = "600px"
        val body = requireNotNull(document.body) { "document.body missing in browser test" }
        body.appendChild(container)
        try {
            mountGalleryViewport(
                viewportContainer = container,
                initialMode = GalleryLaunchMode.OFFLINE,
            )
            awaitBrowserCondition(timeoutMillis = BROWSER_WAIT_TIMEOUT_MS) {
                jsHasMountedCanvasWithSize(container)
            }
            // Allow initial ComposeViewport frame and Skiko WASM draw pass to run.
            awaitBrowserAnimationFrames(FRAME_SETTLE_COUNT)
            assertTrue(
                jsHasMountedCanvasWithSize(container),
                "Expected ComposeViewport to mount a non-empty <canvas> inside shadow DOM",
            )
            errorRecorder.assertZeroErrors()
        } finally {
            container.remove()
            errorRecorder.restore()
        }
    }

    @Test
    fun offlineGalleryLoadsGridSubcompositionAnimatedGifAndClearMemoryWithZeroErrors() =
        runComposeUiTest {
            val errorRecorder = BrowserErrorRecorder.install()
            val tracker = GalleryRequestTracker()
            val items = SampleFixtures.defaultCatalog()
            val offlineClient = createOfflineHttpClient(tracker = tracker)
            val core =
                createSampleGlideCore(
                    platformContext =
                        WasmGalleryPlatformContext(
                            cacheName = "kmp-gallery-wasm-app-test-${++cacheCounter}"
                        ),
                    httpClient = offlineClient,
                    closeClientOnShutdown = true,
                )
            val manager = GlideRequestManager(core)
            try {
                setContent {
                    KmpGalleryApp(items = items, requestManager = manager, requestTracker = tracker)
                }

                onNodeWithTag(KmpGalleryTestTags.ROOT).assertIsDisplayed()
                onNodeWithTag(KmpGalleryTestTags.GRID).assertIsDisplayed()
                onNodeWithTag(KmpGalleryTestTags.gridItem(SampleFixtures.PRIMARY_PNG_ITEM_ID))
                    .assertIsDisplayed()
                onNodeWithTag(
                        KmpGalleryTestTags.animatedBadge(SampleFixtures.ANIMATED_GIF_ITEM_ID),
                        useUnmergedTree = true,
                    )
                    .assertIsDisplayed()

                awaitUiCondition { tracker.totalRequests > 0 }
                verifyComposeResourcesShowcaseLoaded()
                verifyDetailSubcompositionNavigation(SampleFixtures.PRIMARY_PNG_ITEM_ID)
                verifyDetailSubcompositionNavigation(SampleFixtures.ANIMATED_GIF_ITEM_ID)
                verifyClearMemoryAction(core)

                errorRecorder.assertZeroErrors()
            } finally {
                core.clearDiskCache()
                core.shutdown()
                errorRecorder.restore()
            }
        }

    private suspend fun ComposeUiTest.verifyComposeResourcesShowcaseLoaded() {
        onNodeWithTag(KmpGalleryTestTags.COMPOSE_RESOURCES_CARD).assertIsDisplayed()
        onNodeWithTag(KmpGalleryTestTags.COMPOSE_RESOURCE_IMAGE).assertIsDisplayed()
        onNodeWithTag(KmpGalleryTestTags.COMPOSE_RESOURCE_DIRECT_IMAGE).assertIsDisplayed()
        awaitUiCondition {
            onNodeWithTag(KmpGalleryTestTags.COMPOSE_RESOURCE_STATUS)
                .fetchSemanticsNode()
                .config
                .let { cfg -> cfg.toString().contains("Compose Res: Loaded") }
        }
        onNodeWithTag(KmpGalleryTestTags.COMPOSE_RESOURCE_STATUS)
            .assertTextContains("Compose Res: Loaded", substring = true)
    }

    private suspend fun ComposeUiTest.verifyDetailSubcompositionNavigation(itemId: String) {
        onNodeWithTag(KmpGalleryTestTags.gridItem(itemId)).performClick()
        onNodeWithTag(KmpGalleryTestTags.DETAIL_SCREEN).assertIsDisplayed()
        onNodeWithTag(KmpGalleryTestTags.DETAIL_SUBCOMPOSITION).assertIsDisplayed()
        awaitUiCondition {
            onAllNodesWithTag(KmpGalleryTestTags.DETAIL_STATE_SUCCESS)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        onNodeWithTag(KmpGalleryTestTags.DETAIL_STATE_SUCCESS).assertIsDisplayed()
        onNodeWithTag(KmpGalleryTestTags.DETAIL_BACK_BUTTON).performClick()
        onNodeWithTag(KmpGalleryTestTags.GRID).assertIsDisplayed()
    }

    private suspend fun ComposeUiTest.verifyClearMemoryAction(core: GlideCore) {
        awaitUiCondition { core.memoryCache.currentSize > 0L }
        onNodeWithTag(KmpGalleryTestTags.CLEAR_MEMORY_BUTTON).performClick()
        onNodeWithTag(KmpGalleryTestTags.CACHE_ACTION_STATUS).assertTextContains("Cleared #1")
        onNodeWithTag(KmpGalleryTestTags.STATS_BAR).assertTextContains("Mem: 0B", substring = true)
        assertEquals(0L, core.memoryCache.currentSize)
    }

    @Test
    fun wasmImagePipelineDecodesEmbeddedPngJpegAndAnimatedGifInBrowser() = runTest {
        val errorRecorder = BrowserErrorRecorder.install()
        val tracker = GalleryRequestTracker()
        val offlineClient = createOfflineHttpClient(tracker = tracker)
        val core =
            createSampleGlideCore(
                platformContext =
                    WasmGalleryPlatformContext(
                        cacheName = "kmp-gallery-wasm-app-test-${++cacheCounter}"
                    ),
                httpClient = offlineClient,
                closeClientOnShutdown = true,
            )
        try {
            val catalog = SampleFixtures.defaultCatalog()
            val targetIds =
                listOf(
                    SampleFixtures.PRIMARY_PNG_ITEM_ID,
                    SampleFixtures.PRIMARY_JPEG_ITEM_ID,
                    SampleFixtures.ANIMATED_GIF_ITEM_ID,
                )
            for (itemId in targetIds) {
                val item = catalog.first { it.id == itemId }
                val request = ImageRequest(model = item.url, transcodeClass = PlatformImage::class)
                val firstResult = core.execute(request)
                val firstSuccess = assertIs<GlideResult.Success<PlatformImage>>(firstResult)
                firstSuccess.use {
                    val wasmImage = assertIs<WasmPlatformImage>(it.value)
                    assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, wasmImage.width)
                    assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, wasmImage.height)
                    assertEquals(CoreDataSource.REMOTE, it.dataSource)
                }

                val cachedResult = core.execute(request)
                val cachedSuccess = assertIs<GlideResult.Success<PlatformImage>>(cachedResult)
                cachedSuccess.use { assertEquals(CoreDataSource.MEMORY_CACHE, it.dataSource) }
            }
            assertEquals(targetIds.size, tracker.totalRequests)
            verifyMultiFrameGifDecodingInBrowser()
            errorRecorder.assertZeroErrors()
        } finally {
            core.clearDiskCache()
            core.shutdown()
            errorRecorder.restore()
        }
    }

    private fun verifyMultiFrameGifDecodingInBrowser() {
        val gifBytes = SampleFixtures.animatedGifBytes
        val header = CoreGifHeaderParser().setData(gifBytes).parseHeader()
        assertEquals(CoreGifDecoder.STATUS_OK, header.status)
        assertEquals(SampleFixtures.ANIMATED_GIF_FRAME_COUNT, header.frameCount)
        val decoder = CoreGifDecoder(header = header, rawData = gifBytes)
        try {
            repeat(SampleFixtures.ANIMATED_GIF_FRAME_COUNT) {
                decoder.advance()
                val frameImage = WasmGifImageAdapter.decodeNextFrame(decoder)
                assertTrue(frameImage != null, "Expected decoded GIF frame")
                assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, frameImage.width)
                assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, frameImage.height)
                frameImage.recycle()
            }
        } finally {
            decoder.clear()
        }
    }

    private suspend fun ComposeUiTest.awaitUiCondition(
        timeoutMillis: Long = BROWSER_WAIT_TIMEOUT_MS,
        condition: () -> Boolean,
    ) {
        val startMs = jsEpochNowMs()
        while (!condition()) {
            waitForIdle()
            if (condition()) {
                return
            }
            val elapsed = jsEpochNowMs() - startMs
            check(elapsed < timeoutMillis) {
                "Timed out after $timeoutMillis ms waiting for browser UI condition"
            }
            awaitBrowserDelayMs(POLL_INTERVAL_MS)
        }
    }

    private suspend fun awaitBrowserCondition(
        timeoutMillis: Long = BROWSER_WAIT_TIMEOUT_MS,
        condition: () -> Boolean,
    ) {
        val startMs = jsEpochNowMs()
        while (!condition()) {
            val elapsed = jsEpochNowMs() - startMs
            check(elapsed < timeoutMillis) {
                "Timed out after $timeoutMillis ms waiting for browser DOM condition"
            }
            awaitBrowserDelayMs(POLL_INTERVAL_MS)
        }
    }

    private companion object {
        private var cacheCounter: Int = 0
        private const val BROWSER_WAIT_TIMEOUT_MS = 10_000L
        private const val POLL_INTERVAL_MS = 16
        private const val FRAME_SETTLE_COUNT = 3
    }
}

private class BrowserErrorRecorder private constructor(private val state: JsAny) {
    fun assertZeroErrors() {
        val count = jsErrorCount(state)
        if (count > 0) {
            val joined = jsErrorSummary(state)
            throw AssertionError("Expected zero browser/WASM console errors, saw $count:\n$joined")
        }
    }

    fun restore() {
        jsRestoreBrowserErrorRecorder(state)
    }

    companion object {
        fun install(): BrowserErrorRecorder = BrowserErrorRecorder(jsInstallBrowserErrorRecorder())
    }
}

private suspend fun awaitBrowserDelayMs(ms: Int) {
    suspendCancellableCoroutine { continuation ->
        jsScheduleTimeout(ms) {
            if (continuation.isActive) {
                continuation.resume(Unit)
            }
        }
    }
}

private suspend fun awaitBrowserAnimationFrames(count: Int) {
    repeat(count) {
        suspendCancellableCoroutine { continuation ->
            jsRequestAnimationFrame {
                if (continuation.isActive) {
                    continuation.resume(Unit)
                }
            }
        }
    }
}

private fun jsEpochNowMs(): Double = js("Date.now()")

private fun jsScheduleTimeout(ms: Int, action: () -> Unit): Unit =
    js("{ globalThis.setTimeout(action, ms); }")

private fun jsRequestAnimationFrame(action: () -> Unit): Unit =
    js(
        "{ if (typeof globalThis.requestAnimationFrame === 'function') { " +
            "globalThis.requestAnimationFrame(function() { action(); }); " +
            "} else { globalThis.setTimeout(action, 16); } }"
    )

private fun jsInstallBrowserErrorRecorder(): JsAny =
    js(
        """(() => {
            const errors = [];
            const origConsoleError = console.error;
            const onError = (ev) => {
                const msg = ev && (ev.message || (ev.error && ev.error.message)) || String(ev);
                errors.push('window.error: ' + msg);
            };
            const onRejection = (ev) => {
                const reason = ev && ev.reason;
                const msg = reason && reason.message ? reason.message : String(reason);
                errors.push('unhandledrejection: ' + msg);
            };
            const knownDeprecation =
                'Accessing `memory` via `wasmExports` is deprecated';
            console.error = function(...args) {
                const msg = args.map((a) => String(a)).join(' ');
                if (!msg.includes(knownDeprecation)) {
                    errors.push('console.error: ' + msg);
                }
                return origConsoleError.apply(console, args);
            };
            window.addEventListener('error', onError);
            window.addEventListener('unhandledrejection', onRejection);
            return { errors, origConsoleError, onError, onRejection };
        })()"""
    )

private fun jsErrorCount(state: JsAny): Int = js("state.errors.length | 0")

private fun jsErrorSummary(state: JsAny): String = js("state.errors.join('\\n')")

private fun jsRestoreBrowserErrorRecorder(state: JsAny): Unit =
    js(
        """{
            console.error = state.origConsoleError;
            window.removeEventListener('error', state.onError);
            window.removeEventListener('unhandledrejection', state.onRejection);
        }"""
    )

private fun jsHasMountedCanvasWithSize(container: HTMLElement): Boolean =
    js(
        """(() => {
            const checkNode = (root) => {
                if (!root) return false;
                if (typeof root.querySelectorAll === 'function') {
                    const direct = root.querySelectorAll('canvas');
                    for (let i = 0; i < direct.length; i++) {
                        if (direct[i].width > 0 && direct[i].height > 0) return true;
                    }
                    const children = root.querySelectorAll('*');
                    for (let i = 0; i < children.length; i++) {
                        if (children[i].shadowRoot && checkNode(children[i].shadowRoot)) {
                            return true;
                        }
                    }
                }
                return false;
            };
            return Boolean(checkNode(container) || (container.shadowRoot && checkNode(container.shadowRoot)));
        })()"""
    )
