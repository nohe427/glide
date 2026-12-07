@file:OptIn(ExperimentalTestApi::class, ExperimentalGlideComposeApi::class)

package com.bumptech.glide.samples.equivalence.gallery

import android.content.Context
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.Glide
import com.bumptech.glide.compose.GlideImage as KmpGlideImage
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.GlideSize
import com.bumptech.glide.compose.PreloadWindowTracker
import com.bumptech.glide.compose.rememberGlideLazyListPreloader
import com.bumptech.glide.compose.rememberGlidePreloadingData as kmpRememberPreloadingData
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage as LegacyGlideImage
import com.bumptech.glide.integration.compose.rememberGlidePreloadingData as legacyRememberPreloadingData
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.samples.equivalence.EquivalenceFixtures
import com.bumptech.glide.samples.equivalence.EquivalenceGlide
import com.bumptech.glide.samples.equivalence.HttpFixtureResponse
import com.bumptech.glide.samples.equivalence.LegacyLoadOutcome
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Side-by-side Robolectric parity tests comparing `:integration:compose`'s
 * `rememberGlidePreloadingData` against `:glide-compose`'s `rememberGlidePreloadingData` and
 * `PreloadWindowTracker` (`rememberGlideLazyListPreloader`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GalleryPreloadParityTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @AfterTest
    fun tearDown() {
        EquivalenceGlide.tearDownLegacyGlide(context)
    }

    @Test
    fun rememberGlidePreloadingData_preloadsAheadWindowIntoMemoryCacheOnBothAndAdvancesOnScroll() =
        runComposeUiTest {
            EquivalenceGlide.initLegacyGlide(context)
            val itemPng =
                EquivalenceFixtures.createSolidPngBytes(PRELOAD_PX, PRELOAD_PX, AndroidColor.CYAN)
            val legacyPaths = Collections.synchronizedSet(linkedSetOf<String>())
            val trackedServer =
                startRouteMockServer(
                    routes =
                        (0 until ITEM_COUNT).associate { idx ->
                            "/item-$idx.png" to (itemPng to "image/png")
                        },
                    onRequestPath = { legacyPaths.add(it) },
                )
            val kmpPaths = Collections.synchronizedSet(linkedSetOf<String>())
            val kmpClient =
                EquivalenceGlide.createKmpHttpClient(
                    routes =
                        (0 until ITEM_COUNT).associate { idx ->
                            "/item-$idx.png" to HttpFixtureResponse(itemPng, "image/png")
                        },
                    onRequest = { url -> kmpPaths.add(url.substringAfterLast('/')) },
                )
            val kmpCore = EquivalenceGlide.createKmpGlideCore(context, kmpClient)
            val kmpManager = GlideRequestManager(kmpCore)
            val trackedUrls =
                List(ITEM_COUNT) { idx -> trackedServer.url("/item-$idx.png").toString() }

            try {
                setContent { PreloadingRowsHost(trackedUrls, kmpManager) }
                waitUntil(timeoutMillis = GALLERY_WAIT_TIMEOUT_MS) {
                    EquivalenceGlide.drainMainLooper()
                    legacyPaths.contains("/item-2.png") && kmpPaths.contains("item-2.png")
                }
                assertTrue(!legacyPaths.contains("/item-$TAIL_INDEX.png"))
                assertTrue(!kmpPaths.contains("item-$TAIL_INDEX.png"))

                onNodeWithTag(TAG_LEGACY_ROW).performScrollToIndex(SCROLL_TARGET_INDEX)
                onNodeWithTag(TAG_KMP_ROW).performScrollToIndex(SCROLL_TARGET_INDEX)
                waitUntil(timeoutMillis = GALLERY_WAIT_TIMEOUT_MS) {
                    EquivalenceGlide.drainMainLooper()
                    legacyPaths.contains("/item-$SCROLLED_AHEAD_INDEX.png") &&
                        kmpPaths.contains("item-$SCROLLED_AHEAD_INDEX.png")
                }
                assertPreloadedInMemoryCache(trackedUrls[SCROLLED_AHEAD_INDEX], kmpCore, kmpManager)
            } finally {
                trackedServer.shutdown()
                kmpCore.shutdownAndClearDiskCache()
            }
        }

    @Test
    fun preloadWindowTracker_handlesDynamicDatasetShrinkWithoutCrashingAndClearsOnDispose() =
        runComposeUiTest {
            val itemPng =
                EquivalenceFixtures.createSolidPngBytes(PRELOAD_PX, PRELOAD_PX, AndroidColor.GREEN)
            val routes =
                (0 until ITEM_COUNT).associate { idx ->
                    "/dyn-$idx.png" to HttpFixtureResponse(itemPng, "image/png")
                }
            val kmpCore =
                EquivalenceGlide.createKmpGlideCore(
                    context,
                    EquivalenceGlide.createKmpHttpClient(routes = routes),
                )
            val kmpManager = GlideRequestManager(kmpCore)
            val dynamicItems =
                mutableStateListOf<String>().apply {
                    addAll(List(ITEM_COUNT) { idx -> "https://offline.test/dyn-$idx.png" })
                }
            lateinit var tracker: PreloadWindowTracker<String>

            try {
                setContent { DynamicShrinkPreloadList(dynamicItems, kmpManager) { tracker = it } }
                waitUntil(timeoutMillis = GALLERY_WAIT_TIMEOUT_MS) {
                    tracker.activePreloadCount > 0
                }
                assertTrue(tracker.activePreloadCount <= AHEAD_COUNT)

                runOnIdle {
                    while (dynamicItems.size > SHRUNK_COUNT) {
                        dynamicItems.removeAt(dynamicItems.lastIndex)
                    }
                }
                waitForIdle()
                assertEquals(0, tracker.activePreloadCount)
            } finally {
                kmpCore.shutdownAndClearDiskCache()
            }
        }

    @Composable
    private fun DynamicShrinkPreloadList(
        dynamicItems: List<String>,
        kmpManager: GlideRequestManager,
        onTrackerCreated: (PreloadWindowTracker<String>) -> Unit,
    ) {
        val listState = rememberLazyListState()
        val tracker =
            rememberGlideLazyListPreloader(
                state = listState,
                data = dynamicItems,
                preloadSize = GlideSize(PRELOAD_PX, PRELOAD_PX),
                maxPreload = AHEAD_COUNT,
                requestManager = kmpManager,
            ) { url, builder ->
                builder.load(url)
            }
        onTrackerCreated(tracker)
        LazyRow(state = listState, modifier = Modifier.size(ROW_W_DP.dp, PRELOAD_PX.dp)) {
            items(dynamicItems.size) { idx ->
                KmpGlideImage(
                    model = dynamicItems[idx],
                    contentDescription = "dyn-$idx",
                    modifier = Modifier.size(PRELOAD_PX.dp),
                    requestManager = kmpManager,
                )
            }
        }
    }

    @Composable
    private fun PreloadingRowsHost(urls: List<String>, kmpManager: GlideRequestManager) {
        val preloadSize = Size(PRELOAD_PX.toFloat(), PRELOAD_PX.toFloat())
        CompositionLocalProvider(LocalDensity provides Density(GALLERY_DENSITY_ONE)) {
            Column {
                val legacyData =
                    legacyRememberPreloadingData(
                        data = urls,
                        preloadImageSize = preloadSize,
                        numberOfItemsToPreload = AHEAD_COUNT,
                    ) { url, builder ->
                        builder.load(url)
                    }
                LazyRow(
                    modifier = Modifier.size(ROW_W_DP.dp, PRELOAD_PX.dp).testTag(TAG_LEGACY_ROW)
                ) {
                    items(legacyData.size) { index ->
                        val (url, preloadBuilder) = legacyData[index]
                        LegacyGlideImage(
                            model = url,
                            contentDescription = "legacy-$index",
                            modifier = Modifier.size(PRELOAD_PX.dp),
                        ) {
                            it.thumbnail(preloadBuilder)
                        }
                    }
                }

                val kmpData =
                    kmpRememberPreloadingData(
                        data = urls,
                        preloadImageSize = preloadSize,
                        numberOfItemsToPreload = AHEAD_COUNT,
                        requestManager = kmpManager,
                    ) { url, builder ->
                        builder.load(url)
                    }
                LazyRow(modifier = Modifier.size(ROW_W_DP.dp, PRELOAD_PX.dp).testTag(TAG_KMP_ROW)) {
                    items(kmpData.size) { index ->
                        val (url, preloadBuilder) = kmpData[index]
                        KmpGlideImage(
                            model = url,
                            contentDescription = "kmp-$index",
                            modifier = Modifier.size(PRELOAD_PX.dp),
                            requestManager = kmpManager,
                            requestBuilderTransform = { it.thumbnail(preloadBuilder) },
                        )
                    }
                }
            }
        }
    }

    private fun assertPreloadedInMemoryCache(
        url: String,
        kmpCore: GlideCore,
        kmpManager: GlideRequestManager,
    ) {
        var legacyCacheOutcome: LegacyLoadOutcome<android.graphics.drawable.Drawable>? = null
        EquivalenceGlide.awaitCondition(
            timeoutMillis = GALLERY_WAIT_TIMEOUT_MS,
            failureMessage = "Legacy preloaded item was never committed to memory cache",
        ) {
            val attempt =
                EquivalenceGlide.awaitLegacyLoad(
                    Glide.with(context)
                        .asDrawable()
                        .load(url)
                        .diskCacheStrategy(DiskCacheStrategy.NONE)
                        .override(PRELOAD_PX, PRELOAD_PX)
                        .onlyRetrieveFromCache(true),
                    width = PRELOAD_PX,
                    height = PRELOAD_PX,
                )
            legacyCacheOutcome = attempt
            attempt.isSuccess
        }
        val legacySuccess = checkNotNull(legacyCacheOutcome)
        assertTrue(
            legacySuccess.isSuccess,
            "Legacy preloaded item missing from cache: ${legacySuccess.error}",
        )
        assertEquals(DataSource.MEMORY_CACHE, legacySuccess.dataSource)

        runBlocking {
            var kmpSource: CoreDataSource? = null
            EquivalenceGlide.awaitCondition(
                timeoutMillis = GALLERY_WAIT_TIMEOUT_MS,
                failureMessage = "KMP preloaded item was never committed to memory cache",
            ) {
                val attempt = runBlocking {
                    kmpCore.execute(
                        kmpManager
                            .load(url)
                            .diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                            .override(PRELOAD_PX, PRELOAD_PX)
                            .onlyRetrieveFromCache(true)
                            .buildImageRequest()
                    )
                }
                if (attempt is GlideResult.Success) {
                    attempt.use {
                        kmpSource = it.dataSource
                        it.dataSource == CoreDataSource.MEMORY_CACHE
                    }
                } else {
                    false
                }
            }
            assertEquals(CoreDataSource.MEMORY_CACHE, kmpSource)
        }
    }

    private companion object {
        private const val ITEM_COUNT = 20
        private const val SHRUNK_COUNT = 2
        private const val PRELOAD_PX = 48
        private const val ROW_W_DP = 96
        private const val AHEAD_COUNT = 3
        private const val TAIL_INDEX = 19
        private const val SCROLL_TARGET_INDEX = 6
        private const val SCROLLED_AHEAD_INDEX = 8
        private const val TAG_LEGACY_ROW = "legacy_preload_row"
        private const val TAG_KMP_ROW = "kmp_preload_row"
    }
}
