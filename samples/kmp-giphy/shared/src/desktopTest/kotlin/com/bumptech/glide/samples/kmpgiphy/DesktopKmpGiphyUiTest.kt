package com.bumptech.glide.samples.kmpgiphy

import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.JvmPlatformImage
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.CoreGifHeaderParser
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.samples.kmpgiphy.data.DesktopGiphyPlatformContext
import com.bumptech.glide.samples.kmpgiphy.data.GiphyApi
import com.bumptech.glide.samples.kmpgiphy.data.GiphyPlatformContext
import com.bumptech.glide.samples.kmpgiphy.data.GiphyRequestTracker
import com.bumptech.glide.samples.kmpgiphy.data.HttpsPolicyHttpClientEngineTest
import com.bumptech.glide.samples.kmpgiphy.data.createGiphyGlideCore
import com.bumptech.glide.samples.kmpgiphy.data.createGiphyOfflineHttpClient
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toOkioPath

/** Executes [HttpsPolicyHttpClientEngineTest] on Desktop JVM. */
class DesktopHttpsPolicyHttpClientEngineTest : HttpsPolicyHttpClientEngineTest() {
    override fun createPlatformContext(): GiphyPlatformContext {
        val tempDir = Files.createTempDirectory("kmp-giphy-desktop-https-test-").toFile()
        return DesktopGiphyPlatformContext(cacheDirectory = tempDir.toOkioPath())
    }

    override fun cleanupPlatformContext(context: GiphyPlatformContext) {
        (context as? DesktopGiphyPlatformContext)?.cacheDirectory?.toFile()?.deleteRecursively()
    }
}

/**
 * Executes the shared offline Compose UI test suite on Desktop JVM (headless Skiko) and validates
 * `withJvmDefaults` + `GiphyGlideModule` decoding for both `PlatformImage` and raw GIF `ByteArray`.
 */
class DesktopKmpGiphyUiTest : KmpGiphyUiTest() {
    override fun createPlatformContext(): GiphyPlatformContext {
        val tempDir = Files.createTempDirectory("kmp-giphy-desktop-test-").toFile()
        return DesktopGiphyPlatformContext(cacheDirectory = tempDir.toOkioPath())
    }

    override fun cleanupPlatformContext(context: GiphyPlatformContext) {
        (context as? DesktopGiphyPlatformContext)?.cacheDirectory?.toFile()?.deleteRecursively()
    }

    @Test
    fun desktopPipelineLoadsGiphyResultAndRawGifBytesThroughWithJvmDefaults() = runBlocking {
        val platformContext = createPlatformContext()
        val tracker = GiphyRequestTracker()
        val client = createGiphyOfflineHttpClient(tracker = tracker)
        val core =
            createGiphyGlideCore(
                platformContext = platformContext,
                httpClient = client,
                closeClientOnShutdown = true,
            )
        try {
            val validItem =
                GiphyApi.defaultTrendingCatalog().first {
                    !it.isBroken && it.id != GiphyApi.HTTP_ERROR_GIF_ID
                }
            val imageResult =
                core.execute(ImageRequest(model = validItem, transcodeClass = PlatformImage::class))
            val firstSuccess = assertIs<GlideResult.Success<PlatformImage>>(imageResult)
            firstSuccess.use {
                val jvmImage = assertIs<JvmPlatformImage>(it.value)
                assertTrue(jvmImage.width > 0 && jvmImage.height > 0)
                assertEquals(CoreDataSource.REMOTE, it.dataSource)
            }

            val cachedImageResult =
                core.execute(ImageRequest(model = validItem, transcodeClass = PlatformImage::class))
            val cachedSuccess = assertIs<GlideResult.Success<PlatformImage>>(cachedImageResult)
            cachedSuccess.use { assertEquals(CoreDataSource.MEMORY_CACHE, it.dataSource) }

            val bytesResult =
                core.execute(
                    ImageRequest(
                        model = validItem.images.original.url,
                        transcodeClass = ByteArray::class,
                    )
                )
            val bytesSuccess = assertIs<GlideResult.Success<ByteArray>>(bytesResult)
            bytesSuccess.use { result ->
                val header = CoreGifHeaderParser().setData(result.value).parseHeader()
                assertEquals(CoreGifDecoder.STATUS_OK, header.status)
                assertTrue(header.frameCount > 1)
            }
        } finally {
            core.shutdown()
            cleanupPlatformContext(platformContext)
        }
    }
}
