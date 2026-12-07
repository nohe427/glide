package com.bumptech.glide.samples.equivalence.svg

import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.PictureDrawable
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.Glide
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.target.Target
import com.bumptech.glide.request.transition.Transition
import com.bumptech.glide.samples.equivalence.EquivalenceColors
import com.bumptech.glide.samples.equivalence.EquivalenceFixtures
import com.bumptech.glide.samples.equivalence.EquivalenceGlide
import com.bumptech.glide.samples.equivalence.EquivalencePixels.asAndroidBitmap
import com.bumptech.glide.samples.equivalence.EquivalencePixels.assertGridRgbParity
import com.bumptech.glide.samples.equivalence.EquivalencePixels.assertNonEmptyPixels
import com.bumptech.glide.samples.equivalence.EquivalencePixels.renderToBitmap
import com.bumptech.glide.samples.equivalence.EquivalencePixels.sampleNormalized
import com.bumptech.glide.samples.equivalence.EquivalencePixels.toPixelBuffer
import com.bumptech.glide.samples.equivalence.HttpFixtureResponse
import com.bumptech.glide.samples.kmpsvg.SvgFixtures
import com.bumptech.glide.samples.kmpsvg.svg.LocalSvgModelLoader
import com.bumptech.glide.samples.kmpsvg.svg.SvgBufferedSourceDecoder
import com.bumptech.glide.samples.kmpsvg.svg.SvgDocument
import com.bumptech.glide.samples.kmpsvg.svg.SvgParseException
import com.bumptech.glide.samples.kmpsvg.svg.SvgParser
import com.bumptech.glide.samples.kmpsvg.svg.SvgSizing
import com.caverock.androidsvg.SVG
import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.BufferedSource
import okio.Path
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Side-by-side Robolectric equivalence tests comparing `:samples:svg` + `:library` + `androidsvg`
 * against `:samples:kmp-svg:shared` + `:glide-core` across component registration, real fixture
 * rendering (`android_toy_h.svg` and `GEOMETRIC_SVG`), `override(w, h)` scaling, malformed XML /
 * HTTP 500 error handling, and memory caching / eviction.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SvgPipelineEquivalenceTest {
    private lateinit var context: Context
    private val harnessesToDispose = mutableListOf<KmpSvgTestHarness>()
    private var previousSaxFactoryProperty: String? = null

    @BeforeTest
    fun setUp() {
        previousSaxFactoryProperty = installNamespaceAwareSaxFactory()
        context = ApplicationProvider.getApplicationContext()
    }

    @AfterTest
    fun tearDown() {
        EquivalenceGlide.tearDownLegacyGlide(context)
        harnessesToDispose.forEach { harness ->
            harness.core.shutdown()
            cleanupKmpSvgCache(context, harness.cacheDirName)
        }
        harnessesToDispose.clear()
        restoreSaxFactory(previousSaxFactoryProperty)
    }

    @Test
    fun customRegistryRegistrationDecodesSvgAndLeavesRasterPngPipelineIntact() = runBlocking {
        val toyBytes = EquivalenceFixtures.loadResourceBytes(ANDROID_TOY_RESOURCE_NAME)
        val pngBytes =
            EquivalenceFixtures.createSolidPngBytes(
                PNG_SIDE_PX,
                PNG_SIDE_PX,
                EquivalenceColors.BLUE,
            )
        val pngUrl = "https://glide-kmp-svg.local/raster/blue.png"

        val legacyLoader =
            LegacySvgUrlLoaderFactory(
                mapOf(SvgFixtures.REMOTE_VALID_URL to toyBytes, pngUrl to pngBytes)
            )
        val glide = initLegacySvgGlide(context, legacyLoader)
        val harness =
            createKmpSvgTestHarness(
                    context = context,
                    toySvgBytes = toyBytes,
                    extraRoutes =
                        mapOf(pngUrl to HttpFixtureResponse(pngBytes, contentType = "image/png")),
                )
                .also { harnessesToDispose.add(it) }

        verifyLegacyRegistryAndPng(glide, pngUrl)
        verifyKmpRegistryAndPng(harness.core, pngBytes, pngUrl)
    }

    @Test
    fun androidToySvgDecodesNonEmptyPixelsWithMatchingIntrinsicDimensions() = runBlocking {
        val rawToyBytes = EquivalenceFixtures.loadResourceBytes(ANDROID_TOY_RESOURCE_NAME)
        assertEquals(
            SvgFixtures.ANDROID_TOY_SVG.replace("\r\n", "\n").trim(),
            rawToyBytes.decodeToString().replace("\r\n", "\n").trim(),
        )
        initLegacySvgGlide(
            context,
            LegacySvgUrlLoaderFactory(mapOf(SvgFixtures.REMOTE_VALID_URL to rawToyBytes)),
        )
        val harness =
            createKmpSvgTestHarness(context = context, toySvgBytes = rawToyBytes).also {
                harnessesToDispose.add(it)
            }

        val legacyOutcome =
            EquivalenceGlide.awaitLegacyLoad(
                Glide.with(context)
                    .`as`(PictureDrawable::class.java)
                    .load(SvgFixtures.REMOTE_VALID_URL),
                width = Target.SIZE_ORIGINAL,
                height = Target.SIZE_ORIGINAL,
            )
        val drawable = assertNotNull(legacyOutcome.value)
        assertEquals(TOY_INTRINSIC_WIDTH, drawable.intrinsicWidth)
        assertEquals(TOY_INTRINSIC_HEIGHT, drawable.intrinsicHeight)
        val legacyBuffer =
            drawable
                .renderToBitmap(drawable.intrinsicWidth, drawable.intrinsicHeight)
                .toPixelBuffer()
        assertNonEmptyPixels(legacyBuffer.pixels, label = "legacy android_toy_h.svg")

        assertIs<GlideResult.Success<PlatformImage>>(
                harness.core.execute(
                    ImageRequest.Builder(SvgFixtures.REMOTE_VALID_URL, PlatformImage::class)
                        .config { override(CoreTarget.SIZE_ORIGINAL) }
                        .build()
                )
            )
            .use { success ->
                assertEquals(CoreDataSource.REMOTE, success.dataSource)
                val kmpBuffer = success.value.asAndroidBitmap().toPixelBuffer()
                assertEquals(TOY_INTRINSIC_WIDTH, kmpBuffer.width)
                assertEquals(TOY_INTRINSIC_HEIGHT, kmpBuffer.height)
                assertNonEmptyPixels(kmpBuffer.pixels, label = "kmp android_toy_h.svg")
                assertGridRgbParity(legacyBuffer, kmpBuffer, GRID_DIVISIONS, SVG_GRID_CHANNEL_DIFF)
            }
    }

    @Test
    fun geometricVectorShapesSvgMatchesRenderedRegionsAndDimensions() = runBlocking {
        initLegacySvgGlide(
            context,
            LegacySvgUrlLoaderFactory(
                mapOf(
                    SvgFixtures.REMOTE_GEOMETRIC_URL to
                        SvgFixtures.GEOMETRIC_SVG.encodeToByteArray()
                )
            ),
        )
        val harness = createKmpSvgTestHarness(context).also { harnessesToDispose.add(it) }

        val legacyOutcome =
            EquivalenceGlide.awaitLegacyLoad(
                Glide.with(context)
                    .`as`(PictureDrawable::class.java)
                    .load(SvgFixtures.REMOTE_GEOMETRIC_URL),
                width = Target.SIZE_ORIGINAL,
                height = Target.SIZE_ORIGINAL,
            )
        val drawable = assertNotNull(legacyOutcome.value)
        assertEquals(GEOM_WIDTH, drawable.intrinsicWidth)
        assertEquals(GEOM_HEIGHT, drawable.intrinsicHeight)
        val legacyBuffer = drawable.renderToBitmap(GEOM_WIDTH, GEOM_HEIGHT).toPixelBuffer()
        assertNonEmptyPixels(legacyBuffer.pixels, label = "legacy geometric svg")

        assertIs<GlideResult.Success<PlatformImage>>(
                harness.core.execute(
                    ImageRequest.Builder(SvgFixtures.REMOTE_GEOMETRIC_URL, PlatformImage::class)
                        .config { override(CoreTarget.SIZE_ORIGINAL) }
                        .build()
                )
            )
            .use { success ->
                val kmpBuffer = success.value.asAndroidBitmap().toPixelBuffer()
                assertEquals(GEOM_WIDTH, kmpBuffer.width)
                assertEquals(GEOM_HEIGHT, kmpBuffer.height)
                assertNonEmptyPixels(kmpBuffer.pixels, label = "kmp geometric svg")
                assertGridRgbParity(legacyBuffer, kmpBuffer, GRID_DIVISIONS, SVG_GRID_CHANNEL_DIFF)
                val circleX = CIRCLE_CENTER_X / GEOM_WIDTH.toFloat()
                val circleY = SHAPE_TOP_ROW_Y / GEOM_HEIGHT.toFloat()
                assertEquals(
                    sampleNormalized(legacyBuffer, circleX, circleY),
                    sampleNormalized(kmpBuffer, circleX, circleY),
                )
            }
    }

    @Test
    fun overrideScalingPreservesAspectRatioAndMatchesAcrossLegacyAndKmp() = runBlocking {
        val rawToyBytes = EquivalenceFixtures.loadResourceBytes(ANDROID_TOY_RESOURCE_NAME)
        initLegacySvgGlide(
            context,
            LegacySvgUrlLoaderFactory(
                mapOf(
                    SvgFixtures.REMOTE_VALID_URL to rawToyBytes,
                    SvgFixtures.REMOTE_GEOMETRIC_URL to
                        SvgFixtures.GEOMETRIC_SVG.encodeToByteArray(),
                )
            ),
        )
        val harness =
            createKmpSvgTestHarness(context, toySvgBytes = rawToyBytes).also {
                harnessesToDispose.add(it)
            }

        assertGeometricScalingParity(harness.core)
        assertToyScalingParity(harness.core, rawToyBytes)
    }

    @Test
    fun malformedXmlAndHttp500FailInBothWhileInvalidPathCommandProbesStrictness() = runBlocking {
        val brokenXmlUrl = "https://glide-kmp-svg.local/svg/broken-xml.svg"
        val htmlUrl = "https://glide-kmp-svg.local/svg/not-svg.html"
        val brokenXmlBytes = "<svg><rect width='10' height='10'".encodeToByteArray()
        val htmlBytes = "<html><body>Not an SVG</body></html>".encodeToByteArray()
        val malformedPathBytes = SvgFixtures.MALFORMED_SVG.encodeToByteArray()

        initLegacySvgGlide(
            context,
            LegacySvgUrlLoaderFactory(
                mapOf(
                    brokenXmlUrl to brokenXmlBytes,
                    htmlUrl to htmlBytes,
                    SvgFixtures.REMOTE_MALFORMED_URL to malformedPathBytes,
                    SvgFixtures.REMOTE_HTTP_ERROR_URL to null,
                )
            ),
        )
        val harness =
            createKmpSvgTestHarness(
                    context = context,
                    extraRoutes =
                        mapOf(
                            brokenXmlUrl to
                                HttpFixtureResponse(brokenXmlBytes, contentType = "image/svg+xml"),
                            htmlUrl to HttpFixtureResponse(htmlBytes, contentType = "text/html"),
                        ),
                )
                .also { harnessesToDispose.add(it) }

        for (url in listOf(brokenXmlUrl, htmlUrl, SvgFixtures.REMOTE_HTTP_ERROR_URL)) {
            assertFalse(
                EquivalenceGlide.awaitLegacyLoad(
                        Glide.with(context).`as`(PictureDrawable::class.java).load(url)
                    )
                    .isSuccess
            )
            assertIs<GlideResult.Failure>(
                harness.core.execute(
                    ImageRequest(model = url, transcodeClass = PlatformImage::class)
                )
            )
        }
        assertInvalidPathCommandDivergence(harness.core, malformedPathBytes)
    }

    private suspend fun assertInvalidPathCommandDivergence(
        core: GlideCore,
        malformedPathBytes: ByteArray,
    ) {
        // Strict KMP SvgParser fails on `INVALID_CMD` in path d; androidsvg stops parsing d
        // silently and yields a blank PictureDrawable without error.
        assertFailsWith<SvgParseException> { SvgParser.parse(SvgFixtures.MALFORMED_SVG) }
        assertIs<GlideResult.Failure>(
            core.execute(
                ImageRequest(
                    model = SvgFixtures.REMOTE_MALFORMED_URL,
                    transcodeClass = PlatformImage::class,
                )
            )
        )
        assertTrue(
            runCatching { SVG.getFromInputStream(ByteArrayInputStream(malformedPathBytes)) }
                .isSuccess
        )
        val legacyMalformed =
            EquivalenceGlide.awaitLegacyLoad(
                Glide.with(context)
                    .`as`(PictureDrawable::class.java)
                    .load(SvgFixtures.REMOTE_MALFORMED_URL)
            )
        assertTrue(legacyMalformed.isSuccess)
        val malformedPixels =
            assertNotNull(legacyMalformed.value).renderToBitmap().toPixelBuffer().pixels
        assertTrue(malformedPixels.all { (it and RGB_MASK) == 0 })
    }

    @Test
    fun memoryCacheHitOnReloadAndClearMemoryWorkConsistently() = runBlocking {
        val rawToyBytes = EquivalenceFixtures.loadResourceBytes(ANDROID_TOY_RESOURCE_NAME)
        val legacyLoader =
            LegacySvgUrlLoaderFactory(mapOf(SvgFixtures.REMOTE_VALID_URL to rawToyBytes))
        val glide = initLegacySvgGlide(context, legacyLoader)
        val harness =
            createKmpSvgTestHarness(context, toySvgBytes = rawToyBytes).also {
                harnessesToDispose.add(it)
            }
        val kmpRequest =
            ImageRequest.Builder(SvgFixtures.REMOTE_VALID_URL, PlatformImage::class)
                .config {
                    override(OVERRIDE_SQUARE_PX, OVERRIDE_SQUARE_PX)
                    diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                }
                .build()

        assertEquals(DataSource.REMOTE, awaitLegacySvgAndRelease(SvgFixtures.REMOTE_VALID_URL))
        executeKmpAndAssertSource(harness.core, kmpRequest, CoreDataSource.REMOTE)
        assertEquals(1, legacyLoader.records.size)
        assertEquals(1, harness.tracker.totalRequests)

        assertEquals(
            DataSource.MEMORY_CACHE,
            awaitLegacySvgAndRelease(SvgFixtures.REMOTE_VALID_URL),
        )
        executeKmpAndAssertSource(harness.core, kmpRequest, CoreDataSource.MEMORY_CACHE)
        assertEquals(1, legacyLoader.records.size)
        assertEquals(1, harness.tracker.totalRequests)

        glide.clearMemory()
        EquivalenceGlide.drainMainLooper()
        harness.core.clearMemory()
        assertEquals(0L, harness.core.memoryCache.currentSize)

        assertEquals(DataSource.REMOTE, awaitLegacySvgAndRelease(SvgFixtures.REMOTE_VALID_URL))
        executeKmpAndAssertSource(harness.core, kmpRequest, CoreDataSource.REMOTE)
        assertEquals(2, legacyLoader.records.size)
        assertEquals(2, harness.tracker.totalRequests)
    }

    private fun verifyLegacyRegistryAndPng(glide: Glide, pngUrl: String) {
        assertNotNull(
            glide.registry.getLoadPath(
                InputStream::class.java,
                SVG::class.java,
                PictureDrawable::class.java,
            )
        )
        val legacyPng =
            EquivalenceGlide.awaitLegacyLoad(Glide.with(context).asBitmap().load(pngUrl))
        assertTrue(legacyPng.isSuccess)
        assertEquals(PNG_SIDE_PX, assertNotNull(legacyPng.value).width)
    }

    private suspend fun verifyKmpRegistryAndPng(
        core: GlideCore,
        pngBytes: ByteArray,
        pngUrl: String,
    ) {
        assertTrue(
            core.registry.getModelLoaders(SvgFixtures.LOCAL_ANDROID_TOY_MODEL).any {
                it is LocalSvgModelLoader
            }
        )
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

        val decoder = SvgBufferedSourceDecoder()
        val pngBuffer = Buffer().write(pngBytes)
        val sizeBefore = pngBuffer.size
        assertFalse(decoder.handles(pngBuffer, CoreOptions()))
        assertEquals(sizeBefore, pngBuffer.size)

        assertIs<GlideResult.Success<PlatformImage>>(
                core.execute(ImageRequest(model = pngUrl, transcodeClass = PlatformImage::class))
            )
            .use { success ->
                val bmp = success.value.asAndroidBitmap()
                assertEquals(PNG_SIDE_PX, bmp.width)
                assertEquals(EquivalenceColors.BLUE, bmp.getPixel(0, 0))
            }
    }

    private suspend fun assertGeometricScalingParity(core: GlideCore) {
        assertScaledSvgParity(
            core,
            SvgScaleCase(
                url = SvgFixtures.REMOTE_GEOMETRIC_URL,
                requestedSize = GEOM_HALF_WIDTH to GEOM_HALF_HEIGHT,
                expectedSize = GEOM_HALF_WIDTH to GEOM_HALF_HEIGHT,
                label = "geometric half-scale",
            ),
        )
        assertScaledSvgParity(
            core,
            SvgScaleCase(
                url = SvgFixtures.REMOTE_GEOMETRIC_URL,
                requestedSize = OVERRIDE_SQUARE_PX to OVERRIDE_SQUARE_PX,
                expectedSize = OVERRIDE_SQUARE_PX to GEOM_SQUARE_FIT_HEIGHT,
                label = "geometric square fit",
            ),
        )
    }

    private suspend fun assertToyScalingParity(core: GlideCore, rawToyBytes: ByteArray) {
        val parsedToy = SvgParser.parse(rawToyBytes.decodeToString())
        assertEquals(
            TOY_SQUARE_FIT_WIDTH to OVERRIDE_SQUARE_PX,
            SvgSizing.resolveDimensions(parsedToy, OVERRIDE_SQUARE_PX, OVERRIDE_SQUARE_PX),
        )
        assertEquals(
            TOY_HALF_WIDTH to TOY_HALF_HEIGHT,
            SvgSizing.resolveDimensions(parsedToy, TOY_HALF_WIDTH, CoreTarget.SIZE_ORIGINAL),
        )
        assertScaledSvgParity(
            core,
            SvgScaleCase(
                url = SvgFixtures.REMOTE_VALID_URL,
                requestedSize = OVERRIDE_SQUARE_PX to OVERRIDE_SQUARE_PX,
                expectedSize = TOY_SQUARE_FIT_WIDTH to OVERRIDE_SQUARE_PX,
                label = "android_toy square fit",
            ),
        )
        assertScaledSvgParity(
            core,
            SvgScaleCase(
                url = SvgFixtures.REMOTE_VALID_URL,
                requestedSize = TOY_HALF_WIDTH to Target.SIZE_ORIGINAL,
                expectedSize = TOY_HALF_WIDTH to TOY_HALF_HEIGHT,
                label = "android_toy width-only",
                kmpHeight = CoreTarget.SIZE_ORIGINAL,
            ),
        )
    }

    private suspend fun assertScaledSvgParity(core: GlideCore, testCase: SvgScaleCase) {
        val (requestedWidth, requestedHeight) = testCase.requestedSize
        val (expectedWidth, expectedHeight) = testCase.expectedSize
        val legacyOutcome =
            EquivalenceGlide.awaitLegacyLoad(
                Glide.with(context).`as`(PictureDrawable::class.java).load(testCase.url),
                width = requestedWidth,
                height = requestedHeight,
            )
        val drawable = assertNotNull(legacyOutcome.value)
        assertEquals(expectedWidth, drawable.intrinsicWidth)
        assertEquals(expectedHeight, drawable.intrinsicHeight)
        val legacyBuffer = drawable.renderToBitmap(expectedWidth, expectedHeight).toPixelBuffer()
        assertNonEmptyPixels(legacyBuffer.pixels, label = "legacy ${testCase.label}")

        assertIs<GlideResult.Success<PlatformImage>>(
                core.execute(
                    ImageRequest.Builder(testCase.url, PlatformImage::class)
                        .config { override(requestedWidth, testCase.kmpHeight) }
                        .build()
                )
            )
            .use { success ->
                assertEquals(expectedWidth, success.value.width)
                assertEquals(expectedHeight, success.value.height)
                val kmpBuffer = success.value.asAndroidBitmap().toPixelBuffer()
                assertNonEmptyPixels(kmpBuffer.pixels, label = "kmp ${testCase.label}")
                assertGridRgbParity(
                    legacyBuffer,
                    kmpBuffer,
                    GRID_DIVISIONS,
                    SVG_GRID_CHANNEL_DIFF,
                    label = testCase.label,
                )
            }
    }

    private data class SvgScaleCase(
        val url: String,
        val requestedSize: Pair<Int, Int>,
        val expectedSize: Pair<Int, Int>,
        val label: String,
        val kmpHeight: Int = requestedSize.second,
    )

    private suspend fun executeKmpAndAssertSource(
        core: GlideCore,
        request: ImageRequest<PlatformImage>,
        expectedSource: CoreDataSource,
    ) {
        assertIs<GlideResult.Success<PlatformImage>>(core.execute(request)).use { success ->
            assertEquals(expectedSource, success.dataSource)
        }
    }

    private fun awaitLegacySvgAndRelease(url: String): DataSource {
        var resolvedSource: DataSource? = null
        var finished = false
        val target =
            object : CustomTarget<PictureDrawable>(OVERRIDE_SQUARE_PX, OVERRIDE_SQUARE_PX) {
                override fun onResourceReady(
                    resource: PictureDrawable,
                    transition: Transition<in PictureDrawable>?,
                ) {
                    finished = true
                }

                override fun onLoadFailed(errorDrawable: Drawable?) {
                    finished = true
                }

                override fun onLoadCleared(placeholder: Drawable?) = Unit
            }
        Glide.with(context)
            .`as`(PictureDrawable::class.java)
            .load(url)
            .diskCacheStrategy(DiskCacheStrategy.NONE)
            .addListener(
                object : RequestListener<PictureDrawable> {
                    override fun onLoadFailed(
                        e: GlideException?,
                        model: Any?,
                        target: Target<PictureDrawable>,
                        isFirstResource: Boolean,
                    ): Boolean {
                        finished = true
                        return false
                    }

                    override fun onResourceReady(
                        resource: PictureDrawable,
                        model: Any,
                        target: Target<PictureDrawable>,
                        dataSource: DataSource,
                        isFirstResource: Boolean,
                    ): Boolean {
                        resolvedSource = dataSource
                        finished = true
                        return false
                    }
                }
            )
            .into(target)
        EquivalenceGlide.awaitCondition { finished }
        Glide.with(context).clear(target)
        EquivalenceGlide.drainMainLooper()
        return assertNotNull(resolvedSource)
    }

    private companion object {
        private const val ANDROID_TOY_RESOURCE_NAME = "android_toy_h.svg"
        private const val PNG_SIDE_PX = 16
        private const val TOY_INTRINSIC_WIDTH = 640
        private const val TOY_INTRINSIC_HEIGHT = 960
        private const val TOY_HALF_WIDTH = 320
        private const val TOY_HALF_HEIGHT = 480
        private const val OVERRIDE_SQUARE_PX = 300
        private const val TOY_SQUARE_FIT_WIDTH = 200
        private const val GEOM_WIDTH = 240
        private const val GEOM_HEIGHT = 160
        private const val GEOM_HALF_WIDTH = 120
        private const val GEOM_HALF_HEIGHT = 80
        private const val GEOM_SQUARE_FIT_HEIGHT = 200
        private const val CIRCLE_CENTER_X = 52f
        private const val SHAPE_TOP_ROW_Y = 52f
        private const val GRID_DIVISIONS = 4
        private const val SVG_GRID_CHANNEL_DIFF = 12.0
        private const val RGB_MASK = 0x00FFFFFF
    }
}

private const val ROBOLECTRIC_SDK = 34
