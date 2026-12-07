package com.bumptech.glide.samples.equivalence.flickr

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.Glide
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.resource.bitmap.DownsampleStrategy
import com.bumptech.glide.samples.equivalence.EquivalenceFixtures
import com.bumptech.glide.samples.equivalence.EquivalenceGlide
import com.bumptech.glide.samples.equivalence.EquivalencePixels.asAndroidBitmap
import com.bumptech.glide.samples.equivalence.EquivalencePixels.assertBitmapParity
import com.bumptech.glide.samples.equivalence.EquivalencePixels.assertColorNear
import com.bumptech.glide.samples.equivalence.EquivalencePixels.sampleNormalized
import com.bumptech.glide.samples.equivalence.EquivalencePixels.toPixelBuffer
import com.bumptech.glide.samples.kmpflickr.FlickrSampleClient
import com.bumptech.glide.samples.kmpflickr.api.FlickrApi as KmpFlickrApi
import com.bumptech.glide.samples.kmpflickr.api.FlickrFixtures
import com.bumptech.glide.samples.kmpflickr.api.FlickrPhoto
import com.bumptech.glide.samples.kmpflickr.api.FlickrRequestTracker
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Side-by-side Robolectric equivalence tests comparing `:samples:flickr` + `:library` against
 * `:samples:kmp-flickr:shared` + `:glide-core` across size buckets, `override` downsampling, and
 * `alternateKeys` disk-cache reuse.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FlickrPipelineEquivalenceTest {
    private lateinit var context: Context
    private val clientsToDispose = mutableListOf<Pair<FlickrSampleClient, String>>()

    @BeforeTest
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        KmpFlickrApi.clearUrlCache()
    }

    @AfterTest
    fun tearDown() {
        EquivalenceGlide.tearDownLegacyGlide(context)
        clientsToDispose.forEach { (client, cacheDir) ->
            client.shutdown()
            cleanupKmpFlickrCache(context, cacheDir)
        }
        clientsToDispose.clear()
        KmpFlickrApi.clearUrlCache()
    }

    @Test
    fun sizeBucketsAndOfflinePixelOutputMatchAcrossThumbnailMediumAndFullRes() = runBlocking {
        val kmpPhoto = FlickrFixtures.PRIMARY_PHOTO
        val legacyFactory = LegacyFlickrUrlLoaderFactory()
        val tracker = FlickrRequestTracker()
        initLegacyFlickrGlide(context, legacyFactory)
        val kmpClient = createManagedKmpClient(KmpFlickrOfflineConfig(tracker = tracker))

        val buckets =
            listOf(
                Triple(THUMB_OVERRIDE_PX, "s", FlickrFixtures.THUMBNAIL_MARKER_ARGB),
                Triple(MEDIUM_OVERRIDE_PX, "m", FlickrFixtures.MEDIUM_MARKER_ARGB),
                Triple(FULL_OVERRIDE_PX, "b", FlickrFixtures.FULL_RES_MARKER_ARGB),
            )
        for (bucket in buckets) {
            assertCenterInsideBucketParity(
                kmpPhoto = kmpPhoto,
                kmpClient = kmpClient,
                legacyFactory = legacyFactory,
                tracker = tracker,
                bucket = bucket,
            )
        }
        assertDefaultStrategyUpscaleDivergence(kmpPhoto, kmpClient)
    }

    @Test
    fun overrideDownsamplingMatchesPowerOfTwoAndNonPowerOfTwoParity() = runBlocking {
        val kmpPhoto = FlickrFixtures.PRIMARY_PHOTO
        val quadrantBytes =
            EquivalenceFixtures.createQuadrantPngBytes(QUADRANT_SOURCE_PX, QUADRANT_SOURCE_PX)
        val customPaths =
            mapOf(
                extractUrlPath(
                    KmpFlickrApi.getPhotoUrl(kmpPhoto, DOWNSAMPLE_128_PX, DOWNSAMPLE_128_PX)
                ) to quadrantBytes,
                extractUrlPath(
                    KmpFlickrApi.getPhotoUrl(kmpPhoto, DOWNSAMPLE_90_PX, DOWNSAMPLE_90_PX)
                ) to quadrantBytes,
            )
        initLegacyFlickrGlide(
            context,
            LegacyFlickrUrlLoaderFactory(customBytesByPath = customPaths),
        )
        val kmpClient =
            createManagedKmpClient(KmpFlickrOfflineConfig(customBytesByPath = customPaths))

        assertPowerOfTwoDownsampleParity(kmpPhoto, kmpClient)
        assertNonPowerOfTwoDownsampleParity(kmpPhoto, kmpClient)
    }

    @Test
    fun alternateKeysReuseCachedFullResDiskEntryWhenRequestingSmallerBucket() = runBlocking {
        val kmpPhoto = FlickrFixtures.PRIMARY_PHOTO
        val legacyPhoto = LegacyFlickrBridge.toLegacyPhoto(kmpPhoto)
        val legacyFactory = LegacyFlickrUrlLoaderFactory()
        val tracker = FlickrRequestTracker()
        val glide = initLegacyFlickrGlide(context, legacyFactory)
        val kmpClient = createManagedKmpClient(KmpFlickrOfflineConfig(tracker = tracker))

        val legacyFull =
            EquivalenceGlide.awaitLegacyLoad(
                Glide.with(context)
                    .asBitmap()
                    .load(legacyPhoto)
                    .diskCacheStrategy(DiskCacheStrategy.DATA)
                    .dontTransform(),
                width = FULL_OVERRIDE_PX,
                height = FULL_OVERRIDE_PX,
            )
        assertTrue(legacyFull.isSuccess)
        assertEquals(DataSource.REMOTE, legacyFull.dataSource)

        executeKmpDataCached(kmpClient, kmpPhoto, FULL_OVERRIDE_PX, CoreDataSource.REMOTE)
        assertEquals(1, tracker.fullResRequests)

        glide.clearMemory()
        EquivalenceGlide.drainMainLooper()
        kmpClient.clearMemory()

        val legacyAltHit =
            EquivalenceGlide.awaitLegacyLoad(
                Glide.with(context)
                    .asBitmap()
                    .load(legacyPhoto)
                    .diskCacheStrategy(DiskCacheStrategy.DATA)
                    .dontTransform(),
                width = THUMB_OVERRIDE_PX,
                height = THUMB_OVERRIDE_PX,
            )
        assertEquals(DataSource.DATA_DISK_CACHE, legacyAltHit.dataSource)
        assertEquals(1, legacyFactory.records.size)
        val legacyPixels = assertNotNull(legacyAltHit.value).toPixelBuffer()
        assertColorNear(FlickrFixtures.FULL_RES_MARKER_ARGB, legacyPixels.pixels[0], tolerance = 0)

        executeKmpDataCached(kmpClient, kmpPhoto, THUMB_OVERRIDE_PX, CoreDataSource.DATA_DISK_CACHE)
        assertEquals(1, tracker.imageRequests)
    }

    private suspend fun assertCenterInsideBucketParity(
        kmpPhoto: FlickrPhoto,
        kmpClient: FlickrSampleClient,
        legacyFactory: LegacyFlickrUrlLoaderFactory,
        tracker: FlickrRequestTracker,
        bucket: Triple<Int, String, Int>,
    ) {
        val (overridePx, expectedKey, expectedMarker) = bucket
        val legacyPhoto = LegacyFlickrBridge.toLegacyPhoto(kmpPhoto)
        val legacyOutcome =
            EquivalenceGlide.awaitLegacyLoad(
                Glide.with(context)
                    .asBitmap()
                    .load(legacyPhoto)
                    .downsample(DownsampleStrategy.CENTER_INSIDE)
                    .dontTransform(),
                width = overridePx,
                height = overridePx,
            )
        val kmpOutcome =
            kmpClient.requestManager.glideCore.execute(
                ImageRequest.Builder(kmpPhoto, PlatformImage::class)
                    .config {
                        override(overridePx, overridePx)
                        option(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.CENTER_INSIDE)
                    }
                    .build()
            )
        assertEquals(DataSource.REMOTE, legacyOutcome.dataSource)
        val legacyBuffer = assertNotNull(legacyOutcome.value).toPixelBuffer()
        assertIs<GlideResult.Success<PlatformImage>>(kmpOutcome).use { success ->
            assertEquals(CoreDataSource.REMOTE, success.dataSource)
            val kmpBuffer = success.value.asAndroidBitmap().toPixelBuffer()
            assertColorNear(expectedMarker, legacyBuffer.pixels[0], tolerance = 0)
            assertColorNear(expectedMarker, kmpBuffer.pixels[0], tolerance = 0)
            assertBitmapParity(
                legacyBuffer,
                kmpBuffer,
                maxChannelDiff = 0,
                label = "flickr-$overridePx",
            )
        }
        assertEquals(expectedKey, legacyFactory.records.last().sizeKey)
        assertEquals(expectedKey, tracker.records.last().sizeKey)
    }

    private suspend fun assertDefaultStrategyUpscaleDivergence(
        kmpPhoto: FlickrPhoto,
        kmpClient: FlickrSampleClient,
    ) {
        val legacyDefault =
            EquivalenceGlide.awaitLegacyLoad(
                Glide.with(context)
                    .asBitmap()
                    .load(LegacyFlickrBridge.toLegacyPhoto(kmpPhoto))
                    .dontTransform(),
                width = THUMB_OVERRIDE_PX,
                height = THUMB_OVERRIDE_PX,
            )
        assertEquals(THUMB_OVERRIDE_PX, assertNotNull(legacyDefault.value).width)
        assertIs<GlideResult.Success<PlatformImage>>(
                kmpClient.requestManager.glideCore.execute(
                    ImageRequest.Builder(kmpPhoto, PlatformImage::class)
                        .config { override(THUMB_OVERRIDE_PX, THUMB_OVERRIDE_PX) }
                        .build()
                )
            )
            .use { assertEquals(THUMB_FIXTURE_PX, it.value.width) }
    }

    private suspend fun assertPowerOfTwoDownsampleParity(
        kmpPhoto: FlickrPhoto,
        kmpClient: FlickrSampleClient,
    ) {
        val legacy128 =
            EquivalenceGlide.awaitLegacyLoad(
                Glide.with(context)
                    .asBitmap()
                    .load(LegacyFlickrBridge.toLegacyPhoto(kmpPhoto))
                    .fitCenter(),
                width = DOWNSAMPLE_128_PX,
                height = DOWNSAMPLE_128_PX,
            )
        val legacyBuf128 = assertNotNull(legacy128.value).toPixelBuffer()
        assertIs<GlideResult.Success<PlatformImage>>(
                kmpClient.requestManager.glideCore.execute(
                    ImageRequest.Builder(kmpPhoto, PlatformImage::class)
                        .config { override(DOWNSAMPLE_128_PX, DOWNSAMPLE_128_PX) }
                        .build()
                )
            )
            .use { success ->
                val kmpBuf128 = success.value.asAndroidBitmap().toPixelBuffer()
                assertEquals(DOWNSAMPLE_128_PX, legacyBuf128.width)
                assertEquals(DOWNSAMPLE_128_PX, kmpBuf128.width)
                assertBitmapParity(legacyBuf128, kmpBuf128, maxChannelDiff = PIXEL_TOLERANCE)
            }
    }

    private suspend fun assertNonPowerOfTwoDownsampleParity(
        kmpPhoto: FlickrPhoto,
        kmpClient: FlickrSampleClient,
    ) {
        val legacy90 =
            EquivalenceGlide.awaitLegacyLoad(
                Glide.with(context)
                    .asBitmap()
                    .load(LegacyFlickrBridge.toLegacyPhoto(kmpPhoto))
                    .fitCenter(),
                width = DOWNSAMPLE_90_PX,
                height = DOWNSAMPLE_90_PX,
            )
        val legacyBuf90 = assertNotNull(legacy90.value).toPixelBuffer()
        assertEquals(DOWNSAMPLE_90_PX, legacyBuf90.width)
        assertEquals(DOWNSAMPLE_90_PX, legacyBuf90.height)
        assertIs<GlideResult.Success<PlatformImage>>(
                kmpClient.requestManager.glideCore.execute(
                    ImageRequest.Builder(kmpPhoto, PlatformImage::class)
                        .config { override(DOWNSAMPLE_90_PX, DOWNSAMPLE_90_PX) }
                        .build()
                )
            )
            .use { success ->
                val kmpBuf90 = success.value.asAndroidBitmap().toPixelBuffer()
                assertEquals(DOWNSAMPLE_90_PX, kmpBuf90.width)
                assertEquals(DOWNSAMPLE_90_PX, kmpBuf90.height)
                for ((nx, ny) in QUADRANT_SAMPLE_COORDS) {
                    assertColorNear(
                        expectedArgb = sampleNormalized(legacyBuf90, nx, ny),
                        actualArgb = sampleNormalized(kmpBuf90, nx, ny),
                        tolerance = PIXEL_TOLERANCE,
                    )
                }
            }
    }

    private suspend fun executeKmpDataCached(
        kmpClient: FlickrSampleClient,
        kmpPhoto: FlickrPhoto,
        overridePx: Int,
        expectedSource: CoreDataSource,
    ) {
        val request =
            ImageRequest.Builder(kmpPhoto, PlatformImage::class)
                .config {
                    override(overridePx, overridePx)
                    diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                }
                .build()
        assertIs<GlideResult.Success<PlatformImage>>(
                kmpClient.requestManager.glideCore.execute(request)
            )
            .use { success ->
                assertEquals(expectedSource, success.dataSource)
                assertColorNear(
                    FlickrFixtures.FULL_RES_MARKER_ARGB,
                    success.value.asAndroidBitmap().getPixel(0, 0),
                    tolerance = 0,
                )
            }
    }

    private fun createManagedKmpClient(config: KmpFlickrOfflineConfig): FlickrSampleClient {
        val cacheDir = "kmp_flickr_equiv_${System.nanoTime()}"
        return createOfflineKmpFlickrClient(context, cacheDir, config).also {
            clientsToDispose.add(it to cacheDir)
        }
    }

    private companion object {
        private const val THUMB_OVERRIDE_PX = 75
        private const val THUMB_FIXTURE_PX = 24
        private const val MEDIUM_OVERRIDE_PX = 240
        private const val FULL_OVERRIDE_PX = 1024
        private const val DOWNSAMPLE_128_PX = 128
        private const val DOWNSAMPLE_90_PX = 90
        private const val QUADRANT_SOURCE_PX = 256
        private const val PIXEL_TOLERANCE = 4
        private const val QUAD_LOW = 0.25f
        private const val QUAD_HIGH = 0.75f
        private val QUADRANT_SAMPLE_COORDS =
            listOf(
                QUAD_LOW to QUAD_LOW,
                QUAD_HIGH to QUAD_LOW,
                QUAD_LOW to QUAD_HIGH,
                QUAD_HIGH to QUAD_HIGH,
            )
    }
}

private const val ROBOLECTRIC_SDK = 34
