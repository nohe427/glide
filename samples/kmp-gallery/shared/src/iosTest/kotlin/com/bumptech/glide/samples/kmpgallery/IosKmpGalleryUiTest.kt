package com.bumptech.glide.samples.kmpgallery

import com.bumptech.glide.core.ApplePlatformImage
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.samples.kmpgallery.resources.Res
import com.bumptech.glide.samples.kmpgallery.resources.sample_compose_raster
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toPath
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

/**
 * Executes the shared offline [KmpGalleryUiTest] Compose Multiplatform UI suite on iOS Simulator
 * (`iosSimulatorArm64Test`) alongside an Apple [GlideCore] pipeline verification covering embedded
 * PNG, JPEG, animated GIF ([ApplePlatformImage]), and `Res.drawable.sample_compose_raster`.
 */
class IosKmpGalleryUiTest : KmpGalleryUiTest() {
    override fun createPlatformContext(): GalleryPlatformContext =
        IosGalleryPlatformContext(
            cacheDirectory =
                NSTemporaryDirectory().toPath() / "kmp-gallery-ios-test-${NSUUID().UUIDString}"
        )

    override fun cleanupPlatformContext(context: GalleryPlatformContext) {
        (context as? IosGalleryPlatformContext)?.cacheDirectory?.let { cacheDir ->
            FileSystem.SYSTEM.deleteRecursively(cacheDir, mustExist = false)
        }
    }

    @Test
    fun iosPipelineDecodesEmbeddedPngJpegGifAndComposeResourceThroughWithAppleDefaults() = runTest {
        val platformContext = createPlatformContext()
        val tracker = GalleryRequestTracker()
        val core =
            createSampleGlideCore(
                platformContext = platformContext,
                httpClient = createOfflineHttpClient(tracker = tracker),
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
            for (id in targetIds) {
                val item = catalog.first { it.id == id }
                verifyRemoteItemPipelineAndCaching(core = core, item = item)
            }
            assertEquals(targetIds.size, tracker.totalRequests)
            verifyComposeResourcePipeline(core = core)
        } finally {
            core.shutdown()
            cleanupPlatformContext(platformContext)
        }
    }

    private suspend fun verifyRemoteItemPipelineAndCaching(core: GlideCore, item: GalleryItem) {
        val request = ImageRequest(model = item.url, transcodeClass = PlatformImage::class)
        val expectAnimated = item.format == SampleImageFormat.ANIMATED_GIF

        val firstSuccess = assertIs<GlideResult.Success<PlatformImage>>(core.execute(request))
        firstSuccess.use { success ->
            val appleImage = assertIs<ApplePlatformImage>(success.value)
            assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, appleImage.width)
            assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, appleImage.height)
            assertTrue(appleImage.byteSize > 0)
            assertEquals(CoreDataSource.REMOTE, success.dataSource)
            verifyAnimatedGifDecode(appleImage = appleImage, expectAnimated = expectAnimated)
        }

        val cachedSuccess = assertIs<GlideResult.Success<PlatformImage>>(core.execute(request))
        cachedSuccess.use { success ->
            val cachedImage = assertIs<ApplePlatformImage>(success.value)
            assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, cachedImage.width)
            assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, cachedImage.height)
            assertEquals(CoreDataSource.MEMORY_CACHE, success.dataSource)
        }

        core.clearMemory()

        val diskSuccess = assertIs<GlideResult.Success<PlatformImage>>(core.execute(request))
        diskSuccess.use { success ->
            val diskImage = assertIs<ApplePlatformImage>(success.value)
            assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, diskImage.width)
            assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, diskImage.height)
            assertEquals(expectAnimated, diskImage.isAnimated)
            assertEquals(CoreDataSource.DATA_DISK_CACHE, success.dataSource)
        }
    }

    private fun verifyAnimatedGifDecode(appleImage: ApplePlatformImage, expectAnimated: Boolean) {
        if (expectAnimated) {
            assertTrue(appleImage.isAnimated)
            val decoder = assertNotNull(CoreGifDecoder.fromPlatformImage(appleImage))
            try {
                assertEquals(SampleFixtures.ANIMATED_GIF_FRAME_COUNT, decoder.frameCount)
                assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, decoder.width)
                assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, decoder.height)
                for (frameIndex in 0 until SampleFixtures.ANIMATED_GIF_FRAME_COUNT) {
                    decoder.advance()
                    val frame =
                        assertNotNull(decoder.getNextFrame(), "Expected GIF frame $frameIndex")
                    assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, frame.width)
                    assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, frame.height)
                }
            } finally {
                decoder.clear()
            }
        } else {
            assertFalse(appleImage.isAnimated)
            assertNull(CoreGifDecoder.fromPlatformImage(appleImage))
        }
    }

    private suspend fun verifyComposeResourcePipeline(core: GlideCore) {
        val request =
            ImageRequest(
                model = Res.drawable.sample_compose_raster,
                transcodeClass = PlatformImage::class,
            )
        val firstSuccess = assertIs<GlideResult.Success<PlatformImage>>(core.execute(request))
        firstSuccess.use { success ->
            val resImage = assertIs<ApplePlatformImage>(success.value)
            assertEquals(COMPOSE_RASTER_DIMENSION_PX, resImage.width)
            assertEquals(COMPOSE_RASTER_DIMENSION_PX, resImage.height)
            assertTrue(resImage.byteSize > 0)
            assertFalse(resImage.isAnimated)
            assertEquals(CoreDataSource.LOCAL, success.dataSource)
        }

        val cachedSuccess = assertIs<GlideResult.Success<PlatformImage>>(core.execute(request))
        cachedSuccess.use { success ->
            val cachedImage = assertIs<ApplePlatformImage>(success.value)
            assertEquals(COMPOSE_RASTER_DIMENSION_PX, cachedImage.width)
            assertEquals(COMPOSE_RASTER_DIMENSION_PX, cachedImage.height)
            assertEquals(CoreDataSource.MEMORY_CACHE, success.dataSource)
        }
    }

    private companion object {
        private const val COMPOSE_RASTER_DIMENSION_PX = 32
    }
}
