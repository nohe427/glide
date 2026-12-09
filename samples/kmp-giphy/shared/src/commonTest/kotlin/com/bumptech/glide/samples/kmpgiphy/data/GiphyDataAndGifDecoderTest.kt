package com.bumptech.glide.samples.kmpgiphy.data

import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.CoreGifFrame
import com.bumptech.glide.core.gifdecoder.CoreGifHeader
import com.bumptech.glide.core.gifdecoder.CoreGifHeaderParser
import com.bumptech.glide.core.load.BufferedSourceEncoder
import com.bumptech.glide.core.load.ByteArrayEncoder
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.ktor.installKtor
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.BufferedSource
import okio.FileSystem
import okio.Path.Companion.toPath

/**
 * Pure-KMP unit tests for Giphy data models, deterministic multi-frame GIF89a fixtures, search API,
 * size-aware [GiphyModelLoader], [GiphyGlideModule] byte loading, and [CoreGifDecoder] playback.
 */
@Suppress("TooManyFunctions")
class GiphyDataAndGifDecoderTest {
    @Test
    fun giphyResult_equalsAndHashCodeDependOnlyOnIdAndImages() {
        val images =
            GiphyUrlSet(
                original = GiphyImage("https://example.com/orig.gif", ORIG_W, ORIG_H),
                fixedWidth = GiphyImage("https://example.com/fw.gif", FW_W, FW_H),
                fixedHeight = GiphyImage("https://example.com/fh.gif", FH_W, FH_H),
            )
        val first =
            GiphyResult(
                id = "item-1",
                title = "First Title",
                tags = listOf("a", "b"),
                images = images,
                isBroken = false,
            )
        val sameKeyDifferentMeta =
            GiphyResult(
                id = "item-1",
                title = "Renamed Title",
                tags = listOf("c"),
                images = images.copy(),
                isBroken = true,
            )
        val differentId =
            GiphyResult(id = "item-2", title = "First Title", tags = listOf("a"), images = images)

        assertEquals(first, sameKeyDifferentMeta)
        assertEquals(first.hashCode(), sameKeyDifferentMeta.hashCode())
        assertNotEquals(first, differentId)
        assertTrue(first.toString().contains("item-1"))
    }

    @Test
    fun giphyApi_trendingCatalogContainsVariedFixturesAndSearchFiltersCleanly() {
        val catalog = GiphyApi.defaultTrendingCatalog()
        assertTrue(catalog.size >= MIN_CATALOG_ITEMS)
        assertTrue(catalog.any { it.id == GiphyApi.BROKEN_GIF_ID && it.isBroken })
        assertTrue(catalog.any { it.id == GiphyApi.HTTP_ERROR_GIF_ID && it.isBroken })

        val validItems = catalog.filterNot { it.isBroken }
        assertTrue(validItems.size >= MIN_VALID_CATALOG_ITEMS)
        for (item in validItems) {
            assertNotEquals(item.images.original, item.images.fixedWidth)
            assertNotEquals(item.images.fixedWidth, item.images.fixedHeight)
            assertTrue(item.images.fixedWidth.width > item.images.fixedWidth.height)
            assertTrue(item.images.fixedHeight.height > item.images.fixedHeight.width)
        }

        assertEquals(catalog, GiphyApi.search("", catalog).data)
        assertEquals(catalog, GiphyApi.search("   ", catalog).data)

        val loopResults = GiphyApi.search("loop", catalog).data
        assertEquals(validItems.size, loopResults.size)

        val finiteResults = GiphyApi.search("finite", catalog).data
        val infiniteResults = GiphyApi.search("infinite", catalog).data
        assertTrue(finiteResults.isNotEmpty())
        assertTrue(infiniteResults.isNotEmpty())
        assertTrue(finiteResults.none { it in infiniteResults })

        val brokenResults = GiphyApi.search("broken", catalog).data
        assertEquals(EXPECTED_BROKEN_ITEMS, brokenResults.size)
        assertTrue(brokenResults.all { it.isBroken })

        val neonResults = GiphyApi.search("NEON", catalog).data
        assertEquals(listOf("neon-pulse"), neonResults.map { it.id })

        assertTrue(GiphyApi.search("no-such-giphy-query", catalog).data.isEmpty())
    }

    @Test
    fun giphyApi_getOriginalOrFallbackUrlMatchesLegacyOrderAndHandlesEmpty() {
        assertNull(GiphyApi.getOriginalOrFallbackUrl(null))

        val origUrl = "https://example.com/orig.gif"
        val fwUrl = "https://example.com/fw.gif"
        val fhUrl = "https://example.com/fh.gif"

        val allThree =
            GiphyResult(
                id = "all-three",
                title = "All Three",
                images =
                    GiphyUrlSet(
                        original = GiphyImage(origUrl, ORIG_W, ORIG_H),
                        fixedWidth = GiphyImage(fwUrl, FW_W, FW_H),
                        fixedHeight = GiphyImage(fhUrl, FH_W, FH_H),
                    ),
            )
        assertEquals(origUrl, GiphyApi.getOriginalOrFallbackUrl(allThree))

        val missingOriginal =
            GiphyResult(
                id = "missing-orig",
                title = "Missing Original",
                images =
                    GiphyUrlSet(
                        original = GiphyImage("", ORIG_W, ORIG_H),
                        fixedWidth = GiphyImage(fwUrl, FW_W, FW_H),
                        fixedHeight = GiphyImage(fhUrl, FH_W, FH_H),
                    ),
            )
        assertEquals(fwUrl, GiphyApi.getOriginalOrFallbackUrl(missingOriginal))

        val onlyFixedHeight =
            GiphyResult(
                id = "only-fh",
                title = "Only Fixed Height",
                images =
                    GiphyUrlSet(
                        original = GiphyImage("", ORIG_W, ORIG_H),
                        fixedWidth = GiphyImage("", FW_W, FW_H),
                        fixedHeight = GiphyImage(fhUrl, FH_W, FH_H),
                    ),
            )
        assertEquals(fhUrl, GiphyApi.getOriginalOrFallbackUrl(onlyFixedHeight))

        val allEmpty =
            GiphyResult(
                id = "all-empty",
                title = "All Empty",
                images =
                    GiphyUrlSet(
                        original = GiphyImage("", ORIG_W, ORIG_H),
                        fixedWidth = GiphyImage("", FW_W, FW_H),
                        fixedHeight = GiphyImage("", FH_W, FH_H),
                    ),
            )
        assertNull(GiphyApi.getOriginalOrFallbackUrl(allEmpty))
    }

    @Test
    fun giphyModelLoader_selectsFixedHeightFixedWidthOrOriginalByTargetSize() {
        val item = GiphyApi.defaultTrendingCatalog().first { it.id == "neon-pulse" }
        val capturedUrls = mutableListOf<CoreGlideUrl>()
        val stubUrlLoader =
            object : CoreModelLoader<CoreGlideUrl, BufferedSource> {
                override fun handles(model: CoreGlideUrl): Boolean = true

                override fun buildLoadData(
                    model: CoreGlideUrl,
                    width: Int,
                    height: Int,
                    options: CoreOptions,
                ): CoreModelLoader.LoadData<BufferedSource>? {
                    capturedUrls.add(model)
                    return null
                }
            }
        val loader = GiphyModelLoader(stubUrlLoader)
        assertTrue(loader.handles(item))

        // Tall target is closer to fixedHeight (48x64) than fixedWidth (64x48).
        val tallSelected = loader.selectUrl(item, width = TALL_TARGET_W, height = TALL_TARGET_H)
        assertEquals(item.images.fixedHeight.url, tallSelected)

        // Wide target is closer to fixedWidth (64x48) than fixedHeight (48x64).
        val wideSelected = loader.selectUrl(item, width = WIDE_TARGET_W, height = WIDE_TARGET_H)
        assertEquals(item.images.fixedWidth.url, wideSelected)

        // Equal distance picks fixedWidth (matching GiphyModelLoader.java).
        val tieSelected = loader.selectUrl(item, width = TIE_TARGET_SIZE, height = TIE_TARGET_SIZE)
        assertEquals(item.images.fixedWidth.url, tieSelected)

        // SIZE_ORIGINAL or non-positive dimensions fall back to original.url.
        assertEquals(
            item.images.original.url,
            loader.selectUrl(item, CoreTarget.SIZE_ORIGINAL, CoreTarget.SIZE_ORIGINAL),
        )
        assertEquals(item.images.original.url, loader.selectUrl(item, 0, WIDE_TARGET_H))
        assertEquals(item.images.original.url, loader.selectUrl(item, WIDE_TARGET_W, -1))

        loader.buildLoadData(item, TALL_TARGET_W, TALL_TARGET_H, CoreOptions())
        loader.buildLoadData(item, WIDE_TARGET_W, WIDE_TARGET_H, CoreOptions())
        assertEquals(
            listOf(
                CoreGlideUrl(item.images.fixedHeight.url),
                CoreGlideUrl(item.images.fixedWidth.url),
            ),
            capturedUrls,
        )
    }

    @Test
    fun giphyModelLoader_fallsBackWhenPreferredVariantUrlIsEmpty() {
        val loader = createStubModelLoader()
        val onlyOriginal =
            GiphyResult(
                id = "fallback",
                title = "Fallback",
                images =
                    GiphyUrlSet(
                        original = GiphyImage("https://example.com/orig.gif", ORIG_W, ORIG_H),
                        fixedWidth = GiphyImage("", FW_W, FW_H),
                        fixedHeight = GiphyImage("", FH_W, FH_H),
                    ),
            )
        assertEquals("https://example.com/orig.gif", loader.selectUrl(onlyOriginal, FH_W, FH_H))

        val emptyUrls =
            GiphyResult(
                id = "empty",
                title = "Empty",
                images =
                    GiphyUrlSet(
                        original = GiphyImage("", ORIG_W, ORIG_H),
                        fixedWidth = GiphyImage("", FW_W, FW_H),
                        fixedHeight = GiphyImage("", FH_W, FH_H),
                    ),
            )
        assertNull(loader.selectUrl(emptyUrls, FW_W, FW_H))
        assertNull(loader.buildLoadData(emptyUrls, FW_W, FW_H, CoreOptions()))
    }

    @Test
    fun giphyModelLoader_emptyFixedWidthFallsBackToFixedHeightBeforeOriginal() {
        val loader = createStubModelLoader()
        val fhUrl = "https://example.com/fh.gif"

        val emptyFixedWidthWithOriginal =
            GiphyResult(
                id = "empty-fw-with-orig",
                title = "Empty Fixed Width",
                images =
                    GiphyUrlSet(
                        original = GiphyImage("https://example.com/orig.gif", ORIG_W, ORIG_H),
                        fixedWidth = GiphyImage("", FW_W, FW_H),
                        fixedHeight = GiphyImage(fhUrl, FH_W, FH_H),
                    ),
            )
        assertEquals(
            fhUrl,
            loader.selectUrl(emptyFixedWidthWithOriginal, WIDE_TARGET_W, WIDE_TARGET_H),
        )
        assertEquals(
            fhUrl,
            loader.selectUrl(emptyFixedWidthWithOriginal, TIE_TARGET_SIZE, TIE_TARGET_SIZE),
        )

        val emptyFixedWidthWithoutOriginal =
            GiphyResult(
                id = "empty-fw-no-orig",
                title = "Empty Fixed Width No Original",
                images =
                    GiphyUrlSet(
                        original = GiphyImage("", LARGE_ORIG_W, LARGE_ORIG_H),
                        fixedWidth = GiphyImage("", FEED_FW_W, FEED_FW_H),
                        fixedHeight = GiphyImage(fhUrl, FEED_FH_W, FEED_FH_H),
                    ),
            )
        assertEquals(fhUrl, loader.selectUrl(emptyFixedWidthWithoutOriginal, FEED_FW_W, FEED_FW_H))

        val emptyFixedHeightWithOriginal =
            GiphyResult(
                id = "empty-fh-with-orig",
                title = "Empty Fixed Height",
                images =
                    GiphyUrlSet(
                        original = GiphyImage("https://example.com/orig.gif", ORIG_W, ORIG_H),
                        fixedWidth = GiphyImage("https://example.com/fw.gif", FW_W, FW_H),
                        fixedHeight = GiphyImage("", FH_W, FH_H),
                    ),
            )
        assertEquals(
            "https://example.com/fw.gif",
            loader.selectUrl(emptyFixedHeightWithOriginal, TALL_TARGET_W, TALL_TARGET_H),
        )
    }

    private fun createStubModelLoader(): GiphyModelLoader {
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
                        ): CoreModelLoader.LoadData<BufferedSource>? = null
                    }

                override fun teardown() = Unit
            },
        )
        return GiphyModelLoader.Factory().build(multiFactory) as GiphyModelLoader
    }

    @Test
    fun gifDecoder_decodesMultiFrameDisposalNoneAndBackgroundWithLoopCounts() {
        val catalog = GiphyApi.defaultTrendingCatalog()

        // 1. Infinite loop + DISPOSAL_NONE
        val neon = catalog.first { it.id == "neon-pulse" }
        verifyVariantGif(
            image = neon.images.original,
            expectedFrameCount = THREE_FRAMES,
            expectedNetscapeLoop = CoreGifHeader.NETSCAPE_LOOP_COUNT_FOREVER,
            expectedTotalIterations = CoreGifDecoder.TOTAL_ITERATION_COUNT_FOREVER,
            expectedDisposal = CoreGifFrame.DISPOSAL_NONE,
        )
        verifyVariantGif(
            image = neon.images.fixedWidth,
            expectedFrameCount = THREE_FRAMES,
            expectedNetscapeLoop = CoreGifHeader.NETSCAPE_LOOP_COUNT_FOREVER,
            expectedTotalIterations = CoreGifDecoder.TOTAL_ITERATION_COUNT_FOREVER,
            expectedDisposal = CoreGifFrame.DISPOSAL_NONE,
        )
        verifyVariantGif(
            image = neon.images.fixedHeight,
            expectedFrameCount = THREE_FRAMES,
            expectedNetscapeLoop = CoreGifHeader.NETSCAPE_LOOP_COUNT_FOREVER,
            expectedTotalIterations = CoreGifDecoder.TOTAL_ITERATION_COUNT_FOREVER,
            expectedDisposal = CoreGifFrame.DISPOSAL_NONE,
        )

        // 2. Finite loop (2 -> 3 total iterations) + DISPOSAL_BACKGROUND (clears to bgColor)
        val ocean = catalog.first { it.id == "ocean-wave" }
        verifyVariantGif(
            image = ocean.images.original,
            expectedFrameCount = THREE_FRAMES,
            expectedNetscapeLoop = FINITE_LOOP_TWO,
            expectedTotalIterations = FINITE_TOTAL_ITERATIONS_THREE,
            expectedDisposal = CoreGifFrame.DISPOSAL_BACKGROUND,
        )
        verifyDisposalBackgroundPixels(ocean.images.original)
    }

    @Test
    fun gifDecoder_decodesDisposalPreviousAndRejectsCorruptGif() {
        val catalog = GiphyApi.defaultTrendingCatalog()

        // 3. Infinite loop + DISPOSAL_PREVIOUS (verifies restoration of frame 0 center pixels)
        val forest = catalog.first { it.id == "forest-spark" }
        val forestPayload =
            assertNotNull(GiphyGifBytes.payloadForUrlPath(pathFromUrl(forest.images.original.url)))
        val forestHeader = CoreGifHeaderParser().setData(forestPayload.first).parseHeader()
        assertEquals(CoreGifDecoder.STATUS_OK, forestHeader.status)
        assertEquals(CoreGifFrame.DISPOSAL_PREVIOUS, forestHeader.frames[1].dispose)
        assertEquals(CoreGifHeader.NETSCAPE_LOOP_COUNT_FOREVER, forestHeader.loopCount)
        val decoder = CoreGifDecoder(forestHeader, forestPayload.first)
        try {
            decoder.advance()
            val f0 = assertNotNull(decoder.getNextFrame())
            decoder.advance()
            val f1 = assertNotNull(decoder.getNextFrame())
            decoder.advance()
            val f2 = assertNotNull(decoder.getNextFrame())
            val centerX = forest.images.original.width / 2
            val centerY = forest.images.original.height / 2
            // Frame 1 paints center differently; Frame 2 restores center back to Frame 0 color.
            assertNotEquals(f0.getPixel(centerX, centerY), f1.getPixel(centerX, centerY))
            assertEquals(f0.getPixel(centerX, centerY), f2.getPixel(centerX, centerY))
            assertNotEquals(f0.getPixel(0, 0), f2.getPixel(0, 0))
        } finally {
            decoder.clear()
        }

        // 4. Corrupt GIF fixture fails header parsing cleanly
        val broken = catalog.first { it.id == GiphyApi.BROKEN_GIF_ID }
        val brokenPayload =
            assertNotNull(GiphyGifBytes.payloadForUrlPath(pathFromUrl(broken.images.original.url)))
        assertEquals(GiphyGifBytes.CONTENT_TYPE_GIF, brokenPayload.second)
        val brokenHeader = CoreGifHeaderParser().setData(brokenPayload.first).parseHeader()
        assertEquals(CoreGifDecoder.STATUS_FORMAT_ERROR, brokenHeader.status)
        assertEquals(0, brokenHeader.frameCount)
    }

    @Test
    fun mockEngineAndTracker_serveGifPayloadsAndSimulateHttp500Errors() = runTest {
        val tracker = GiphyRequestTracker()
        val client = createGiphyOfflineHttpClient(tracker = tracker)
        try {
            val catalog = GiphyApi.defaultTrendingCatalog()
            val valid = catalog.first { it.id == "sunset-synth" }
            val broken = catalog.first { it.id == GiphyApi.BROKEN_GIF_ID }
            val httpError = catalog.first { it.id == GiphyApi.HTTP_ERROR_GIF_ID }

            val okResponse = client.get(valid.images.fixedWidth.url)
            assertEquals(HttpStatusCode.OK, okResponse.status)
            assertEquals(ContentType.Image.GIF, okResponse.contentType())
            val okBytes = okResponse.readRawBytes()
            val header = CoreGifHeaderParser().setData(okBytes).parseHeader()
            assertEquals(CoreGifDecoder.STATUS_OK, header.status)
            assertEquals(FOUR_FRAMES, header.frameCount)

            val corruptResponse = client.get(broken.images.original.url)
            assertEquals(HttpStatusCode.OK, corruptResponse.status)
            assertContentEquals(GiphyGifBytes.corruptGifBytes, corruptResponse.readRawBytes())

            val errResponse = client.get(httpError.images.original.url)
            assertEquals(HttpStatusCode.InternalServerError, errResponse.status)

            val notFoundResponse = client.get("${GiphyGifBytes.OFFLINE_HOST}/gifs/unknown/orig.gif")
            assertEquals(HttpStatusCode.NotFound, notFoundResponse.status)

            assertEquals(EXPECTED_FOUR_REQUESTS, tracker.totalRequests)
            assertEquals(EXPECTED_TWO_FAILURES, tracker.failedRequests)
            assertEquals(EXPECTED_FOUR_REQUESTS, tracker.requestedUrls.size)

            tracker.reset()
            assertEquals(0, tracker.totalRequests)
            assertEquals(0, tracker.failedRequests)
            assertTrue(tracker.requestedUrls.isEmpty())
        } finally {
            client.close()
        }
    }

    @Test
    fun giphyGlideModule_loadsRawGifBytesViaKtorAndMemoryCache() = runTest {
        val tracker = GiphyRequestTracker()
        val client = createGiphyOfflineHttpClient(tracker = tracker)
        val core =
            GlideCore.Builder()
                .installKtor(httpClient = client, closeClientOnShutdown = true)
                .registerModule(GiphyGlideModule)
                .components {
                    append(BufferedSource::class, BufferedSourceEncoder())
                    append(ByteArray::class, ByteArrayEncoder())
                }
                .build()
        try {
            val item = GiphyApi.defaultTrendingCatalog().first { it.id == "ocean-wave" }
            val urlRequest = ImageRequest(item.images.original.url, ByteArray::class)

            val firstResult = core.execute(urlRequest)
            val firstSuccess = assertIs<GlideResult.Success<ByteArray>>(firstResult)
            firstSuccess.use { success ->
                assertEquals(CoreDataSource.REMOTE, success.dataSource)
                val parsed = CoreGifHeaderParser().setData(success.value).parseHeader()
                assertEquals(CoreGifDecoder.STATUS_OK, parsed.status)
                assertEquals(item.images.original.width, parsed.width)
                assertEquals(item.images.original.height, parsed.height)
            }

            // Second request for the same URL hits memory cache without network fetch.
            val cachedResult = core.execute(urlRequest)
            val cachedSuccess = assertIs<GlideResult.Success<ByteArray>>(cachedResult)
            cachedSuccess.use { success ->
                assertEquals(CoreDataSource.MEMORY_CACHE, success.dataSource)
            }
            assertEquals(1, tracker.totalRequests)

            // Model-based GiphyResult request selects original.url for SIZE_ORIGINAL.
            val modelRequest = ImageRequest(item, ByteArray::class)
            val modelResult = core.execute(modelRequest)
            val modelSuccess = assertIs<GlideResult.Success<ByteArray>>(modelResult)
            modelSuccess.use { success ->
                assertEquals(CoreDataSource.REMOTE, success.dataSource)
                assertTrue(success.value.isNotEmpty())
            }
            assertEquals(2, tracker.totalRequests)

            // Second request with a new GiphyResult instance sharing id & images hits memory cache.
            val clonedItem =
                GiphyResult(
                    id = item.id,
                    title = "Different Title",
                    tags = listOf("other"),
                    images = item.images,
                    isBroken = true,
                )
            val clonedCachedResult = core.execute(ImageRequest(clonedItem, ByteArray::class))
            val clonedCachedSuccess = assertIs<GlideResult.Success<ByteArray>>(clonedCachedResult)
            clonedCachedSuccess.use { success ->
                assertEquals(CoreDataSource.MEMORY_CACHE, success.dataSource)
            }
            assertEquals(2, tracker.totalRequests)
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun giphyGlideModule_handlesErrorsAndByteArrayDecoderEdgeCases() = runTest {
        val tracker = GiphyRequestTracker()
        val client = createGiphyOfflineHttpClient(tracker = tracker)
        val core =
            GlideCore.Builder()
                .installKtor(httpClient = client, closeClientOnShutdown = true)
                .registerModule(GiphyGlideModule)
                .components {
                    append(BufferedSource::class, BufferedSourceEncoder())
                    append(ByteArray::class, ByteArrayEncoder())
                }
                .build()
        try {
            // HTTP 500 error item returns GlideResult.Failure.
            val errorItem =
                GiphyApi.defaultTrendingCatalog().first { it.id == GiphyApi.HTTP_ERROR_GIF_ID }
            val errorResult =
                core.execute(ImageRequest(errorItem.images.original.url, ByteArray::class))
            assertIs<GlideResult.Failure>(errorResult)

            // Verify PathByteArrayDecoder & BufferedSourceByteArrayDecoder edge cases.
            val bufferDecoder = BufferedSourceByteArrayDecoder()
            assertFalse(bufferDecoder.handles(Buffer(), CoreOptions()))
            assertNull(bufferDecoder.decode(Buffer(), 1, 1, CoreOptions()))

            val pathDecoder = PathByteArrayDecoder()
            val missingPath = "/nonexistent-kmp-giphy-fixture-path.gif".toPath()
            assertFalse(pathDecoder.handles(missingPath, CoreOptions()))
            assertNull(pathDecoder.decode(missingPath, 1, 1, CoreOptions()))
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun pathByteArrayDecoder_readsRegularFileAndReturnsByteArrayResource() {
        val pathDecoder = PathByteArrayDecoder()
        val payload =
            assertNotNull(GiphyGifBytes.payloadForUrlPath("/gifs/neon-pulse/original.gif"))
        val sampleBytes = payload.first
        val tempFile = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kmp-giphy-path-decoder-test.gif"
        val fs = platformFileSystem()
        try {
            fs.write(tempFile) { write(sampleBytes) }
            assertTrue(pathDecoder.handles(tempFile, CoreOptions()))
            val decoded = assertNotNull(pathDecoder.decode(tempFile, 1, 1, CoreOptions()))
            assertContentEquals(sampleBytes, decoded.get())
            assertEquals(sampleBytes.size, decoded.size)
            decoded.recycle()
        } finally {
            fs.delete(tempFile, mustExist = false)
        }
    }

    private fun verifyDisposalBackgroundPixels(image: GiphyImage) {
        val payload = assertNotNull(GiphyGifBytes.payloadForUrlPath(pathFromUrl(image.url)))
        val header = CoreGifHeaderParser().setData(payload.first).parseHeader()
        val decoder = CoreGifDecoder(header, payload.first)
        try {
            decoder.advance()
            val f0 = assertNotNull(decoder.getNextFrame())
            decoder.advance()
            val f1 = assertNotNull(decoder.getNextFrame())
            decoder.advance()
            val f2 = assertNotNull(decoder.getNextFrame())

            val bottomRightX = image.width - 1
            val bottomRightY = image.height - 1
            // Frame 0 paints full canvas primary; Frame 1 clears Frame 0 to bgColor outside (0,0).
            assertNotEquals(
                f0.getPixel(bottomRightX, bottomRightY),
                f1.getPixel(bottomRightX, bottomRightY),
            )
            assertEquals(header.bgColor, f1.getPixel(bottomRightX, bottomRightY))
            // Frame 2 clears Frame 1 top-left rect back to bgColor and paints bottom-right accent.
            assertEquals(header.bgColor, f2.getPixel(0, 0))
            assertNotEquals(header.bgColor, f2.getPixel(bottomRightX, bottomRightY))
        } finally {
            decoder.clear()
        }
    }

    private fun verifyVariantGif(
        image: GiphyImage,
        expectedFrameCount: Int,
        expectedNetscapeLoop: Int,
        expectedTotalIterations: Int,
        expectedDisposal: Int,
    ) {
        val payload = assertNotNull(GiphyGifBytes.payloadForUrlPath(pathFromUrl(image.url)))
        assertEquals(GiphyGifBytes.CONTENT_TYPE_GIF, payload.second)

        val header = CoreGifHeaderParser().setData(payload.first).parseHeader()
        assertEquals(CoreGifDecoder.STATUS_OK, header.status)
        assertEquals(image.width, header.width)
        assertEquals(image.height, header.height)
        assertEquals(expectedFrameCount, header.frameCount)
        assertEquals(expectedNetscapeLoop, header.loopCount)
        assertEquals(expectedDisposal, header.frames[0].dispose)

        val decoder = CoreGifDecoder(header, payload.first)
        try {
            assertEquals(expectedNetscapeLoop, decoder.getNetscapeLoopCount())
            assertEquals(expectedTotalIterations, decoder.getTotalIterationCount())

            val decodedFrames =
                List(expectedFrameCount) { frameIdx ->
                    decoder.advance()
                    val frame = assertNotNull(decoder.getNextFrame(), "Frame $frameIdx was null")
                    assertEquals(image.width, frame.width)
                    assertEquals(image.height, frame.height)
                    frame
                }
            for (i in 0 until decodedFrames.size - 1) {
                assertNotEquals(
                    decodedFrames[i],
                    decodedFrames[i + 1],
                    "Adjacent frames $i and ${i + 1} must differ visually",
                )
            }
        } finally {
            decoder.clear()
        }
    }

    private fun pathFromUrl(url: String): String = url.removePrefix(GiphyGifBytes.OFFLINE_HOST)

    private companion object {
        private const val ORIG_W = 96
        private const val ORIG_H = 72
        private const val FW_W = 64
        private const val FW_H = 48
        private const val FH_W = 48
        private const val FH_H = 64
        private const val MIN_CATALOG_ITEMS = 6
        private const val MIN_VALID_CATALOG_ITEMS = 6
        private const val EXPECTED_BROKEN_ITEMS = 2
        private const val TALL_TARGET_W = 44
        private const val TALL_TARGET_H = 70
        private const val WIDE_TARGET_W = 70
        private const val WIDE_TARGET_H = 44
        private const val TIE_TARGET_SIZE = 56
        private const val THREE_FRAMES = 3
        private const val FOUR_FRAMES = 4
        private const val FINITE_LOOP_TWO = 2
        private const val FINITE_TOTAL_ITERATIONS_THREE = 3
        private const val EXPECTED_FOUR_REQUESTS = 4
        private const val EXPECTED_TWO_FAILURES = 2
        private const val LARGE_ORIG_W = 500
        private const val LARGE_ORIG_H = 500
        private const val FEED_FW_W = 200
        private const val FEED_FW_H = 140
        private const val FEED_FH_W = 266
        private const val FEED_FH_H = 200
    }
}
