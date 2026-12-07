package com.bumptech.glide.samples.kmpflickr.api

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.samples.kmpflickr.FlickrPlatformContext
import com.bumptech.glide.samples.kmpflickr.createFlickrGlideCore
import com.bumptech.glide.samples.kmpflickr.createOfflineFlickrHttpClient
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import okio.BufferedSource

/** Pure-KMP unit tests for [FlickrModelLoader] and [FlickrModelLoader.Factory]. */
class FlickrModelLoaderTest {
    @Test
    fun buildLoadDataPopulatesSizedPrimaryKeyAndLargerAlternateKeys() {
        val delegate = RecordingUrlLoader()
        val loader = FlickrModelLoader(delegate)
        val photo = FlickrFixtures.PRIMARY_PHOTO

        assertTrue(loader.handles(photo))

        val thumbLoadData =
            assertNotNull(loader.buildLoadData(photo, SIZE_75, SIZE_75, CoreOptions()))
        assertEquals(CoreGlideUrl(photo.thumbnailUrl), thumbLoadData.sourceKey)
        assertEquals(
            photo.alternateUrls(SIZE_75, SIZE_75).map { CoreGlideUrl(it) },
            thumbLoadData.alternateKeys,
        )
        assertEquals(CoreGlideUrl(photo.thumbnailUrl), delegate.lastRequestedUrl)

        val originalLoadData =
            assertNotNull(
                loader.buildLoadData(
                    photo,
                    CoreTarget.SIZE_ORIGINAL,
                    CoreTarget.SIZE_ORIGINAL,
                    CoreOptions(),
                )
            )
        assertEquals(CoreGlideUrl(photo.fullUrl), originalLoadData.sourceKey)
        assertTrue(originalLoadData.alternateKeys.isEmpty())
    }

    @Test
    fun buildLoadDataReturnsNullWhenDelegateReturnsNull() {
        val delegate = RecordingUrlLoader(returnNull = true)
        val loader = FlickrModelLoader(delegate)

        assertNull(
            loader.buildLoadData(FlickrFixtures.PRIMARY_PHOTO, SIZE_75, SIZE_75, CoreOptions())
        )
    }

    @Test
    fun factoryBuildsFlickrModelLoaderFromMultiModelLoaderFactory() {
        val multiFactory = CoreMultiModelLoaderFactory()
        multiFactory.append(
            CoreGlideUrl::class,
            BufferedSource::class,
            object : CoreModelLoaderFactory<CoreGlideUrl, BufferedSource> {
                override fun build(
                    multiFactory: CoreMultiModelLoaderFactory
                ): CoreModelLoader<CoreGlideUrl, BufferedSource> = RecordingUrlLoader()

                override fun teardown() = Unit
            },
        )
        val factory = FlickrModelLoader.Factory()
        multiFactory.append(FlickrPhoto::class, BufferedSource::class, factory)

        val loader = factory.build(multiFactory)
        val photo = FlickrFixtures.PRIMARY_PHOTO
        val loadData = assertNotNull(loader.buildLoadData(photo, SIZE_240, SIZE_240, CoreOptions()))
        assertEquals(CoreGlideUrl(photo.urlForSizeKey("m")), loadData.sourceKey)
        assertEquals(
            listOf("n", "z", "b").map { CoreGlideUrl(photo.urlForSizeKey(it)) },
            loadData.alternateKeys,
        )
        factory.teardown()
    }

    private class RecordingUrlLoader(private val returnNull: Boolean = false) :
        CoreModelLoader<CoreGlideUrl, BufferedSource> {
        var lastRequestedUrl: CoreGlideUrl? = null

        override fun handles(model: CoreGlideUrl): Boolean = true

        override fun buildLoadData(
            model: CoreGlideUrl,
            width: Int,
            height: Int,
            options: CoreOptions,
        ): CoreModelLoader.LoadData<BufferedSource>? {
            lastRequestedUrl = model
            if (returnNull) {
                return null
            }
            return CoreModelLoader.LoadData(sourceKey = model, fetcher = NoOpBufferedSourceFetcher)
        }
    }

    private object NoOpBufferedSourceFetcher : CoreDataFetcher<BufferedSource> {
        override val dataClass: KClass<BufferedSource> = BufferedSource::class
        override val dataSource: CoreDataSource = CoreDataSource.REMOTE

        override fun loadData(
            priority: CorePriority,
            callback: CoreDataFetcher.DataCallback<in BufferedSource>,
        ) = Unit

        override fun cleanup() = Unit

        override fun cancel() = Unit
    }

    private companion object {
        private const val SIZE_75 = 75
        private const val SIZE_240 = 240
    }
}

/**
 * Shared platform-backed pipeline contract tests verifying real PNG decoding of `s` vs `b` tiers,
 * HTTP 500 error fixture handling, and [FlickrModelLoader] `alternateKeys` disk-cache reuse across
 * Desktop JVM and Android Robolectric.
 */
abstract class FlickrPipelineIntegrationTestBase {
    protected abstract fun createPlatformContext(): FlickrPlatformContext

    protected open fun cleanupPlatformContext(context: FlickrPlatformContext) = Unit

    protected abstract fun assertDecodedImage(
        image: PlatformImage,
        expectedWidth: Int,
        expectedHeight: Int,
        expectedMarkerArgb: Int,
    )

    @Test
    fun pipelineDecodesThumbnailAndFullResPngTiersWithDistinctDimensionsAndMarkers() = runTest {
        val platformContext = createPlatformContext()
        val tracker = FlickrRequestTracker()
        val core =
            createFlickrGlideCore(
                platformContext = platformContext,
                httpClient = createOfflineFlickrHttpClient(tracker = tracker),
                closeClientOnShutdown = true,
            )
        try {
            val photo = FlickrFixtures.PRIMARY_PHOTO

            val thumbResult =
                core.execute(
                    ImageRequest(model = photo.thumbnailUrl, transcodeClass = PlatformImage::class)
                )
            val thumbSuccess = assertIs<GlideResult.Success<PlatformImage>>(thumbResult)
            thumbSuccess.use {
                assertEquals(CoreDataSource.REMOTE, it.dataSource)
                assertDecodedImage(
                    image = it.value,
                    expectedWidth = THUMB_S_PX,
                    expectedHeight = THUMB_S_PX,
                    expectedMarkerArgb = FlickrFixtures.THUMBNAIL_MARKER_ARGB,
                )
            }

            val fullResult =
                core.execute(ImageRequest(model = photo, transcodeClass = PlatformImage::class))
            val fullSuccess = assertIs<GlideResult.Success<PlatformImage>>(fullResult)
            fullSuccess.use {
                assertEquals(CoreDataSource.REMOTE, it.dataSource)
                assertDecodedImage(
                    image = it.value,
                    expectedWidth = FULL_B_PX,
                    expectedHeight = FULL_B_PX,
                    expectedMarkerArgb = FlickrFixtures.FULL_RES_MARKER_ARGB,
                )
            }

            assertEquals(1, tracker.thumbnailRequests)
            assertEquals(1, tracker.fullResRequests)
        } finally {
            core.clearDiskCache()
            core.shutdown()
            cleanupPlatformContext(platformContext)
        }
    }

    @Test
    fun pipelineErrorPhotoReturnsFailureResultAndRecordsFailedHttp500() = runTest {
        val platformContext = createPlatformContext()
        val tracker = FlickrRequestTracker()
        val core =
            createFlickrGlideCore(
                platformContext = platformContext,
                httpClient = createOfflineFlickrHttpClient(tracker = tracker),
                closeClientOnShutdown = true,
            )
        try {
            val result =
                core.execute(
                    ImageRequest(
                        model = FlickrFixtures.ERROR_PHOTO,
                        transcodeClass = PlatformImage::class,
                    )
                )
            assertIs<GlideResult.Failure>(result)
            assertTrue(tracker.failedRequests > 0)
            assertTrue(tracker.records.any { !it.succeeded && it.statusCode == HTTP_500 })
        } finally {
            core.clearDiskCache()
            core.shutdown()
            cleanupPlatformContext(platformContext)
        }
    }

    @Test
    fun flickrModelLoaderAlternateKeysReuseLargerDiskCachedSourceAcrossSizes() = runTest {
        val platformContext = createPlatformContext()
        val tracker = FlickrRequestTracker()
        val core =
            createFlickrGlideCore(
                platformContext = platformContext,
                httpClient = createOfflineFlickrHttpClient(tracker = tracker),
                closeClientOnShutdown = true,
            )
        try {
            val photo = FlickrFixtures.PRIMARY_PHOTO

            // Step 1: Load full-resolution photo via FlickrModelLoader (writes _b.jpg to DATA
            // cache).
            val fullRequest =
                ImageRequest(model = photo, transcodeClass = PlatformImage::class).copy {
                    config { diskCacheStrategy(CoreDiskCacheStrategy.DATA) }
                }
            val fullResult = core.execute(fullRequest)
            val fullSuccess = assertIs<GlideResult.Success<PlatformImage>>(fullResult)
            fullSuccess.use { assertEquals(CoreDataSource.REMOTE, it.dataSource) }
            assertEquals(1, tracker.totalRequests)

            // Evict memory cache so the next smaller-size request must consult disk cache.
            core.clearMemory()

            // Step 2: Request same FlickrPhoto at 75x75; FlickrModelLoader provides _b.jpg in
            // alternateKeys, so CoreDataCacheGenerator hits DATA_DISK_CACHE with zero HTTP calls.
            val thumbRequest =
                ImageRequest(model = photo, transcodeClass = PlatformImage::class).copy {
                    config {
                        override(SIZE_75, SIZE_75)
                        diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                    }
                }
            val cachedResult = core.execute(thumbRequest)
            val cachedSuccess = assertIs<GlideResult.Success<PlatformImage>>(cachedResult)
            cachedSuccess.use { assertEquals(CoreDataSource.DATA_DISK_CACHE, it.dataSource) }
            assertEquals(1, tracker.totalRequests)
        } finally {
            core.clearDiskCache()
            core.shutdown()
            cleanupPlatformContext(platformContext)
        }
    }

    private companion object {
        private const val THUMB_S_PX = 24
        private const val FULL_B_PX = 128
        private const val SIZE_75 = 75
        private const val HTTP_500 = 500
    }
}
