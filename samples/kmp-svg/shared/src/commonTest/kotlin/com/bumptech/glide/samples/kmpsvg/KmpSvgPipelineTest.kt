package com.bumptech.glide.samples.kmpsvg

import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.engine.CoreDataCacheKey
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.ExistingFilePathModelLoader
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.signature.CoreEmptySignature
import com.bumptech.glide.samples.kmpsvg.svg.LocalSvgModel
import com.bumptech.glide.samples.kmpsvg.svg.LocalSvgModelLoader
import com.bumptech.glide.samples.kmpsvg.svg.MAX_SVG_XML_BYTES
import com.bumptech.glide.samples.kmpsvg.svg.SvgBufferedSourceDecoder
import com.bumptech.glide.samples.kmpsvg.svg.SvgDocument
import com.bumptech.glide.samples.kmpsvg.svg.SvgParseException
import com.bumptech.glide.samples.kmpsvg.svg.SvgParser
import com.bumptech.glide.samples.kmpsvg.svg.SvgPathDecoder
import com.bumptech.glide.samples.kmpsvg.svg.SvgSizing
import com.bumptech.glide.samples.kmpsvg.svg.rasterizeSvgToPlatformImage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.BufferedSource
import okio.Path

/**
 * Shared cross-platform integration test suite verifying the pure-KMP SVG pipeline (local models,
 * Ktor `MockEngine`, aspect-preserving `override`, malformed error handling, memory cache, and
 * `ExistingFilePathModelLoader` + `SvgPathDecoder` disk cache) on both Desktop JVM and Android.
 */
abstract class KmpSvgPipelineTest {
    @Test
    fun localSvgModelsDecodeViaRegisteredSvgComponentsWithNonTransparentPixels() = runTest {
        withPipelineCore { core, tracker ->
            val loaders = core.registry.getModelLoaders(SvgFixtures.LOCAL_ANDROID_TOY_MODEL)
            assertTrue(loaders.any { it is LocalSvgModelLoader })
            assertNotNull(
                core.registry.getLoadPath(
                    BufferedSource::class,
                    SvgDocument::class,
                    PlatformImage::class,
                )
            )
            assertNotNull(
                core.registry.getLoadPath(Path::class, SvgDocument::class, PlatformImage::class)
            )

            val toyRequest =
                ImageRequest.Builder(SvgFixtures.LOCAL_ANDROID_TOY_MODEL, PlatformImage::class)
                    .config { override(CoreTarget.SIZE_ORIGINAL) }
                    .build()
            val toyResult = assertIs<GlideResult.Success<PlatformImage>>(core.execute(toyRequest))
            toyResult.use { success ->
                assertEquals(CoreDataSource.LOCAL, success.dataSource)
                assertEquals(TOY_INTRINSIC_WIDTH, success.value.width)
                assertEquals(TOY_INTRINSIC_HEIGHT, success.value.height)
                assertTrue(
                    countNonTransparentPixels(success.value) > 0,
                    "Expected rasterized local android_toy_h.svg to contain non-transparent pixels",
                )
            }

            val geometricRequest =
                ImageRequest.Builder(SvgFixtures.LOCAL_GEOMETRIC_MODEL, PlatformImage::class)
                    .config { override(CoreTarget.SIZE_ORIGINAL) }
                    .build()
            val geometricResult =
                assertIs<GlideResult.Success<PlatformImage>>(core.execute(geometricRequest))
            geometricResult.use { success ->
                assertEquals(CoreDataSource.LOCAL, success.dataSource)
                assertTrue(success.value.width > 0)
                assertTrue(success.value.height > 0)
                assertTrue(
                    countNonTransparentPixels(success.value) > 0,
                    "Expected rasterized local geometric SVG to contain non-transparent pixels",
                )
            }

            assertEquals(0, tracker.totalRequests)
        }
    }

    @Test
    fun remoteValidAndGeometricUrlsDecodeViaKtorMockEngineWithNonTransparentPixels() = runTest {
        withPipelineCore { core, tracker ->
            val validRequest =
                ImageRequest.Builder(SvgFixtures.REMOTE_VALID_URL, PlatformImage::class)
                    .config { override(CoreTarget.SIZE_ORIGINAL) }
                    .build()
            val validResult =
                assertIs<GlideResult.Success<PlatformImage>>(core.execute(validRequest))
            validResult.use { success ->
                assertEquals(CoreDataSource.REMOTE, success.dataSource)
                assertEquals(TOY_INTRINSIC_WIDTH, success.value.width)
                assertEquals(TOY_INTRINSIC_HEIGHT, success.value.height)
                assertTrue(countNonTransparentPixels(success.value) > 0)
            }

            val geometricRequest =
                ImageRequest.Builder(SvgFixtures.REMOTE_GEOMETRIC_URL, PlatformImage::class)
                    .config { override(CoreTarget.SIZE_ORIGINAL) }
                    .build()
            val geometricResult =
                assertIs<GlideResult.Success<PlatformImage>>(core.execute(geometricRequest))
            geometricResult.use { success ->
                assertEquals(CoreDataSource.REMOTE, success.dataSource)
                assertTrue(success.value.width > 0)
                assertTrue(success.value.height > 0)
                assertTrue(countNonTransparentPixels(success.value) > 0)
            }

            assertEquals(EXPECTED_TWO_REQUESTS, tracker.totalRequests)
            assertEquals(0, tracker.failedRequests)
        }
    }

    @Test
    fun overrideDimensionsRasterizeSvgPreservingAspectRatio() = runTest {
        val parsedToy = SvgParser.parse(SvgFixtures.ANDROID_TOY_SVG)
        assertEquals(
            EXPECTED_SQUARE_FIT_WIDTH to EXPECTED_SQUARE_FIT_HEIGHT,
            SvgSizing.resolveDimensions(parsedToy, OVERRIDE_SQUARE_SIZE, OVERRIDE_SQUARE_SIZE),
        )
        val resizedDoc =
            parsedToy.withRenderSize(EXPECTED_SQUARE_FIT_WIDTH, EXPECTED_SQUARE_FIT_HEIGHT)
        assertEquals(EXPECTED_SQUARE_FIT_WIDTH, resizedDoc.renderWidth)
        assertEquals(EXPECTED_SQUARE_FIT_HEIGHT, resizedDoc.renderHeight)

        withPipelineCore { core, _ ->
            val squareOverrideLocal =
                ImageRequest.Builder(SvgFixtures.LOCAL_ANDROID_TOY_MODEL, PlatformImage::class)
                    .config { override(OVERRIDE_SQUARE_SIZE, OVERRIDE_SQUARE_SIZE) }
                    .build()
            val squareResult =
                assertIs<GlideResult.Success<PlatformImage>>(core.execute(squareOverrideLocal))
            squareResult.use { success ->
                assertEquals(EXPECTED_SQUARE_FIT_WIDTH, success.value.width)
                assertEquals(EXPECTED_SQUARE_FIT_HEIGHT, success.value.height)
                assertTrue(countNonTransparentPixels(success.value) > 0)
            }

            val exactOverrideRemote =
                ImageRequest.Builder(SvgFixtures.REMOTE_VALID_URL, PlatformImage::class)
                    .config { override(OVERRIDE_EXACT_WIDTH, OVERRIDE_EXACT_HEIGHT) }
                    .build()
            val exactResult =
                assertIs<GlideResult.Success<PlatformImage>>(core.execute(exactOverrideRemote))
            exactResult.use { success ->
                assertEquals(OVERRIDE_EXACT_WIDTH, success.value.width)
                assertEquals(OVERRIDE_EXACT_HEIGHT, success.value.height)
                assertTrue(countNonTransparentPixels(success.value) > 0)
            }
        }
    }

    @Test
    fun malformedSvgAndHttpErrorsYieldGlideFailureWithoutSniffingRasterFormats() = runTest {
        assertFailsWith<SvgParseException> { SvgParser.parse(SvgFixtures.MALFORMED_SVG) }

        val decoder = SvgBufferedSourceDecoder()
        val pngBuffer = Buffer().write(PNG_HEADER_BYTES)
        val pngSizeBefore = pngBuffer.size
        assertFalse(decoder.handles(pngBuffer, CoreOptions()))
        assertEquals(pngSizeBefore, pngBuffer.size)

        val svgBuffer = Buffer().writeUtf8("<svg width='10' height='10'/>")
        val svgSizeBefore = svgBuffer.size
        assertTrue(decoder.handles(svgBuffer, CoreOptions()))
        assertEquals(svgSizeBefore, svgBuffer.size)

        withPipelineCore { core, tracker ->
            val malformedRemoteResult =
                core.execute(
                    ImageRequest(
                        model = SvgFixtures.REMOTE_MALFORMED_URL,
                        transcodeClass = PlatformImage::class,
                    )
                )
            assertIs<GlideResult.Failure>(malformedRemoteResult)

            val malformedLocal =
                LocalSvgModel(
                    id = "malformed_local_test",
                    label = "Malformed Local SVG",
                    svgContent = SvgFixtures.MALFORMED_SVG,
                )
            val malformedLocalResult =
                core.execute(
                    ImageRequest(model = malformedLocal, transcodeClass = PlatformImage::class)
                )
            assertIs<GlideResult.Failure>(malformedLocalResult)

            val httpErrorResult =
                core.execute(
                    ImageRequest(
                        model = SvgFixtures.REMOTE_HTTP_ERROR_URL,
                        transcodeClass = PlatformImage::class,
                    )
                )
            assertIs<GlideResult.Failure>(httpErrorResult)
            assertEquals(EXPECTED_TWO_REQUESTS, tracker.totalRequests)
            assertEquals(1, tracker.failedRequests)
        }
    }

    @Test
    fun memoryAndDiskCacheHitsAndClearCacheReloadWorkDeterministically() = runTest {
        withPipelineCore { core, tracker ->
            val remoteRequest =
                ImageRequest.Builder(SvgFixtures.REMOTE_VALID_URL, PlatformImage::class)
                    .config { override(OVERRIDE_SQUARE_SIZE, OVERRIDE_SQUARE_SIZE) }
                    .build()

            assertRemoteLoadPopulatesDiskCache(core, tracker, remoteRequest)
            assertMemoryAndDiskCacheHitsThenClearReload(core, tracker, remoteRequest)

            val localRequest =
                ImageRequest.Builder(SvgFixtures.LOCAL_ANDROID_TOY_MODEL, PlatformImage::class)
                    .config { override(OVERRIDE_SQUARE_SIZE, OVERRIDE_SQUARE_SIZE) }
                    .build()
            val firstLocal =
                assertIs<GlideResult.Success<PlatformImage>>(core.execute(localRequest))
            firstLocal.use { assertEquals(CoreDataSource.LOCAL, it.dataSource) }
            val cachedLocal =
                assertIs<GlideResult.Success<PlatformImage>>(core.execute(localRequest))
            cachedLocal.use { assertEquals(CoreDataSource.MEMORY_CACHE, it.dataSource) }
        }
    }

    @Test
    fun oversizedSvgDimensionsDownsampleCleanlyEndToEnd() = runTest {
        withPipelineCore { core, _ ->
            val extremeAspectSvg =
                "<svg width='1' height='10000000'>" +
                    "<rect width='1' height='10000000' fill='#ff0000'/></svg>"
            val parsedExtreme = SvgParser.parse(extremeAspectSvg)
            val directExtreme =
                rasterizeSvgToPlatformImage(
                    parsedExtreme,
                    parsedExtreme.renderWidth,
                    parsedExtreme.renderHeight,
                )
            assertEquals(1, directExtreme.width)
            assertEquals(SvgSizing.MAX_RENDER_EDGE_PX, directExtreme.height)

            val extremeAspectModel =
                LocalSvgModel(
                    id = "extreme_aspect",
                    label = "Extreme Aspect SVG",
                    svgContent = extremeAspectSvg,
                )
            val extremeRequest =
                ImageRequest.Builder(extremeAspectModel, PlatformImage::class)
                    .config {
                        override(CoreTarget.SIZE_ORIGINAL)
                        diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                    }
                    .build()
            assertIs<GlideResult.Success<PlatformImage>>(core.execute(extremeRequest)).use { success
                ->
                assertEquals(1, success.value.width)
                assertEquals(SvgSizing.MAX_RENDER_EDGE_PX, success.value.height)
            }

            val hugeModel =
                LocalSvgModel(
                    id = "huge_square",
                    label = "Huge Square SVG",
                    svgContent =
                        "<svg width='50000' height='25000'>" +
                            "<rect width='50000' height='25000' fill='#00ff00'/></svg>",
                )
            val hugeOverrideRequest =
                ImageRequest.Builder(hugeModel, PlatformImage::class)
                    .config {
                        override(OVERRIDE_EXACT_WIDTH, OVERRIDE_EXACT_WIDTH)
                        diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                    }
                    .build()
            assertIs<GlideResult.Success<PlatformImage>>(core.execute(hugeOverrideRequest)).use {
                success ->
                assertEquals(OVERRIDE_EXACT_WIDTH, success.value.width)
                assertEquals(OVERRIDE_EXACT_WIDTH / 2, success.value.height)
                assertTrue(countNonTransparentPixels(success.value) > 0)
            }
        }
    }

    @Test
    fun namespacedDoctypeSvgWithLeadingWhitespaceWorksEndToEnd() = runTest {
        withPipelineCore { core, _ ->
            val namespacedDoctypeSvg =
                " ".repeat(WHITESPACE_PREFIX_LEN) +
                    "<!DOCTYPE svg [ <!-- W3C's DTD comment --> ]>" +
                    "<svg:svg xmlns:svg='http://www.w3.org/2000/svg' width='64' height='64'>" +
                    "<svg:rect width='64' height='64' fill='#0000ff'/></svg:svg>"
            val namespacedModel =
                LocalSvgModel("ns_doctype", "Namespaced DOCTYPE SVG", namespacedDoctypeSvg)
            assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(
                        ImageRequest.Builder(namespacedModel, PlatformImage::class)
                            .config { override(CoreTarget.SIZE_ORIGINAL) }
                            .build()
                    )
                )
                .use { success ->
                    assertEquals(NAMESPACED_SIZE, success.value.width)
                    assertEquals(NAMESPACED_SIZE, success.value.height)
                    assertTrue(countNonTransparentPixels(success.value) > 0)
                }
        }
    }

    @Test
    fun oversizedXmlPayloadsFailCleanlyInPathDecoderAndPipeline() = runTest {
        withPipelineCore { core, _ ->
            val oversizedXmlBytes =
                buildString(MAX_SVG_XML_BYTES + EXTRA_BYTES) {
                        append("<svg width='10' height='10'><!-- ")
                        repeat(MAX_SVG_XML_BYTES) { append('a') }
                        append(" --></svg>")
                    }
                    .encodeToByteArray()
            val oversizedDiskKey =
                CoreDataCacheKey(
                    CoreGlideUrl("https://glide-kmp-svg.local/oversized.svg"),
                    CoreEmptySignature,
                )
            core.diskCache.put(oversizedDiskKey) { sink ->
                sink.write(oversizedXmlBytes)
                true
            }
            val oversizedSnap = assertNotNull(core.diskCache.get(oversizedDiskKey))
            oversizedSnap.use { snap ->
                val path = assertNotNull(snap.filePath)
                val pathDecoder = SvgPathDecoder()
                assertTrue(pathDecoder.handles(path, CoreOptions()))
                assertFailsWith<SvgParseException> {
                    pathDecoder.decode(path, NAMESPACED_SIZE, NAMESPACED_SIZE, CoreOptions())
                }
            }

            val oversizedLocalModel =
                LocalSvgModel("oversized_xml", "Oversized XML", oversizedXmlBytes.decodeToString())
            val oversizedLocalResult =
                core.execute(
                    ImageRequest.Builder(oversizedLocalModel, PlatformImage::class)
                        .config { diskCacheStrategy(CoreDiskCacheStrategy.NONE) }
                        .build()
                )
            assertIs<GlideResult.Failure>(oversizedLocalResult)
        }
    }

    private suspend fun assertRemoteLoadPopulatesDiskCache(
        core: GlideCore,
        tracker: SvgRequestTracker,
        remoteRequest: ImageRequest<PlatformImage>,
    ) {
        val firstRemote = assertIs<GlideResult.Success<PlatformImage>>(core.execute(remoteRequest))
        firstRemote.use { success ->
            assertEquals(CoreDataSource.REMOTE, success.dataSource)
            assertEquals(EXPECTED_SQUARE_FIT_WIDTH, success.value.width)
            assertEquals(EXPECTED_SQUARE_FIT_HEIGHT, success.value.height)
            assertTrue(countNonTransparentPixels(success.value) > 0)
        }
        assertEquals(1, tracker.totalRequests)

        val diskKey =
            CoreDataCacheKey(CoreGlideUrl(SvgFixtures.REMOTE_VALID_URL), CoreEmptySignature)
        val snapshot =
            assertNotNull(
                core.diskCache.get(diskKey),
                "Expected remote SVG source data to be cached on disk",
            )
        snapshot.use { snap ->
            val filePath = assertNotNull(snap.filePath)
            assertTrue(
                core.registry.getModelLoaders(filePath).any { it is ExistingFilePathModelLoader },
                "Expected ExistingFilePathModelLoader to handle cached Path",
            )
            assertTrue(SvgPathDecoder().handles(filePath, CoreOptions()))
        }
    }

    private suspend fun assertMemoryAndDiskCacheHitsThenClearReload(
        core: GlideCore,
        tracker: SvgRequestTracker,
        remoteRequest: ImageRequest<PlatformImage>,
    ) {
        val memoryHit = assertIs<GlideResult.Success<PlatformImage>>(core.execute(remoteRequest))
        memoryHit.use { success ->
            assertEquals(CoreDataSource.MEMORY_CACHE, success.dataSource)
            assertEquals(EXPECTED_SQUARE_FIT_WIDTH, success.value.width)
            assertEquals(EXPECTED_SQUARE_FIT_HEIGHT, success.value.height)
        }
        assertEquals(1, tracker.totalRequests)

        core.clearMemory()
        val diskHit = assertIs<GlideResult.Success<PlatformImage>>(core.execute(remoteRequest))
        diskHit.use { success ->
            assertEquals(CoreDataSource.DATA_DISK_CACHE, success.dataSource)
            assertEquals(EXPECTED_SQUARE_FIT_WIDTH, success.value.width)
            assertEquals(EXPECTED_SQUARE_FIT_HEIGHT, success.value.height)
            assertTrue(countNonTransparentPixels(success.value) > 0)
        }
        assertEquals(1, tracker.totalRequests)

        core.clearMemory()
        core.clearDiskCache()
        val reloadedRemote =
            assertIs<GlideResult.Success<PlatformImage>>(core.execute(remoteRequest))
        reloadedRemote.use { success ->
            assertEquals(CoreDataSource.REMOTE, success.dataSource)
            assertEquals(EXPECTED_SQUARE_FIT_WIDTH, success.value.width)
            assertEquals(EXPECTED_SQUARE_FIT_HEIGHT, success.value.height)
            assertTrue(countNonTransparentPixels(success.value) > 0)
        }
        assertEquals(EXPECTED_TWO_REQUESTS, tracker.totalRequests)
    }

    private suspend fun withPipelineCore(
        block: suspend (core: GlideCore, tracker: SvgRequestTracker) -> Unit
    ) {
        val platformContext = createTempPlatformContext()
        val tracker = SvgRequestTracker()
        val client = createOfflineSvgHttpClient(tracker = tracker)
        val core =
            createSvgGlideCore(
                platformContext = platformContext,
                httpClient = client,
                closeClientOnShutdown = true,
            )
        try {
            block(core, tracker)
        } finally {
            withContext(NonCancellable) { core.clearDiskCache() }
            core.shutdown()
            cleanupPlatformContext(platformContext)
        }
    }

    private companion object {
        private const val TOY_INTRINSIC_WIDTH = 640
        private const val TOY_INTRINSIC_HEIGHT = 960
        private const val OVERRIDE_SQUARE_SIZE = 300
        private const val EXPECTED_SQUARE_FIT_WIDTH = 200
        private const val EXPECTED_SQUARE_FIT_HEIGHT = 300
        private const val OVERRIDE_EXACT_WIDTH = 320
        private const val OVERRIDE_EXACT_HEIGHT = 480
        private const val EXPECTED_TWO_REQUESTS = 2
        private const val WHITESPACE_PREFIX_LEN = 128
        private const val NAMESPACED_SIZE = 64
        private const val EXTRA_BYTES = 64
        private val PNG_HEADER_BYTES =
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    }
}
