@file:OptIn(ExperimentalTestApi::class, ExperimentalGlideComposeApi::class)

package com.bumptech.glide.samples.equivalence.gallery

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.compose.GlideImage as KmpGlideImage
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.resources.ProvideGlideResourcesRequestManager
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage as LegacyGlideImage
import com.bumptech.glide.samples.equivalence.EquivalenceColors
import com.bumptech.glide.samples.equivalence.EquivalenceFixtures
import com.bumptech.glide.samples.equivalence.EquivalenceGlide
import com.bumptech.glide.samples.equivalence.EquivalencePixels
import com.bumptech.glide.samples.equivalence.EquivalencePixels.toPixelBuffer
import com.bumptech.glide.samples.equivalence.HttpFixtureResponse
import com.bumptech.glide.samples.equivalence.PixelBuffer
import com.bumptech.glide.samples.gallery.HorizontalGalleryFragment
import com.bumptech.glide.samples.gallery.MediaStoreDataSource
import com.bumptech.glide.samples.kmpgallery.AndroidGalleryPlatformContext
import com.bumptech.glide.samples.kmpgallery.GalleryRequestTracker
import com.bumptech.glide.samples.kmpgallery.KmpGalleryApp
import com.bumptech.glide.samples.kmpgallery.KmpGalleryTestTags
import com.bumptech.glide.samples.kmpgallery.SampleFixtures
import com.bumptech.glide.samples.kmpgallery.createOfflineHttpClient
import com.bumptech.glide.samples.kmpgallery.createSampleGlideCore
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toOkioPath
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Side-by-side Robolectric equivalence tests comparing `:samples:gallery` + `:integration:compose`
 * against `:samples:kmp-gallery:shared` + `:glide-compose` for `GlideImage` rendering.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GalleryGlideImageRenderingParityTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @AfterTest
    fun tearDown() {
        EquivalenceGlide.tearDownLegacyGlide(context)
    }

    @Test
    fun glideImage_quadrantPngBytes_renderIdenticalNonEmptyPixelsSideBySide() = runComposeUiTest {
        EquivalenceGlide.initLegacyGlide(context)
        val pngBytes = EquivalenceFixtures.createQuadrantPngBytes(BOX_SIZE_PX, BOX_SIZE_PX)
        val core =
            EquivalenceGlide.createKmpGlideCore(
                context,
                EquivalenceGlide.createKmpHttpClient(emptyMap()),
            )
        val kmpManager = GlideRequestManager(core)
        val legacyReady = AtomicInteger(0)
        var kmpReady by mutableStateOf(false)

        try {
            setContent {
                SideBySideImageHost(
                    legacyModel = pngBytes,
                    kmpModel = pngBytes,
                    kmpManager = kmpManager,
                    onLegacyReady = { legacyReady.incrementAndGet() },
                    onKmpSuccess = { kmpReady = true },
                )
            }
            waitUntil(timeoutMillis = GALLERY_WAIT_TIMEOUT_MS) {
                EquivalenceGlide.drainMainLooper()
                legacyReady.get() == 1 && kmpReady
            }
            waitForIdle()

            val legacyPixels = onNodeWithTag(TAG_LEGACY).captureToImage().toPixelBuffer()
            val kmpPixels = onNodeWithTag(TAG_KMP).captureToImage().toPixelBuffer()
            EquivalencePixels.assertNonEmptyPixels(legacyPixels.pixels, "legacy quadrant PNG")
            EquivalencePixels.assertNonEmptyPixels(kmpPixels.pixels, "kmp quadrant PNG")
            EquivalencePixels.assertBitmapParity(
                expected = legacyPixels,
                actual = kmpPixels,
                maxChannelDiff = PIXEL_TOLERANCE,
                label = "side-by-side quadrant PNG",
            )
            assertQuadrantCorners(kmpPixels)
        } finally {
            core.shutdownAndClearDiskCache()
        }
    }

    @Test
    fun glideImage_httpPngAndJpegFixtures_renderMatchingPixelsAcrossEngines() = runComposeUiTest {
        EquivalenceGlide.initLegacyGlide(context)
        val pngBytes = SampleFixtures.pngTealBytes
        val jpegBytes = SampleFixtures.jpegCoralBytes
        val server =
            startRouteMockServer(
                mapOf(
                    PATH_PNG to (pngBytes to "image/png"),
                    PATH_JPEG to (jpegBytes to "image/jpeg"),
                )
            )
        val pngUrl = server.url(PATH_PNG).toString()
        val jpegUrl = server.url(PATH_JPEG).toString()
        val kmpClient =
            EquivalenceGlide.createKmpHttpClient(
                routes =
                    mapOf(
                        PATH_PNG to HttpFixtureResponse(pngBytes, "image/png"),
                        PATH_JPEG to HttpFixtureResponse(jpegBytes, "image/jpeg"),
                    )
            )
        val core = EquivalenceGlide.createKmpGlideCore(context, kmpClient)
        val kmpManager = GlideRequestManager(core)
        val legacyReady = AtomicInteger(0)
        var kmpReadyCount by mutableStateOf(0)

        try {
            setContent {
                HttpFormatPairHost(
                    pngUrl = pngUrl,
                    jpegUrl = jpegUrl,
                    kmpManager = kmpManager,
                    legacyReady = legacyReady,
                    onKmpReady = { kmpReadyCount++ },
                )
            }
            waitUntil(timeoutMillis = GALLERY_WAIT_TIMEOUT_MS) {
                EquivalenceGlide.drainMainLooper()
                legacyReady.get() == 2 && kmpReadyCount == 2
            }
            waitForIdle()
            assertHttpPairParity()
        } finally {
            server.shutdown()
            core.shutdownAndClearDiskCache()
        }
    }

    @Test
    fun galleryBenchmarkFixtureFile_rendersIdenticallyInLegacyAndKmpCompose() = runComposeUiTest {
        EquivalenceGlide.initLegacyGlide(context)
        val fixtures = runBlocking {
            MediaStoreDataSource(context).loadBenchmarkFixtureData().first()
        }
        assertTrue(fixtures.isNotEmpty())
        val firstFixture = fixtures.first()
        val fixtureFile = File(requireNotNull(firstFixture.uri.path))
        val core =
            EquivalenceGlide.createKmpGlideCore(
                context,
                EquivalenceGlide.createKmpHttpClient(emptyMap()),
            )
        val kmpManager = GlideRequestManager(core)
        val legacyReady = AtomicInteger(0)
        var kmpReady by mutableStateOf(false)

        try {
            setContent {
                SideBySideImageHost(
                    legacyModel = firstFixture.uri,
                    kmpModel = fixtureFile.toOkioPath(),
                    kmpManager = kmpManager,
                    onLegacyReady = { legacyReady.incrementAndGet() },
                    onKmpSuccess = { kmpReady = true },
                )
            }
            waitUntil(timeoutMillis = GALLERY_WAIT_TIMEOUT_MS) {
                EquivalenceGlide.drainMainLooper()
                legacyReady.get() == 1 && kmpReady
            }
            waitForIdle()

            val legacyPixels = onNodeWithTag(TAG_LEGACY).captureToImage().toPixelBuffer()
            val kmpPixels = onNodeWithTag(TAG_KMP).captureToImage().toPixelBuffer()
            EquivalencePixels.assertNonEmptyPixels(legacyPixels.pixels, "legacy gallery file")
            EquivalencePixels.assertNonEmptyPixels(kmpPixels.pixels, "kmp gallery path")
            EquivalencePixels.assertGridRgbParity(
                expected = legacyPixels,
                actual = kmpPixels,
                maxChannelDiff = GRID_TOLERANCE,
                label = "gallery benchmark file parity",
            )
        } finally {
            core.shutdownAndClearDiskCache()
        }
    }

    @Test
    fun legacyGalleryDeviceMediaAndKmpGalleryApp_bothRenderNonEmptySampleItems() =
        runComposeUiTest {
            EquivalenceGlide.initLegacyGlide(context)
            val legacyItems =
                runBlocking { MediaStoreDataSource(context).loadBenchmarkFixtureData().first() }
                    .take(SAMPLE_SUBSET_COUNT)
            val legacyFragment = HorizontalGalleryFragment()
            val kmpTracker = GalleryRequestTracker()
            val kmpCore =
                createSampleGlideCore(
                    platformContext =
                        AndroidGalleryPlatformContext(
                            context = context,
                            diskCacheDirectoryName = "equiv_gallery_sample_${System.nanoTime()}",
                        ),
                    httpClient = createOfflineHttpClient(tracker = kmpTracker),
                    closeClientOnShutdown = true,
                )
            val kmpManager = GlideRequestManager(kmpCore)
            val kmpItems = SampleFixtures.defaultCatalog(count = SAMPLE_SUBSET_COUNT)

            try {
                setContent {
                    Column {
                        Box(modifier = Modifier.size(SAMPLE_HOST_W.dp, SAMPLE_HOST_H.dp)) {
                            legacyFragment.DeviceMedia(mediaStoreData = legacyItems)
                        }
                        Box(modifier = Modifier.size(SAMPLE_HOST_W.dp, SAMPLE_HOST_H.dp)) {
                            KmpGalleryApp(
                                items = kmpItems,
                                requestManager = kmpManager,
                                requestTracker = kmpTracker,
                            )
                        }
                    }
                }
                waitUntil(timeoutMillis = GALLERY_WAIT_TIMEOUT_MS) {
                    EquivalenceGlide.drainMainLooper()
                    kmpTracker.totalRequests >= SAMPLE_SUBSET_COUNT &&
                        onAllNodesWithTag(
                                KmpGalleryTestTags.gridItem(SampleFixtures.PRIMARY_PNG_ITEM_ID)
                            )
                            .fetchSemanticsNodes()
                            .isNotEmpty()
                }
                waitForIdle()
                assertSampleScreensRendered()
            } finally {
                kmpCore.shutdownAndClearDiskCache()
            }
        }

    @Composable
    private fun HttpFormatPairHost(
        pngUrl: String,
        jpegUrl: String,
        kmpManager: GlideRequestManager,
        legacyReady: AtomicInteger,
        onKmpReady: () -> Unit,
    ) {
        CompositionLocalProvider(LocalDensity provides Density(GALLERY_DENSITY_ONE)) {
            Column {
                SideBySideBoxedItem(pngUrl, FORMAT_PNG, kmpManager, legacyReady, onKmpReady)
                SideBySideBoxedItem(jpegUrl, FORMAT_JPG, kmpManager, legacyReady, onKmpReady)
            }
        }
    }

    @Composable
    private fun SideBySideBoxedItem(
        url: String,
        formatTag: String,
        kmpManager: GlideRequestManager,
        legacyReady: AtomicInteger,
        onKmpReady: () -> Unit,
    ) {
        val legacyTag = "legacy_$formatTag"
        val kmpTag = "kmp_$formatTag"
        Box(modifier = Modifier.size(SMALL_BOX_DP.dp).testTag(legacyTag)) {
            LegacyGlideImage(
                model = url,
                contentDescription = legacyTag,
                modifier = Modifier.matchParentSize(),
            ) { builder ->
                builder.addListener(legacyOutcomeListener(successCount = legacyReady))
            }
        }
        Box(modifier = Modifier.size(SMALL_BOX_DP.dp).testTag(kmpTag)) {
            KmpGlideImage(
                model = url,
                contentDescription = kmpTag,
                modifier = Modifier.matchParentSize(),
                requestManager = kmpManager,
                onSuccess = { onKmpReady() },
            )
        }
    }

    private fun androidx.compose.ui.test.ComposeUiTest.assertHttpPairParity() {
        val legacyPng = onNodeWithTag(TAG_LEGACY_PNG).captureToImage().toPixelBuffer()
        val kmpPng = onNodeWithTag(TAG_KMP_PNG).captureToImage().toPixelBuffer()
        val legacyJpg = onNodeWithTag(TAG_LEGACY_JPG).captureToImage().toPixelBuffer()
        val kmpJpg = onNodeWithTag(TAG_KMP_JPG).captureToImage().toPixelBuffer()
        EquivalencePixels.assertNonEmptyPixels(legacyPng.pixels, "legacy http PNG")
        EquivalencePixels.assertNonEmptyPixels(legacyJpg.pixels, "legacy http JPEG")
        EquivalencePixels.assertGridRgbParity(
            expected = legacyPng,
            actual = kmpPng,
            maxChannelDiff = GRID_TOLERANCE,
            label = "http PNG parity",
        )
        EquivalencePixels.assertGridRgbParity(
            expected = legacyJpg,
            actual = kmpJpg,
            maxChannelDiff = GRID_TOLERANCE,
            label = "http JPEG parity",
        )
    }

    private fun androidx.compose.ui.test.ComposeUiTest.assertSampleScreensRendered() {
        onNodeWithTag(HorizontalGalleryFragment.GALLERY_LAZY_ROW_TEST_TAG).assertIsDisplayed()
        onNodeWithTag(KmpGalleryTestTags.GRID).assertIsDisplayed()
        val legacyRowPixels =
            onNodeWithTag(HorizontalGalleryFragment.GALLERY_LAZY_ROW_TEST_TAG)
                .captureToImage()
                .toPixelBuffer()
        val kmpItemPixels =
            onNodeWithTag(KmpGalleryTestTags.gridItem(SampleFixtures.PRIMARY_PNG_ITEM_ID))
                .captureToImage()
                .toPixelBuffer()
        EquivalencePixels.assertNonEmptyPixels(legacyRowPixels.pixels, "HorizontalGalleryFragment")
        EquivalencePixels.assertNonEmptyPixels(kmpItemPixels.pixels, "KmpGalleryApp primary item")
    }

    @Composable
    private fun SideBySideImageHost(
        legacyModel: Any,
        kmpModel: Any,
        kmpManager: GlideRequestManager,
        onLegacyReady: () -> Unit,
        onKmpSuccess: () -> Unit,
    ) {
        CompositionLocalProvider(LocalDensity provides Density(GALLERY_DENSITY_ONE)) {
            ProvideGlideResourcesRequestManager(requestManager = kmpManager) {
                Column {
                    Box(modifier = Modifier.size(BOX_SIZE_PX.dp).testTag(TAG_LEGACY)) {
                        LegacyGlideImage(
                            model = legacyModel,
                            contentDescription = "legacy image",
                            modifier = Modifier.matchParentSize(),
                        ) { builder ->
                            builder.addListener(legacyOutcomeListener(onReady = onLegacyReady))
                        }
                    }
                    Box(modifier = Modifier.size(BOX_SIZE_PX.dp).testTag(TAG_KMP)) {
                        KmpGlideImage(
                            model = kmpModel,
                            contentDescription = "kmp image",
                            modifier = Modifier.matchParentSize(),
                            requestManager = kmpManager,
                            onSuccess = { onKmpSuccess() },
                        )
                    }
                }
            }
        }
    }

    private fun assertQuadrantCorners(buffer: PixelBuffer) {
        EquivalencePixels.assertColorNear(
            expectedArgb = EquivalenceColors.RED,
            actualArgb = EquivalencePixels.sampleNormalized(buffer, NORM_LOW, NORM_LOW),
            tolerance = PIXEL_TOLERANCE,
            label = "top-left red",
        )
        EquivalencePixels.assertColorNear(
            expectedArgb = EquivalenceColors.GREEN,
            actualArgb = EquivalencePixels.sampleNormalized(buffer, NORM_HIGH, NORM_LOW),
            tolerance = PIXEL_TOLERANCE,
            label = "top-right green",
        )
        EquivalencePixels.assertColorNear(
            expectedArgb = EquivalenceColors.BLUE,
            actualArgb = EquivalencePixels.sampleNormalized(buffer, NORM_LOW, NORM_HIGH),
            tolerance = PIXEL_TOLERANCE,
            label = "bottom-left blue",
        )
        EquivalencePixels.assertColorNear(
            expectedArgb = EquivalenceColors.YELLOW,
            actualArgb = EquivalencePixels.sampleNormalized(buffer, NORM_HIGH, NORM_HIGH),
            tolerance = PIXEL_TOLERANCE,
            label = "bottom-right yellow",
        )
    }

    private companion object {
        private const val BOX_SIZE_PX = 64
        private const val SMALL_BOX_DP = 16
        private const val SAMPLE_SUBSET_COUNT = 3
        private const val SAMPLE_HOST_W = 320
        private const val SAMPLE_HOST_H = 240
        private const val PIXEL_TOLERANCE = 4
        private const val GRID_TOLERANCE = 12.0
        private const val NORM_LOW = 0.25f
        private const val NORM_HIGH = 0.75f
        private const val PATH_PNG = "/sample.png"
        private const val PATH_JPEG = "/sample.jpg"
        private const val TAG_LEGACY = "legacy_image"
        private const val TAG_KMP = "kmp_image"
        private const val FORMAT_PNG = "http_png"
        private const val FORMAT_JPG = "http_jpg"
        private const val TAG_LEGACY_PNG = "legacy_http_png"
        private const val TAG_KMP_PNG = "kmp_http_png"
        private const val TAG_LEGACY_JPG = "legacy_http_jpg"
        private const val TAG_KMP_JPG = "kmp_http_jpg"
    }
}
