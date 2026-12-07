package com.bumptech.glide.samples.kmpgallery

import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.WasmPlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.cache.isCacheStorageAvailable
import com.bumptech.glide.samples.kmpgallery.resources.Res
import com.bumptech.glide.samples.kmpgallery.resources.sample_compose_raster
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.test.runTest

/**
 * Executes the shared offline Compose UI test suite on WasmJs (headless Chromium) and validates the
 * full `withWasmDefaults` + Ktor `MockEngine` + `:glide-compose-resources` pipeline for PNG, JPEG,
 * animated GIF, and Compose Multiplatform `DrawableResource` without `runBlocking`.
 */
class WasmKmpGalleryUiTest : KmpGalleryUiTest() {
    override fun createPlatformContext(): GalleryPlatformContext =
        WasmGalleryPlatformContext(cacheName = "kmp-gallery-wasm-test-${++cacheCounter}")

    @Test
    fun wasmPipelineDecodesEmbeddedPngJpegGifAndComposeResourceThroughWithWasmDefaults() = runTest {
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
            core.clearDiskCache()
            val catalog = SampleFixtures.defaultCatalog()
            val targetIds =
                listOf(
                    SampleFixtures.PRIMARY_PNG_ITEM_ID,
                    SampleFixtures.PRIMARY_JPEG_ITEM_ID,
                    SampleFixtures.ANIMATED_GIF_ITEM_ID,
                )
            for (itemId in targetIds) {
                verifyItemLoadAndCaching(core = core, item = catalog.first { it.id == itemId })
            }
            assertEquals(targetIds.size, tracker.totalRequests)
            verifyComposeResourceDecode(core)
        } finally {
            core.clearDiskCache()
            core.shutdown()
        }
    }

    private suspend fun verifyItemLoadAndCaching(core: GlideCore, item: GalleryItem) {
        val request = ImageRequest(model = item.url, transcodeClass = PlatformImage::class)
        val firstSuccess = assertIs<GlideResult.Success<PlatformImage>>(core.execute(request))
        try {
            val wasmImage = assertIs<WasmPlatformImage>(firstSuccess.value)
            assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, wasmImage.width)
            assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, wasmImage.height)
            assertEquals(CoreDataSource.REMOTE, firstSuccess.dataSource)
        } finally {
            firstSuccess.release()
        }

        val cachedSuccess = assertIs<GlideResult.Success<PlatformImage>>(core.execute(request))
        try {
            assertEquals(CoreDataSource.MEMORY_CACHE, cachedSuccess.dataSource)
        } finally {
            cachedSuccess.release()
        }

        if (isCacheStorageAvailable()) {
            core.clearMemory()
            val diskSuccess = assertIs<GlideResult.Success<PlatformImage>>(core.execute(request))
            try {
                assertEquals(CoreDataSource.DATA_DISK_CACHE, diskSuccess.dataSource)
            } finally {
                diskSuccess.release()
            }
        }
    }

    private suspend fun verifyComposeResourceDecode(core: GlideCore) {
        val resRequest =
            ImageRequest(
                model = Res.drawable.sample_compose_raster,
                transcodeClass = PlatformImage::class,
            )
        val resSuccess = assertIs<GlideResult.Success<PlatformImage>>(core.execute(resRequest))
        try {
            val resImage = assertIs<WasmPlatformImage>(resSuccess.value)
            assertEquals(COMPOSE_RASTER_DIMENSION_PX, resImage.width)
            assertEquals(COMPOSE_RASTER_DIMENSION_PX, resImage.height)
            assertEquals(CoreDataSource.LOCAL, resSuccess.dataSource)
        } finally {
            resSuccess.release()
        }
    }

    private companion object {
        private var cacheCounter: Int = 0
        private const val COMPOSE_RASTER_DIMENSION_PX: Int = 32
    }
}
