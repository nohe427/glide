package com.bumptech.glide.samples.equivalence.giphy

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.Glide
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOption
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.data.DataFetcher
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.ModelLoader
import com.bumptech.glide.load.model.MultiModelLoaderFactory
import com.bumptech.glide.load.resource.gif.GifDrawable
import com.bumptech.glide.request.target.Target
import com.bumptech.glide.samples.equivalence.EquivalenceGlide
import com.bumptech.glide.samples.equivalence.EquivalencePixels
import com.bumptech.glide.samples.equivalence.EquivalencePixels.asAndroidBitmap
import com.bumptech.glide.samples.equivalence.EquivalencePixels.toPixelBuffer
import com.bumptech.glide.samples.equivalence.HttpFixtureResponse
import com.bumptech.glide.samples.giphy.Api
import com.bumptech.glide.samples.giphy.GiphyModelLoader as LegacyGiphyModelLoader
import com.bumptech.glide.samples.kmpgiphy.data.GiphyApi
import com.bumptech.glide.samples.kmpgiphy.data.GiphyGifBytes
import com.bumptech.glide.samples.kmpgiphy.data.GiphyImage
import com.bumptech.glide.samples.kmpgiphy.data.GiphyModelLoader as KmpGiphyModelLoader
import com.bumptech.glide.samples.kmpgiphy.data.GiphyResult
import com.bumptech.glide.samples.kmpgiphy.data.GiphySearchResult
import com.bumptech.glide.samples.kmpgiphy.data.GiphyUrlSet
import com.bumptech.glide.util.pool.FactoryPools
import java.io.InputStream
import java.io.Reader
import java.io.StringReader
import java.lang.reflect.InvocationTargetException
import kotlin.reflect.KClass
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import okio.BufferedSource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Side-by-side Robolectric equivalence tests comparing legacy `:samples:giphy` ([Api],
 * [LegacyGiphyModelLoader]) against KMP `:samples:kmp-giphy:shared` ([GiphyApi], [GiphyResult],
 * [KmpGiphyModelLoader]) on identical Giphy JSON payloads and HTTP fixtures.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GiphyModelLoaderAndJsonEquivalenceTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @AfterTest
    fun tearDown() {
        EquivalenceGlide.tearDownLegacyGlide(context)
    }

    /**
     * Verifies field-for-field model equality and cache-key `equals`/`hashCode` parity between
     * legacy [Api.parseSearchResult] (`Api.GifResult`) and KMP [GiphyResult] / [GiphyUrlSet].
     *
     * `:samples:kmp-giphy` is an offline fixture-backed sample without a runtime JSON parser
     * ([GiphyApi.defaultTrendingCatalog]), so KMP models are constructed directly rather than
     * deserialized through a test-local DTO, while legacy parsing is exercised via
     * `Api.parseSearchResult`.
     */
    @Test
    fun giphyJsonParsing_producesEquivalentModelsAndCacheKeys() {
        val baseUrl = "https://media.giphy.test"
        val searchJson = GiphySampleFixtures.buildSampleSearchJson(baseUrl = baseUrl)
        val legacySearchResult = LegacyGiphyBridge.parseSearchResult(searchJson)
        val legacyData = assertNotNull(legacySearchResult.data)
        assertEquals(EXPECTED_JSON_ITEMS, legacyData.size)

        val kmpSearchResult =
            GiphySearchResult(data = GiphySampleFixtures.buildSampleKmpItems(baseUrl = baseUrl))
        assertEquals(legacyData.size, kmpSearchResult.data.size)

        val legacyLoader = GiphyLoaderTestRunner.createLegacyGiphyLoader()
        val kmpLoader = GiphyLoaderTestRunner.createKmpGiphyLoader()
        for (index in legacyData.indices) {
            val legacyItem = legacyData[index]
            val kmpItem = kmpSearchResult.data[index]
            assertEquals(legacyItem.id, kmpItem.id)
            assertEquals(
                LegacyGiphyBridge.toGiphyUrlSet(legacyItem),
                kmpItem.images,
                "Mapped image URLs/dimensions mismatch at index=$index",
            )
            assertEquals(
                GiphyLoaderTestRunner.selectLegacyUrl(
                    legacyLoader,
                    legacyItem,
                    WIDE_TARGET_W,
                    WIDE_TARGET_H,
                ),
                GiphyLoaderTestRunner.selectKmpUrl(
                    kmpLoader,
                    kmpItem,
                    WIDE_TARGET_W,
                    WIDE_TARGET_H,
                ),
                "ModelLoader buildLoadData sourceKey mismatch at index=$index",
            )
        }

        assertCacheKeyAndMutationParity(
            searchJson = searchJson,
            baseUrl = baseUrl,
            legacyFirst = legacyData[0],
            legacySecond = legacyData[1],
            kmpFirst = kmpSearchResult.data[0],
            kmpSecond = kmpSearchResult.data[1],
        )
    }

    private fun assertCacheKeyAndMutationParity(
        searchJson: String,
        baseUrl: String,
        legacyFirst: Api.GifResult,
        legacySecond: Api.GifResult,
        kmpFirst: GiphyResult,
        kmpSecond: GiphyResult,
    ) {
        // Cache-key equality: identical id + images must produce equal models and hashCodes.
        val legacyReparsed = LegacyGiphyBridge.parseSearchResult(searchJson).data[0]
        assertEquals(legacyFirst, legacyReparsed)
        assertEquals(legacyFirst.hashCode(), legacyReparsed.hashCode())
        assertNotEquals(legacyFirst, legacySecond)

        val kmpSameKeyDifferentMeta =
            GiphyResult(
                id = kmpFirst.id,
                title = "Mutated display title",
                tags = listOf("different-tag"),
                images = kmpFirst.images.copy(),
                isBroken = true,
            )
        assertEquals(kmpFirst, kmpSameKeyDifferentMeta)
        assertEquals(kmpFirst.hashCode(), kmpSameKeyDifferentMeta.hashCode())
        assertNotEquals(kmpFirst, kmpSecond)

        // Single-field mutations (id, url, width, height) must break equality on both models.
        val mutatedKmpVariants =
            listOf(
                kmpFirst.copyWith(id = "item-0-other"),
                kmpFirst.copyWith(
                    original = kmpFirst.images.original.copy(url = "$baseUrl/item-0/other.gif")
                ),
                kmpFirst.copyWith(
                    fixedWidth =
                        kmpFirst.images.fixedWidth.copy(
                            width = kmpFirst.images.fixedWidth.width + 1
                        )
                ),
                kmpFirst.copyWith(
                    fixedHeight =
                        kmpFirst.images.fixedHeight.copy(
                            height = kmpFirst.images.fixedHeight.height + 1
                        )
                ),
            )
        for (mutatedKmp in mutatedKmpVariants) {
            assertNotEquals(kmpFirst, mutatedKmp)
            val mutatedLegacy =
                LegacyGiphyBridge.parseGifResult(
                    GiphySampleFixtures.buildSingleItemJson(mutatedKmp)
                )
            assertNotEquals(legacyFirst, mutatedLegacy)
        }
    }

    @Test
    fun sizeBucketUrlSelection_matchesAcrossWideTallTieAndFallbackTargets() {
        val baseUrl = "https://media.giphy.test"
        val json = GiphySampleFixtures.buildSampleSearchJson(baseUrl = baseUrl)
        val legacyModels = LegacyGiphyBridge.parseSearchResult(json).data
        val kmpModels = GiphySampleFixtures.buildSampleKmpItems(baseUrl = baseUrl)

        val legacyLoader = GiphyLoaderTestRunner.createLegacyGiphyLoader()
        val kmpLoader = GiphyLoaderTestRunner.createKmpGiphyLoader()

        // Item 0: fixed_width=200x100, fixed_height=100x200, original=400x300
        val legacyPrimary = legacyModels[0]
        val kmpPrimary = kmpModels[0]
        assertTrue(legacyLoader.handles(legacyPrimary))
        assertTrue(kmpLoader.loader.handles(kmpPrimary))

        val forwardedOptions =
            CoreOptions().set(CoreOption.memory("equiv.test.marker", "marker"), "value")
        assertPositiveTargetsParity(
            legacyPrimary = legacyPrimary,
            kmpPrimary = kmpPrimary,
            legacyLoader = legacyLoader,
            kmpLoader = kmpLoader,
            forwardedOptions = forwardedOptions,
        )

        // Verify expected bucket choices explicitly.
        assertEquals(
            "$baseUrl/item-0/fixed_width.gif",
            GiphyLoaderTestRunner.selectKmpUrl(kmpLoader, kmpPrimary, WIDE_TARGET_W, WIDE_TARGET_H),
        )
        assertEquals(
            "$baseUrl/item-0/fixed_height.gif",
            GiphyLoaderTestRunner.selectKmpUrl(kmpLoader, kmpPrimary, TALL_TARGET_W, TALL_TARGET_H),
        )
        assertEquals(
            "$baseUrl/item-0/fixed_width.gif",
            GiphyLoaderTestRunner.selectKmpUrl(
                kmpLoader,
                kmpPrimary,
                TIE_TARGET_SIZE,
                TIE_TARGET_SIZE,
            ),
        )

        // Item 1 & Item 2 + asymmetric missing-variant fallbacks.
        assertBucketFallbackCases(
            baseUrl = baseUrl,
            legacyModels = legacyModels,
            kmpModels = kmpModels,
            legacyLoader = legacyLoader,
            kmpLoader = kmpLoader,
        )
    }

    private fun assertPositiveTargetsParity(
        legacyPrimary: Api.GifResult,
        kmpPrimary: GiphyResult,
        legacyLoader: LegacyGiphyModelLoader,
        kmpLoader: CapturingKmpGiphyLoader,
        forwardedOptions: CoreOptions,
    ) {
        val positiveTargets =
            listOf(
                WIDE_TARGET_W to WIDE_TARGET_H,
                TALL_TARGET_W to TALL_TARGET_H,
                TIE_TARGET_SIZE to TIE_TARGET_SIZE,
                EXACT_FW_W to EXACT_FW_H,
                EXACT_FH_W to EXACT_FH_H,
            )
        for ((targetW, targetH) in positiveTargets) {
            val legacyUrl =
                GiphyLoaderTestRunner.selectLegacyUrl(legacyLoader, legacyPrimary, targetW, targetH)
            val kmpUrl =
                GiphyLoaderTestRunner.selectKmpUrl(
                    kmpLoader,
                    kmpPrimary,
                    targetW,
                    targetH,
                    options = forwardedOptions,
                )
            assertNotNull(legacyUrl, "Legacy selected null for ${targetW}x$targetH")
            assertNotNull(kmpUrl, "KMP selected null for ${targetW}x$targetH")
            assertEquals(legacyUrl, kmpUrl, "URL mismatch for ${targetW}x$targetH")
        }
    }

    private fun assertBucketFallbackCases(
        baseUrl: String,
        legacyModels: Array<Api.GifResult>,
        kmpModels: List<GiphyResult>,
        legacyLoader: LegacyGiphyModelLoader,
        kmpLoader: CapturingKmpGiphyLoader,
    ) {
        // Item 1: only original URL populated -> both fall back to original via buildLoadData.
        val legacyOnlyOrig = legacyModels[1]
        val kmpOnlyOrig = kmpModels[1]
        val legacyOnlyOrigUrl =
            GiphyLoaderTestRunner.selectLegacyUrl(
                legacyLoader,
                legacyOnlyOrig,
                TALL_TARGET_W,
                TALL_TARGET_H,
            )
        val kmpOnlyOrigUrl =
            GiphyLoaderTestRunner.selectKmpUrl(kmpLoader, kmpOnlyOrig, TALL_TARGET_W, TALL_TARGET_H)
        assertEquals("$baseUrl/item-1/original.gif", legacyOnlyOrigUrl)
        assertEquals(legacyOnlyOrigUrl, kmpOnlyOrigUrl)

        // Asymmetric missing URLs: missing fixed_height falls back to fixed_width on tall target;
        // missing fixed_width on wide or tie target falls back to fixed_height before original.
        assertPartialFallbackParity(
            baseUrl = baseUrl,
            legacyLoader = legacyLoader,
            kmpLoader = kmpLoader,
        )

        // Item 2: empty URLs -> both return null LoadData without invoking urlLoader.
        val legacyEmpty = legacyModels[2]
        val kmpEmpty = kmpModels[2]
        assertNull(
            GiphyLoaderTestRunner.selectLegacyUrl(
                legacyLoader,
                legacyEmpty,
                WIDE_TARGET_W,
                WIDE_TARGET_H,
            )
        )
        assertNull(
            GiphyLoaderTestRunner.selectKmpUrl(kmpLoader, kmpEmpty, WIDE_TARGET_W, WIDE_TARGET_H)
        )
    }

    private fun assertPartialFallbackParity(
        baseUrl: String,
        legacyLoader: LegacyGiphyModelLoader,
        kmpLoader: CapturingKmpGiphyLoader,
    ) {
        assertMissingFixedHeightParity(baseUrl, legacyLoader, kmpLoader)
        assertMissingFixedWidthParity(baseUrl, legacyLoader, kmpLoader)
    }

    private fun assertMissingFixedHeightParity(
        baseUrl: String,
        legacyLoader: LegacyGiphyModelLoader,
        kmpLoader: CapturingKmpGiphyLoader,
    ) {
        val noFixedHeightKmp =
            GiphySampleFixtures.buildSampleKmpItems(baseUrl)[0].copyWith(
                id = "no-fh",
                fixedHeight = GiphyImage("", EXACT_FH_W, EXACT_FH_H),
            )
        assertModelSelectionParity(
            kmpModel = noFixedHeightKmp,
            targetSize = TALL_TARGET_W to TALL_TARGET_H,
            expectedUrl = "$baseUrl/item-0/fixed_width.gif",
            legacyLoader = legacyLoader,
            kmpLoader = kmpLoader,
        )
    }

    private fun assertMissingFixedWidthParity(
        baseUrl: String,
        legacyLoader: LegacyGiphyModelLoader,
        kmpLoader: CapturingKmpGiphyLoader,
    ) {
        val noFixedWidthKmp =
            GiphySampleFixtures.buildSampleKmpItems(baseUrl)[0].copyWith(
                id = "no-fw",
                fixedWidth = GiphyImage("", EXACT_FW_W, EXACT_FW_H),
            )
        val expectedFixedHeight = "$baseUrl/item-0/fixed_height.gif"
        assertModelSelectionParity(
            kmpModel = noFixedWidthKmp,
            targetSize = WIDE_TARGET_W to WIDE_TARGET_H,
            expectedUrl = expectedFixedHeight,
            legacyLoader = legacyLoader,
            kmpLoader = kmpLoader,
        )
        assertModelSelectionParity(
            kmpModel = noFixedWidthKmp,
            targetSize = TIE_TARGET_SIZE to TIE_TARGET_SIZE,
            expectedUrl = expectedFixedHeight,
            legacyLoader = legacyLoader,
            kmpLoader = kmpLoader,
        )

        val noFixedWidthOrOriginalKmp =
            noFixedWidthKmp.copyWith(
                id = "no-fw-no-orig",
                original = GiphyImage("", LARGE_ORIG_W, LARGE_ORIG_H),
            )
        assertModelSelectionParity(
            kmpModel = noFixedWidthOrOriginalKmp,
            targetSize = WIDE_TARGET_W to WIDE_TARGET_H,
            expectedUrl = expectedFixedHeight,
            legacyLoader = legacyLoader,
            kmpLoader = kmpLoader,
        )
    }

    private fun assertModelSelectionParity(
        kmpModel: GiphyResult,
        targetSize: Pair<Int, Int>,
        expectedUrl: String,
        legacyLoader: LegacyGiphyModelLoader,
        kmpLoader: CapturingKmpGiphyLoader,
    ) {
        val (targetW, targetH) = targetSize
        val legacyModel =
            LegacyGiphyBridge.parseGifResult(GiphySampleFixtures.buildSingleItemJson(kmpModel))
        val legacyUrl =
            GiphyLoaderTestRunner.selectLegacyUrl(legacyLoader, legacyModel, targetW, targetH)
        val kmpUrl = GiphyLoaderTestRunner.selectKmpUrl(kmpLoader, kmpModel, targetW, targetH)
        assertEquals(expectedUrl, legacyUrl)
        assertEquals(legacyUrl, kmpUrl)
    }

    @Test
    fun sizeOriginalAndNonPositiveDimensions_matchBetweenKmpAndLegacy() {
        val baseUrl = "https://media.giphy.test"
        val json = GiphySampleFixtures.buildSampleSearchJson(baseUrl = baseUrl)
        val legacyItem = LegacyGiphyBridge.parseSearchResult(json).data[0]
        val kmpItem = GiphySampleFixtures.buildSampleKmpItems(baseUrl = baseUrl)[0]

        val legacyLoader = GiphyLoaderTestRunner.createLegacyGiphyLoader()
        val kmpLoader = GiphyLoaderTestRunner.createKmpGiphyLoader()

        // Both KMP and legacy guard SIZE_ORIGINAL (Int.MIN_VALUE) and <= 0, picking original.url.
        assertEquals(Target.SIZE_ORIGINAL, CoreTarget.SIZE_ORIGINAL)
        val nonPositiveTargets =
            listOf(
                Target.SIZE_ORIGINAL to Target.SIZE_ORIGINAL,
                CoreTarget.SIZE_ORIGINAL to WIDE_TARGET_H,
                WIDE_TARGET_W to CoreTarget.SIZE_ORIGINAL,
                0 to 0,
                0 to WIDE_TARGET_H,
                WIDE_TARGET_W to 0,
                -1 to WIDE_TARGET_H,
                WIDE_TARGET_W to -1,
            )
        for ((targetW, targetH) in nonPositiveTargets) {
            val legacyUrl =
                GiphyLoaderTestRunner.selectLegacyUrl(legacyLoader, legacyItem, targetW, targetH)
            val kmpUrl = GiphyLoaderTestRunner.selectKmpUrl(kmpLoader, kmpItem, targetW, targetH)
            assertEquals("$baseUrl/item-0/original.gif", legacyUrl)
            assertEquals("$baseUrl/item-0/original.gif", kmpUrl)
            assertEquals(legacyUrl, kmpUrl)
        }
    }

    @Test
    fun largeDimensionsNearIntMax_matchBetweenKmpAndLegacy() {
        val baseUrl = "https://media.giphy.test"
        val legacyLoader = GiphyLoaderTestRunner.createLegacyGiphyLoader()
        val kmpLoader = GiphyLoaderTestRunner.createKmpGiphyLoader()

        val kmpLargeItem =
            GiphyResult(
                id = "near-int-max",
                title = "near-int-max",
                images =
                    GiphyUrlSet(
                        original =
                            GiphyImage(
                                "$baseUrl/gifs/near-int-max/original.gif",
                                LARGE_ORIG_W,
                                LARGE_ORIG_H,
                            ),
                        fixedWidth =
                            GiphyImage(
                                "$baseUrl/gifs/near-int-max/fixed_width.gif",
                                EXACT_FH_W,
                                EXACT_FH_H,
                            ),
                        fixedHeight =
                            GiphyImage(
                                "$baseUrl/gifs/near-int-max/fixed_height.gif",
                                NEAR_INT_MAX_DIM,
                                NEAR_INT_MAX_DIM,
                            ),
                    ),
            )
        val legacyLargeItem =
            LegacyGiphyBridge.parseGifResult(GiphySampleFixtures.buildSingleItemJson(kmpLargeItem))
        val legacyLargeUrl =
            GiphyLoaderTestRunner.selectLegacyUrl(
                legacyLoader,
                legacyLargeItem,
                Int.MAX_VALUE,
                Int.MAX_VALUE,
            )
        val kmpLargeUrl =
            GiphyLoaderTestRunner.selectKmpUrl(
                kmpLoader,
                kmpLargeItem,
                Int.MAX_VALUE,
                Int.MAX_VALUE,
            )
        assertEquals("$baseUrl/gifs/near-int-max/fixed_height.gif", legacyLargeUrl)
        assertEquals("$baseUrl/gifs/near-int-max/fixed_height.gif", kmpLargeUrl)
        assertEquals(legacyLargeUrl, kmpLargeUrl)
    }

    @Test
    fun endToEndHttpLoad_fetchesIdenticalSizeBucketAndRendersMatchingFirstFrame() = runBlocking {
        val neonItem = GiphyApi.defaultTrendingCatalog().first { it.id == "neon-pulse" }
        val harness = GiphyLoaderTestRunner.createNeonHttpHarness(context, neonItem)
        try {
            // Wide target (70x44) -> both select fixed_width.gif and load matching frame-0 pixels.
            GiphyLoaderTestRunner.assertNeonBucketLoadParity(
                context = context,
                harness = harness,
                targetSize = WIDE_NEON_TARGET_W to WIDE_NEON_TARGET_H,
                expectedPaths = listOf("/gifs/neon-pulse/fixed_width.gif"),
                label = "Giphy fixed_width first frame",
            )
            // Tall target (44x70) -> both select fixed_height.gif.
            GiphyLoaderTestRunner.assertNeonBucketLoadParity(
                context = context,
                harness = harness,
                targetSize = TALL_NEON_TARGET_W to TALL_NEON_TARGET_H,
                expectedPaths =
                    listOf("/gifs/neon-pulse/fixed_width.gif", "/gifs/neon-pulse/fixed_height.gif"),
                label = "Giphy fixed_height first frame",
            )
            // SIZE_ORIGINAL -> both select original.gif and load matching frame-0 pixels.
            GiphyLoaderTestRunner.assertNeonBucketLoadParity(
                context = context,
                harness = harness,
                targetSize = Target.SIZE_ORIGINAL to Target.SIZE_ORIGINAL,
                expectedPaths =
                    listOf(
                        "/gifs/neon-pulse/fixed_width.gif",
                        "/gifs/neon-pulse/fixed_height.gif",
                        "/gifs/neon-pulse/original.gif",
                    ),
                label = "Giphy original first frame",
            )
        } finally {
            harness.close()
        }
    }

    private companion object {
        private const val EXPECTED_JSON_ITEMS = 3
        private const val WIDE_TARGET_W = 240
        private const val WIDE_TARGET_H = 100
        private const val TALL_TARGET_W = 100
        private const val TALL_TARGET_H = 240
        private const val TIE_TARGET_SIZE = 150
        private const val EXACT_FW_W = 200
        private const val EXACT_FW_H = 100
        private const val EXACT_FH_W = 100
        private const val EXACT_FH_H = 200
        private const val WIDE_NEON_TARGET_W = 70
        private const val WIDE_NEON_TARGET_H = 44
        private const val TALL_NEON_TARGET_W = 44
        private const val TALL_NEON_TARGET_H = 70
        private const val NEAR_INT_MAX_DIM = 2_000_000_000
        private const val LARGE_ORIG_W = 400
        private const val LARGE_ORIG_H = 300
    }
}

private const val FIXTURE_ITEM1_ORIG_W = 320
private const val FIXTURE_ITEM1_ORIG_H = 240
private const val FIXTURE_ITEM1_FW_W = 200
private const val FIXTURE_ITEM1_FW_H = 150
private const val FIXTURE_ITEM1_FH_W = 150
private const val FIXTURE_ITEM1_FH_H = 200
private const val FIXTURE_EMPTY_DIM = 100
private const val FIXTURE_LARGE_ORIG_W = 400
private const val FIXTURE_LARGE_ORIG_H = 300
private const val FIXTURE_EXACT_FW_W = 200
private const val FIXTURE_EXACT_FW_H = 100
private const val FIXTURE_EXACT_FH_W = 100
private const val FIXTURE_EXACT_FH_H = 200
private const val HTTP_OK = 200
private const val HTTP_NOT_FOUND = 404

private object GiphyLoaderTestRunner {
    fun createNeonHttpHarness(context: Context, neonItem: GiphyResult): NeonHttpHarness {
        val fwBytes =
            requireNotNull(GiphyGifBytes.payloadForUrlPath("/gifs/neon-pulse/fixed_width.gif"))
                .first
        val fhBytes =
            requireNotNull(GiphyGifBytes.payloadForUrlPath("/gifs/neon-pulse/fixed_height.gif"))
                .first
        val origBytes =
            requireNotNull(GiphyGifBytes.payloadForUrlPath("/gifs/neon-pulse/original.gif")).first
        val legacyRequestedPaths = mutableListOf<String>()
        val server =
            startNeonMockServer(
                fwBytes = fwBytes,
                fhBytes = fhBytes,
                origBytes = origBytes,
                recordedPaths = legacyRequestedPaths,
            )
        val serverBase = server.url("").toString().trimEnd('/')
        val kmpModel = neonItem.withBaseUrl(serverBase)
        val legacyModel =
            LegacyGiphyBridge.parseGifResult(GiphySampleFixtures.buildSingleItemJson(kmpModel))
        val kmpRoutes =
            mapOf(
                kmpModel.images.fixedWidth.url to HttpFixtureResponse(fwBytes, "image/gif"),
                kmpModel.images.fixedHeight.url to HttpFixtureResponse(fhBytes, "image/gif"),
                kmpModel.images.original.url to HttpFixtureResponse(origBytes, "image/gif"),
            )
        val kmpHarness = createKmpGiphyHarness(context, kmpRoutes)
        val glide = EquivalenceGlide.initLegacyGlide(context)
        glide.registry.append(
            Api.GifResult::class.java,
            InputStream::class.java,
            LegacyGiphyModelLoader.Factory(),
        )
        return NeonHttpHarness(
            server = server,
            legacyRequestedPaths = legacyRequestedPaths,
            legacyModel = legacyModel,
            kmpModel = kmpModel,
            kmpHarness = kmpHarness,
        )
    }

    private fun startNeonMockServer(
        fwBytes: ByteArray,
        fhBytes: ByteArray,
        origBytes: ByteArray,
        recordedPaths: MutableList<String>,
    ): MockWebServer {
        val server = MockWebServer()
        server.setDispatcher(
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path ?: ""
                    recordedPaths.add(path)
                    val body =
                        when (path) {
                            "/gifs/neon-pulse/fixed_width.gif" -> fwBytes
                            "/gifs/neon-pulse/fixed_height.gif" -> fhBytes
                            "/gifs/neon-pulse/original.gif" -> origBytes
                            else -> return MockResponse().setResponseCode(HTTP_NOT_FOUND)
                        }
                    return MockResponse()
                        .setResponseCode(HTTP_OK)
                        .addHeader("Content-Type", "image/gif")
                        .setBody(Buffer().write(body))
                }
            }
        )
        server.start()
        return server
    }

    suspend fun assertNeonBucketLoadParity(
        context: Context,
        harness: NeonHttpHarness,
        targetSize: Pair<Int, Int>,
        expectedPaths: List<String>,
        label: String,
    ) {
        val (targetW, targetH) = targetSize
        val legacyOutcome =
            EquivalenceGlide.awaitLegacyLoad(
                Glide.with(context).asGif().load(harness.legacyModel),
                width = targetW,
                height = targetH,
            )
        val legacyGif = assertIs<GifDrawable>(legacyOutcome.value)
        assertEquals(DataSource.REMOTE, legacyOutcome.dataSource)

        val kmpResult =
            harness.kmpHarness.kmpCore.execute(
                ImageRequest(
                    model = harness.kmpModel,
                    transcodeClass = PlatformImage::class,
                    config = RequestConfig.DEFAULT.copy { override(targetW, targetH) },
                )
            )
        val kmpSuccess = assertIs<GlideResult.Success<PlatformImage>>(kmpResult)
        kmpSuccess.use { success ->
            assertEquals(CoreDataSource.REMOTE, success.dataSource)
            val legacyBitmap = legacyGif.firstFrame.copy(Bitmap.Config.ARGB_8888, false)
            val kmpBitmap = success.value.asAndroidBitmap()
            assertEquals(legacyGif.intrinsicWidth, kmpBitmap.width)
            assertEquals(legacyGif.intrinsicHeight, kmpBitmap.height)
            EquivalencePixels.assertBitmapParity(
                expected = legacyBitmap.toPixelBuffer(),
                actual = kmpBitmap.toPixelBuffer(),
                label = label,
            )
        }

        assertEquals(expectedPaths, harness.legacyRequestedPaths)
        assertEquals(
            expectedPaths.map { "${harness.serverBase}$it" },
            harness.kmpHarness.tracker.requestedUrls,
        )
    }

    fun createLegacyGiphyLoader(): LegacyGiphyModelLoader {
        val stubFetcher =
            object : DataFetcher<InputStream> {
                override fun loadData(
                    priority: com.bumptech.glide.Priority,
                    callback: DataFetcher.DataCallback<in InputStream>,
                ) = Unit

                override fun cleanup() = Unit

                override fun cancel() = Unit

                override fun getDataClass(): Class<InputStream> = InputStream::class.java

                override fun getDataSource(): DataSource = DataSource.REMOTE
            }
        val stubUrlLoader =
            object : ModelLoader<GlideUrl, InputStream> {
                override fun buildLoadData(
                    model: GlideUrl,
                    width: Int,
                    height: Int,
                    options: Options,
                ): ModelLoader.LoadData<InputStream> = ModelLoader.LoadData(model, stubFetcher)

                override fun handles(model: GlideUrl): Boolean = true
            }
        val multiFactory =
            object : MultiModelLoaderFactory(FactoryPools.threadSafeList<Throwable>()) {
                @Suppress("UNCHECKED_CAST")
                override fun <Model, Data> build(
                    modelClass: Class<Model>,
                    dataClass: Class<Data>,
                ): ModelLoader<Model, Data> = stubUrlLoader as ModelLoader<Model, Data>
            }
        return LegacyGiphyModelLoader.Factory().build(multiFactory) as LegacyGiphyModelLoader
    }

    fun createKmpGiphyLoader(): CapturingKmpGiphyLoader {
        val capturedRequests = mutableListOf<CapturedUrlRequest>()
        val multiFactory = CoreMultiModelLoaderFactory()
        multiFactory.append(
            CoreGlideUrl::class,
            BufferedSource::class,
            object : CoreModelLoaderFactory<CoreGlideUrl, BufferedSource> {
                override fun build(
                    multiFactory: CoreMultiModelLoaderFactory
                ): CoreModelLoader<CoreGlideUrl, BufferedSource> =
                    object : CoreModelLoader<CoreGlideUrl, BufferedSource> {
                        override fun handles(model: CoreGlideUrl): Boolean = true

                        override fun buildLoadData(
                            model: CoreGlideUrl,
                            width: Int,
                            height: Int,
                            options: CoreOptions,
                        ): CoreModelLoader.LoadData<BufferedSource> {
                            capturedRequests.add(CapturedUrlRequest(model, width, height, options))
                            return CoreModelLoader.LoadData(model, DummyBufferedSourceFetcher())
                        }
                    }

                override fun teardown() = Unit
            },
        )
        val loader = KmpGiphyModelLoader.Factory().build(multiFactory) as KmpGiphyModelLoader
        return CapturingKmpGiphyLoader(loader = loader, capturedRequests = capturedRequests)
    }

    fun selectLegacyUrl(
        loader: LegacyGiphyModelLoader,
        model: Api.GifResult,
        width: Int,
        height: Int,
    ): String? {
        val data = loader.buildLoadData(model, width, height, Options()) ?: return null
        return (data.sourceKey as GlideUrl).toStringUrl()
    }

    fun selectKmpUrl(
        kmp: CapturingKmpGiphyLoader,
        model: GiphyResult,
        width: Int,
        height: Int,
        options: CoreOptions = CoreOptions(),
    ): String? {
        val beforeCount = kmp.capturedRequests.size
        val data = kmp.loader.buildLoadData(model, width, height, options)
        val expectedSelected = kmp.loader.selectUrl(model, width, height)
        if (data == null) {
            assertNull(expectedSelected)
            assertEquals(beforeCount, kmp.capturedRequests.size)
            return null
        }
        assertEquals(beforeCount + 1, kmp.capturedRequests.size)
        val captured = kmp.capturedRequests.last()
        val sourceKey = assertIs<CoreGlideUrl>(data.sourceKey)
        assertEquals(captured.url, sourceKey)
        assertEquals(width, captured.width)
        assertEquals(height, captured.height)
        assertSame(options, captured.options)
        val url = sourceKey.toStringUrl()
        assertEquals(expectedSelected, url)
        return url
    }
}

private object GiphySampleFixtures {
    fun buildSampleKmpItems(baseUrl: String): List<GiphyResult> =
        listOf(
            GiphyResult(
                id = "item-0",
                title = "item-0",
                images =
                    GiphyUrlSet(
                        original =
                            GiphyImage(
                                "$baseUrl/item-0/original.gif",
                                FIXTURE_LARGE_ORIG_W,
                                FIXTURE_LARGE_ORIG_H,
                            ),
                        fixedWidth =
                            GiphyImage(
                                "$baseUrl/item-0/fixed_width.gif",
                                FIXTURE_EXACT_FW_W,
                                FIXTURE_EXACT_FW_H,
                            ),
                        fixedHeight =
                            GiphyImage(
                                "$baseUrl/item-0/fixed_height.gif",
                                FIXTURE_EXACT_FH_W,
                                FIXTURE_EXACT_FH_H,
                            ),
                    ),
            ),
            GiphyResult(
                id = "item-1",
                title = "item-1",
                images =
                    GiphyUrlSet(
                        original =
                            GiphyImage(
                                "$baseUrl/item-1/original.gif",
                                FIXTURE_ITEM1_ORIG_W,
                                FIXTURE_ITEM1_ORIG_H,
                            ),
                        fixedWidth = GiphyImage("", FIXTURE_ITEM1_FW_W, FIXTURE_ITEM1_FW_H),
                        fixedHeight = GiphyImage("", FIXTURE_ITEM1_FH_W, FIXTURE_ITEM1_FH_H),
                    ),
            ),
            GiphyResult(
                id = "item-2",
                title = "item-2",
                images =
                    GiphyUrlSet(
                        original = GiphyImage("", FIXTURE_EMPTY_DIM, FIXTURE_EMPTY_DIM),
                        fixedWidth = GiphyImage("", FIXTURE_EMPTY_DIM, FIXTURE_EMPTY_DIM),
                        fixedHeight = GiphyImage("", FIXTURE_EMPTY_DIM, FIXTURE_EMPTY_DIM),
                    ),
            ),
        )

    fun buildSampleSearchJson(baseUrl: String): String =
        """
        {
          "data": [
            {
              "id": "item-0",
              "images": {
                "original": { "url": "$baseUrl/item-0/original.gif", "width": 400, "height": 300 },
                "fixed_width": { "url": "$baseUrl/item-0/fixed_width.gif", "width": 200, "height": 100 },
                "fixed_height": { "url": "$baseUrl/item-0/fixed_height.gif", "width": 100, "height": 200 }
              }
            },
            {
              "id": "item-1",
              "images": {
                "original": { "url": "$baseUrl/item-1/original.gif", "width": 320, "height": 240 },
                "fixed_width": { "url": "", "width": 200, "height": 150 },
                "fixed_height": { "url": "", "width": 150, "height": 200 }
              }
            },
            {
              "id": "item-2",
              "images": {
                "original": { "url": "", "width": 100, "height": 100 },
                "fixed_width": { "url": "", "width": 100, "height": 100 },
                "fixed_height": { "url": "", "width": 100, "height": 100 }
              }
            }
          ]
        }
        """
            .trimIndent()

    fun buildSingleItemJson(item: GiphyResult): String =
        """
        {
          "id": "${item.id}",
          "images": {
            "original": {
              "url": "${item.images.original.url}",
              "width": ${item.images.original.width},
              "height": ${item.images.original.height}
            },
            "fixed_width": {
              "url": "${item.images.fixedWidth.url}",
              "width": ${item.images.fixedWidth.width},
              "height": ${item.images.fixedWidth.height}
            },
            "fixed_height": {
              "url": "${item.images.fixedHeight.url}",
              "width": ${item.images.fixedHeight.width},
              "height": ${item.images.fixedHeight.height}
            }
          }
        }
        """
            .trimIndent()
}

private fun GiphyResult.withBaseUrl(serverBase: String): GiphyResult =
    GiphyResult(
        id = id,
        title = title,
        tags = tags,
        images =
            GiphyUrlSet(
                original = images.original.copy(url = "$serverBase/gifs/neon-pulse/original.gif"),
                fixedWidth =
                    images.fixedWidth.copy(url = "$serverBase/gifs/neon-pulse/fixed_width.gif"),
                fixedHeight =
                    images.fixedHeight.copy(url = "$serverBase/gifs/neon-pulse/fixed_height.gif"),
            ),
        isBroken = isBroken,
    )

private fun GiphyResult.copyWith(
    id: String = this.id,
    original: GiphyImage = this.images.original,
    fixedWidth: GiphyImage = this.images.fixedWidth,
    fixedHeight: GiphyImage = this.images.fixedHeight,
): GiphyResult =
    GiphyResult(
        id = id,
        title = title,
        tags = tags,
        images =
            GiphyUrlSet(original = original, fixedWidth = fixedWidth, fixedHeight = fixedHeight),
        isBroken = isBroken,
    )

private class NeonHttpHarness(
    private val server: MockWebServer,
    val legacyRequestedPaths: MutableList<String>,
    val legacyModel: Api.GifResult,
    val kmpModel: GiphyResult,
    val kmpHarness: KmpGiphyTestHarness,
) {
    val serverBase: String = server.url("").toString().trimEnd('/')

    suspend fun close() {
        kmpHarness.close()
        server.shutdown()
    }
}

private data class CapturedUrlRequest(
    val url: CoreGlideUrl,
    val width: Int,
    val height: Int,
    val options: CoreOptions,
)

private class CapturingKmpGiphyLoader(
    val loader: KmpGiphyModelLoader,
    val capturedRequests: MutableList<CapturedUrlRequest>,
)

private class DummyBufferedSourceFetcher : CoreDataFetcher<BufferedSource> {
    override val dataClass: KClass<BufferedSource> = BufferedSource::class
    override val dataSource: CoreDataSource = CoreDataSource.REMOTE

    override fun loadData(
        priority: CorePriority,
        callback: CoreDataFetcher.DataCallback<in BufferedSource>,
    ) = Unit

    override fun cleanup() = Unit

    override fun cancel() = Unit
}

private object LegacyGiphyBridge {
    private val parseSearchResultMethod =
        Api::class.java.getDeclaredMethod("parseSearchResult", Reader::class.java).apply {
            isAccessible = true
        }
    private val parseGifResultMethod =
        Api::class.java.getDeclaredMethod("parseGifResult", String::class.java).apply {
            isAccessible = true
        }
    private val imagesField =
        Api.GifResult::class.java.getDeclaredField("images").apply { isAccessible = true }
    private val urlSetClass = Class.forName("com.bumptech.glide.samples.giphy.Api\$GifUrlSet")
    private val originalField =
        urlSetClass.getDeclaredField("original").apply { isAccessible = true }
    private val fixedWidthField =
        urlSetClass.getDeclaredField("fixed_width").apply { isAccessible = true }
    private val fixedHeightField =
        urlSetClass.getDeclaredField("fixed_height").apply { isAccessible = true }
    private val gifImageClass = Class.forName("com.bumptech.glide.samples.giphy.Api\$GifImage")
    private val urlField = gifImageClass.getDeclaredField("url").apply { isAccessible = true }
    private val widthField = gifImageClass.getDeclaredField("width").apply { isAccessible = true }
    private val heightField = gifImageClass.getDeclaredField("height").apply { isAccessible = true }

    fun parseSearchResult(json: String): Api.SearchResult = invokeUnwrapping {
        parseSearchResultMethod.invoke(null, StringReader(json)) as Api.SearchResult
    }

    fun parseGifResult(json: String): Api.GifResult = invokeUnwrapping {
        parseGifResultMethod.invoke(null, json) as Api.GifResult
    }

    fun toGiphyUrlSet(result: Api.GifResult): GiphyUrlSet {
        val urlSet = requireNotNull(imagesField.get(result))
        return GiphyUrlSet(
            original = toGiphyImage(requireNotNull(originalField.get(urlSet))),
            fixedWidth = toGiphyImage(requireNotNull(fixedWidthField.get(urlSet))),
            fixedHeight = toGiphyImage(requireNotNull(fixedHeightField.get(urlSet))),
        )
    }

    private fun toGiphyImage(image: Any): GiphyImage =
        GiphyImage(
            url = urlField.get(image) as String,
            width = widthField.getInt(image),
            height = heightField.getInt(image),
        )

    private inline fun <T> invokeUnwrapping(block: () -> T): T =
        try {
            block()
        } catch (e: InvocationTargetException) {
            throw e.targetException ?: e
        }
}
