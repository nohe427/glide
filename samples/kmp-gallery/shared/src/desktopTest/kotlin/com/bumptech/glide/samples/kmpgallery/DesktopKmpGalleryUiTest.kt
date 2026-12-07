package com.bumptech.glide.samples.kmpgallery

import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.JvmPlatformImage
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toOkioPath

/**
 * Executes the shared offline Compose UI test suite on Desktop JVM (headless Skiko) and validates
 * the full `withJvmDefaults` + Ktor `MockEngine` decode pipeline for PNG, JPEG, and animated GIF.
 */
class DesktopKmpGalleryUiTest : KmpGalleryUiTest() {
    override fun createPlatformContext(): GalleryPlatformContext {
        val tempDir = Files.createTempDirectory("kmp-gallery-desktop-test-").toFile()
        return DesktopGalleryPlatformContext(cacheDirectory = tempDir.toOkioPath())
    }

    override fun cleanupPlatformContext(context: GalleryPlatformContext) {
        (context as? DesktopGalleryPlatformContext)?.cacheDirectory?.toFile()?.deleteRecursively()
    }

    @Test
    fun desktopPipelineDecodesEmbeddedPngJpegAndGifThroughWithJvmDefaults() = runBlocking {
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
                    val jvmImage = assertIs<JvmPlatformImage>(it.value)
                    assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, jvmImage.width)
                    assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, jvmImage.height)
                    assertEquals(CoreDataSource.REMOTE, it.dataSource)
                }

                val cachedResult = core.execute(request)
                val cachedSuccess = assertIs<GlideResult.Success<PlatformImage>>(cachedResult)
                cachedSuccess.use { assertEquals(CoreDataSource.MEMORY_CACHE, it.dataSource) }
            }
            assertEquals(targetIds.size, tracker.totalRequests)
        } finally {
            core.shutdown()
            cleanupPlatformContext(platformContext)
        }
    }
}
