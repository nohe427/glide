@file:OptIn(ExperimentalTestApi::class)
@file:Suppress("TooManyFunctions")

package com.bumptech.glide.samples.kmpgiphy

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import com.bumptech.glide.compose.AnimatedImagePainter
import com.bumptech.glide.compose.GlideLifecycleStatus
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.resources.ProvideGlideResourcesRequestManager
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.samples.kmpgiphy.data.GiphyApi
import com.bumptech.glide.samples.kmpgiphy.data.GiphyGifBytes
import com.bumptech.glide.samples.kmpgiphy.data.GiphyPlatformContext
import com.bumptech.glide.samples.kmpgiphy.data.GiphyRequestTracker
import com.bumptech.glide.samples.kmpgiphy.data.GiphyResult
import com.bumptech.glide.samples.kmpgiphy.data.createGiphyGlideCore
import com.bumptech.glide.samples.kmpgiphy.data.createGiphyOfflineHttpClient
import com.bumptech.glide.samples.kmpgiphy.ui.FullscreenGifPlayer
import com.bumptech.glide.samples.kmpgiphy.ui.GiphyCacheControlsState
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal const val GIPHY_WAIT_TIMEOUT_MS: Long = 10_000L
private const val MANUAL_CLOCK_POLL_MS = 10L
private const val MANUAL_CLOCK_MAX_POLLS = 500

internal expect suspend fun ComposeUiTest.awaitGiphyUiCondition(
    timeoutMillis: Long = 10_000L,
    condition: () -> Boolean,
)

/**
 * Platform-specific lifecycle driver bridging test `start()` / `stop()` transitions to the signal
 * observed by `rememberGlideLifecycleState()` on Desktop JVM and Android Robolectric.
 */
@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
internal expect class GiphyLifecycleTestDriver(
    initialStatus: GlideLifecycleStatus = GlideLifecycleStatus.STARTED
) {
    val status: GlideLifecycleStatus

    fun setStatus(status: GlideLifecycleStatus)

    fun start()

    fun stop()

    @Composable fun ProvideLifecycle(content: @Composable () -> Unit)

    fun tearDown()
}

internal class GiphyTestHarness(
    val platformContext: GiphyPlatformContext,
    val tracker: GiphyRequestTracker,
    val core: GlideCore,
    val manager: GlideRequestManager,
    private val onCleanup: () -> Unit,
) {
    fun shutdown() {
        core.shutdown()
        onCleanup()
    }
}

internal fun createGiphyTestHarness(
    createContext: () -> GiphyPlatformContext,
    cleanupContext: (GiphyPlatformContext) -> Unit,
    httpClient: HttpClient? = null,
): GiphyTestHarness {
    val platformContext = createContext()
    val tracker = GiphyRequestTracker()
    val client = httpClient ?: createGiphyOfflineHttpClient(tracker = tracker)
    val core =
        createGiphyGlideCore(
            platformContext = platformContext,
            httpClient = client,
            closeClientOnShutdown = true,
        )
    val manager = GlideRequestManager(core)
    return GiphyTestHarness(
        platformContext = platformContext,
        tracker = tracker,
        core = core,
        manager = manager,
        onCleanup = { cleanupContext(platformContext) },
    )
}

internal fun firstValidGiphyItem(catalog: List<GiphyResult>): GiphyResult =
    catalog.first { !it.isBroken && it.id != GiphyApi.HTTP_ERROR_GIF_ID }

internal fun giphyPayloadBytesForUrl(url: String): ByteArray {
    val path = url.substringAfter("://").substringAfter('/', "")
    return assertNotNull(GiphyGifBytes.payloadForUrlPath("/$path")).first
}

internal fun createRouteGifClient(onRequest: suspend (String) -> ByteArray?): HttpClient =
    HttpClient(
        MockEngine { request ->
            val url = request.url.toString()
            val bytes = onRequest(url)
            if (bytes != null) {
                respond(
                    content = bytes,
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Image.GIF.toString()),
                )
            } else {
                respond(
                    content = "Missing test route: $url",
                    status = HttpStatusCode.NotFound,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Text.Plain.toString()),
                )
            }
        }
    )

internal fun ComposeUiTest.nodesWithTag(tag: String): List<SemanticsNode> =
    onAllNodesWithTag(tag).fetchSemanticsNodes()

internal suspend fun ComposeUiTest.awaitManualClockReady(condition: () -> Boolean) {
    var attempts = 0
    while (!condition() && attempts < MANUAL_CLOCK_MAX_POLLS) {
        mainClock.advanceTimeByFrame()
        waitForIdle()
        withContext(Dispatchers.Default) { delay(MANUAL_CLOCK_POLL_MS) }
        attempts++
    }
    assertTrue(condition(), "Timed out waiting for manual-clock condition")
}

internal fun ComposeUiTest.assertFullscreenSuccessViewsDisplayed() {
    onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS).assertIsDisplayed()
    onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATED_IMAGE).assertIsDisplayed()
    onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS)
        .assertIsDisplayed()
        .assertTextContains("Source:", substring = true)
    onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_FRAME_INDICATOR)
        .assertIsDisplayed()
        .assertTextContains("Frame ", substring = true)
}

internal fun ComposeUiTest.setFullscreenContent(
    harness: GiphyTestHarness,
    item: GiphyResult,
    clearOnStopEnabled: Boolean = true,
    lifecycleDriver: GiphyLifecycleTestDriver? = null,
    onAnimatedPainterChange: (AnimatedImagePainter?) -> Unit,
) {
    val cacheState = GiphyCacheControlsState(0L)
    setContent {
        val requestStats by harness.tracker.stats.collectAsState()
        val content: @Composable () -> Unit = {
            ProvideGlideResourcesRequestManager(
                glideCore = harness.core,
                defaultConfig = harness.manager.defaultConfig,
            ) {
                FullscreenGifPlayer(
                    item = item,
                    requestManager = harness.manager,
                    requestStats = requestStats,
                    activePreloadCount = 0,
                    clearOnStopEnabled = clearOnStopEnabled,
                    cacheState = cacheState,
                    onBack = {},
                    onAnimatedPainterChange = onAnimatedPainterChange,
                )
            }
        }
        if (lifecycleDriver != null) {
            lifecycleDriver.ProvideLifecycle(content)
        } else {
            content()
        }
    }
}
