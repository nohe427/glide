package com.bumptech.glide.samples.kmpsvg

import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.JvmPlatformImage
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** Executes [KmpSvgPipelineTest] on Desktop JVM (`withJvmDefaults` + Java2D rasterization). */
class DesktopKmpSvgPipelineTest : KmpSvgPipelineTest()

/**
 * Executes the shared offline Compose UI test suite on Desktop JVM (headless Skiko) and validates
 * `JvmPlatformImage` pixel output for local and remote SVG loads.
 */
class DesktopKmpSvgUiTest : KmpSvgUiTest() {
    @Test
    fun desktopPipelineProducesJvmPlatformImageWithNonTransparentBufferedImagePixels() =
        runBlocking {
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
                val localRequest =
                    ImageRequest.Builder(SvgFixtures.LOCAL_ANDROID_TOY_MODEL, PlatformImage::class)
                        .config { override(OVERRIDE_SIZE, OVERRIDE_SIZE) }
                        .build()
                val localResult =
                    assertIs<GlideResult.Success<PlatformImage>>(core.execute(localRequest))
                localResult.use { success ->
                    assertEquals(CoreDataSource.LOCAL, success.dataSource)
                    val jvmImage = assertIs<JvmPlatformImage>(success.value)
                    assertEquals(EXPECTED_WIDTH, jvmImage.width)
                    assertEquals(EXPECTED_HEIGHT, jvmImage.height)
                    assertTrue(countNonTransparentPixels(jvmImage) > 0)
                }

                val remoteRequest =
                    ImageRequest.Builder(SvgFixtures.REMOTE_VALID_URL, PlatformImage::class)
                        .config { override(OVERRIDE_SIZE, OVERRIDE_SIZE) }
                        .build()
                val remoteResult =
                    assertIs<GlideResult.Success<PlatformImage>>(core.execute(remoteRequest))
                remoteResult.use { success ->
                    assertEquals(CoreDataSource.REMOTE, success.dataSource)
                    val jvmImage = assertIs<JvmPlatformImage>(success.value)
                    assertEquals(EXPECTED_WIDTH, jvmImage.width)
                    assertEquals(EXPECTED_HEIGHT, jvmImage.height)
                    assertTrue(countNonTransparentPixels(jvmImage) > 0)
                }
            } finally {
                core.clearDiskCache()
                core.shutdown()
                cleanupPlatformContext(platformContext)
            }
        }

    private companion object {
        private const val OVERRIDE_SIZE = 300
        private const val EXPECTED_WIDTH = 200
        private const val EXPECTED_HEIGHT = 300
    }
}
