package com.bumptech.glide.samples.kmpgallery

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Executes the shared offline Compose UI test suite under Robolectric and validates the full
 * `withAndroidDefaults` + Ktor `MockEngine` decode pipeline for PNG, JPEG, and animated GIF.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidKmpGalleryUiTest : KmpGalleryUiTest() {
    override fun createPlatformContext(): GalleryPlatformContext {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cacheId = cacheCounter.incrementAndGet()
        return AndroidGalleryPlatformContext(
            context = context,
            diskCacheDirectoryName = "kmp_gallery_android_test_$cacheId",
        )
    }

    @Test
    fun androidPipelineDecodesEmbeddedPngJpegAndGifThroughWithAndroidDefaults() = runBlocking {
        val platformContext = createPlatformContext()
        val tracker = GalleryRequestTracker()
        val client = createOfflineHttpClient(tracker = tracker)
        val core =
            createSampleGlideCore(
                platformContext = platformContext,
                httpClient = client,
                closeClientOnShutdown = true,
            )
        try {
            val catalog = SampleFixtures.defaultCatalog()
            val targetIds =
                listOf(
                    SampleFixtures.PRIMARY_PNG_ITEM_ID,
                    SampleFixtures.PRIMARY_JPEG_ITEM_ID,
                    SampleFixtures.ANIMATED_GIF_ITEM_ID,
                )
            for (itemId in targetIds) {
                val item = catalog.first { it.id == itemId }
                val request = ImageRequest(model = item.url, transcodeClass = PlatformImage::class)
                val firstResult = core.execute(request)
                val firstSuccess = assertIs<GlideResult.Success<PlatformImage>>(firstResult)
                firstSuccess.use {
                    val androidImage = assertIs<AndroidPlatformImage>(it.value)
                    assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, androidImage.width)
                    assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, androidImage.height)
                    assertEquals(CoreDataSource.REMOTE, it.dataSource)
                }

                val cachedResult = core.execute(request)
                val cachedSuccess = assertIs<GlideResult.Success<PlatformImage>>(cachedResult)
                cachedSuccess.use { assertEquals(CoreDataSource.MEMORY_CACHE, it.dataSource) }
            }
            assertEquals(targetIds.size, tracker.totalRequests)
        } finally {
            core.clearDiskCache()
            core.shutdown()
        }
    }

    private companion object {
        private val cacheCounter = AtomicInteger(0)
    }
}
