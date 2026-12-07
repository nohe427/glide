@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.samples.kmpflickr.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import com.bumptech.glide.samples.kmpflickr.FlickrPlatformContext
import com.bumptech.glide.samples.kmpflickr.FlickrSampleClient
import com.bumptech.glide.samples.kmpflickr.api.FlickrFixtures
import com.bumptech.glide.samples.kmpflickr.api.FlickrPhoto
import com.bumptech.glide.samples.kmpflickr.api.FlickrPhotoFixture
import com.bumptech.glide.samples.kmpflickr.api.FlickrRequestTracker
import com.bumptech.glide.samples.kmpflickr.api.createOfflineFlickrMockEngine
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.request.HttpRequestData

internal const val DEFAULT_UI_WAIT_TIMEOUT_MS: Long = 10_000L
private const val COLOR_RGB_STEP = 0x050307
private const val COLOR_SECONDARY_OFFSET = 0x112233
private const val COLOR_MASK = 0xFFFFFF
private const val FARM_VALUE = "66"
private const val SERVER_BASE = 65_000
private const val ID_BASE = 700_000

internal interface FlickrUiTestDriver {
    fun createPlatformContext(): FlickrPlatformContext

    fun cleanupPlatformContext(context: FlickrPlatformContext) = Unit
}

internal data class FlickrUiScenario(
    val platformContext: FlickrPlatformContext,
    val tracker: FlickrRequestTracker,
    val client: FlickrSampleClient,
    private val ownedEngine: HttpClientEngine,
    private val driver: FlickrUiTestDriver,
) {
    fun dispose() {
        client.shutdown()
        ownedEngine.close()
        driver.cleanupPlatformContext(platformContext)
    }
}

@Suppress("LongParameterList")
internal fun createOfflineUiScenario(
    driver: FlickrUiTestDriver,
    catalog: List<FlickrPhotoFixture> = FlickrFixtures.defaultCatalog(),
    tracker: FlickrRequestTracker = FlickrRequestTracker(),
    apiDelayMillis: Long = 0L,
    thumbnailDelayMillis: Long = 0L,
    fullResDelayMillis: Long = 0L,
    simulateApiErrorOnQuery: String? = FlickrFixtures.SIMULATED_API_ERROR_QUERY,
    onBeforeResponse: (suspend (HttpRequestData) -> Unit)? = null,
): FlickrUiScenario {
    val platformContext = driver.createPlatformContext()
    val engine =
        createOfflineFlickrMockEngine(
            catalog = catalog,
            tracker = tracker,
            apiDelayMillis = apiDelayMillis,
            thumbnailDelayMillis = thumbnailDelayMillis,
            fullResDelayMillis = fullResDelayMillis,
            simulateApiErrorOnQuery = simulateApiErrorOnQuery,
            onBeforeResponse = onBeforeResponse,
        )
    val client =
        FlickrSampleClient.create(
            platformContext = platformContext,
            httpClientEngine = engine,
            tracker = tracker,
        )
    return FlickrUiScenario(
        platformContext = platformContext,
        tracker = tracker,
        client = client,
        ownedEngine = engine,
        driver = driver,
    )
}

internal fun buildLargeAirplaneCatalog(count: Int): List<FlickrPhotoFixture> =
    List(count) { index ->
        val id = (ID_BASE + index).toString()
        val primary = (index * COLOR_RGB_STEP) and COLOR_MASK
        val secondary = (primary + COLOR_SECONDARY_OFFSET) and COLOR_MASK
        FlickrPhotoFixture(
            photo =
                FlickrPhoto(
                    id = id,
                    owner = "preload-owner",
                    title = "Preload Airplane #$index",
                    server = (SERVER_BASE - index).toString(),
                    farm = FARM_VALUE,
                    secret = "sec$index",
                ),
            tags = listOf(FlickrFixtures.DEFAULT_SEARCH_TERM, "preload"),
            primaryRgb = primary,
            secondaryRgb = secondary,
        )
    }

internal fun ComposeUiTest.hasNodeWithTag(tag: String, useUnmergedTree: Boolean = false): Boolean =
    onAllNodesWithTag(tag, useUnmergedTree = useUnmergedTree).fetchSemanticsNodes().isNotEmpty()

internal fun ComposeUiTest.semanticsTextForTag(
    tag: String,
    useUnmergedTree: Boolean = false,
): String? {
    val nodes = onAllNodesWithTag(tag, useUnmergedTree = useUnmergedTree).fetchSemanticsNodes()
    val textEntries =
        nodes.firstOrNull()?.config?.getOrNull(SemanticsProperties.Text) ?: return null
    return textEntries.joinToString(separator = "") { it.text }
}

internal fun ComposeUiTest.awaitTagPresent(
    tag: String,
    useUnmergedTree: Boolean = false,
    timeoutMillis: Long = DEFAULT_UI_WAIT_TIMEOUT_MS,
) {
    waitUntil(timeoutMillis = timeoutMillis) {
        hasNodeWithTag(tag = tag, useUnmergedTree = useUnmergedTree)
    }
}

internal fun ComposeUiTest.awaitTagTextEquals(
    tag: String,
    expectedText: String,
    useUnmergedTree: Boolean = false,
    timeoutMillis: Long = DEFAULT_UI_WAIT_TIMEOUT_MS,
) {
    waitUntil(timeoutMillis = timeoutMillis) {
        semanticsTextForTag(tag = tag, useUnmergedTree = useUnmergedTree) == expectedText
    }
}

internal fun ComposeUiTest.awaitTagTextContains(
    tag: String,
    substring: String,
    useUnmergedTree: Boolean = false,
    timeoutMillis: Long = DEFAULT_UI_WAIT_TIMEOUT_MS,
) {
    waitUntil(timeoutMillis = timeoutMillis) {
        semanticsTextForTag(tag = tag, useUnmergedTree = useUnmergedTree)?.contains(substring) ==
            true
    }
}
