package com.bumptech.glide.samples.kmpflickr

import com.bumptech.glide.core.CoreMemoryCategory
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.MemoryPressure
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.samples.kmpflickr.api.FlickrFixtures
import com.bumptech.glide.samples.kmpflickr.api.FlickrRequestTracker
import com.bumptech.glide.samples.kmpflickr.api.createOfflineFlickrMockEngine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/**
 * Shared platform-backed contract tests for [FlickrSampleClient], memory/disk cache clearing, and
 * [FlickrCacheStats] reporting across Desktop JVM and Android Robolectric.
 */
abstract class FlickrSampleClientTestBase {
    protected abstract fun createPlatformContext(): FlickrPlatformContext

    protected open fun cleanupPlatformContext(context: FlickrPlatformContext) = Unit

    @Test
    fun offlineClientClearMemoryTrimMemoryAndClearDiskCacheUpdateCacheStats() = runTest {
        val platformContext = createPlatformContext()
        val tracker = FlickrRequestTracker()
        val client =
            FlickrSampleClient.create(
                platformContext = platformContext,
                isOfflineMode = true,
                tracker = tracker,
            )
        try {
            assertTrue(client.isOfflineMode)
            assertTrue(client.searchService.isOffline)

            val initialStats = client.cacheStats()
            assertEquals(0L, initialStats.memoryCacheCurrentSizeBytes)
            assertTrue(initialStats.memoryCacheMaxSizeBytes > 0L)
            assertEquals(CoreMemoryCategory.NORMAL, initialStats.memoryCategory)

            val photos = client.searchService.search(FlickrFixtures.DEFAULT_SEARCH_TERM)
            assertEquals(EXPECTED_AIRPLANE_COUNT, photos.size)
            assertEquals(1, tracker.apiRequests)

            val thumbRequest =
                ImageRequest(
                    model = photos.first().thumbnailUrl,
                    transcodeClass = PlatformImage::class,
                )

            // Initial remote load + release populates GlideCore.memoryCache.
            val remoteResult = client.requestManager.glideCore.execute(thumbRequest)
            val remoteSuccess = assertIs<GlideResult.Success<PlatformImage>>(remoteResult)
            remoteSuccess.use { assertEquals(CoreDataSource.REMOTE, it.dataSource) }
            assertEquals(1, tracker.thumbnailRequests)

            val populatedStats = client.cacheStats()
            assertTrue(populatedStats.memoryCacheCurrentSizeBytes > 0L)
            assertEquals(
                client.requestManager.glideCore.memoryCache.currentSize,
                populatedStats.memoryCacheCurrentSizeBytes,
            )

            // clearMemory() must drop memoryCache.currentSize and cacheStats() back to 0.
            client.clearMemory()
            assertEquals(0L, client.requestManager.glideCore.memoryCache.currentSize)
            assertEquals(0L, client.cacheStats().memoryCacheCurrentSizeBytes)

            // Reloading now hits DATA_DISK_CACHE with zero additional HTTP calls and repopulates
            // memory cache upon release.
            val diskResult = client.requestManager.glideCore.execute(thumbRequest)
            val diskSuccess = assertIs<GlideResult.Success<PlatformImage>>(diskResult)
            diskSuccess.use { assertEquals(CoreDataSource.DATA_DISK_CACHE, it.dataSource) }
            assertEquals(1, tracker.thumbnailRequests)
            assertTrue(client.cacheStats().memoryCacheCurrentSizeBytes > 0L)

            // trimMemory(BACKGROUND) also evicts all inactive memory cache entries.
            client.trimMemory(MemoryPressure.BACKGROUND)
            assertEquals(0L, client.requestManager.glideCore.memoryCache.currentSize)
            assertEquals(0L, client.cacheStats().memoryCacheCurrentSizeBytes)

            // Clearing disk cache forces the next load to fetch remotely again.
            client.clearDiskCache()
            val afterDiskClear = client.requestManager.glideCore.execute(thumbRequest)
            val afterDiskClearSuccess = assertIs<GlideResult.Success<PlatformImage>>(afterDiskClear)
            afterDiskClearSuccess.use { assertEquals(CoreDataSource.REMOTE, it.dataSource) }
            assertEquals(2, tracker.thumbnailRequests)
        } finally {
            client.clearDiskCache()
            client.shutdown()
            cleanupPlatformContext(platformContext)
        }
    }

    @Test
    fun clientWithInjectedMockEngineExecutesSearchAndReportsStatsWithoutClosingExternalEngine() =
        runTest {
            val platformContext = createPlatformContext()
            val tracker = FlickrRequestTracker()
            val customEngine = createOfflineFlickrMockEngine(tracker = tracker)
            val client =
                FlickrSampleClient.create(
                    platformContext = platformContext,
                    httpClientEngine = customEngine,
                    tracker = tracker,
                )
            try {
                assertTrue(client.isOfflineMode)
                val sunset = client.searchService.search("sunset")
                assertEquals(EXPECTED_SUNSET_COUNT, sunset.size)

                val fullRequest =
                    ImageRequest(model = sunset.first(), transcodeClass = PlatformImage::class)
                val result = client.requestManager.glideCore.execute(fullRequest)
                val success = assertIs<GlideResult.Success<PlatformImage>>(result)
                success.use { assertEquals(CoreDataSource.REMOTE, it.dataSource) }

                assertEquals(1, tracker.apiRequests)
                assertEquals(1, tracker.fullResRequests)
                assertTrue(client.cacheStats().memoryCacheCurrentSizeBytes > 0L)
                client.clearMemory()
                assertEquals(0L, client.cacheStats().memoryCacheCurrentSizeBytes)
            } finally {
                client.clearDiskCache()
                client.shutdown()
                customEngine.close()
                cleanupPlatformContext(platformContext)
            }
        }

    private companion object {
        private const val EXPECTED_AIRPLANE_COUNT = 18
        private const val EXPECTED_SUNSET_COUNT = 6
    }
}
