package com.bumptech.glide.core

import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy
import com.bumptech.glide.core.request.RequestConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toPath
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

class AppleGlideCoreDefaultsTest {
    @Test
    fun withAppleDefaultsExecutesEndToEndDataUrlAndFilePathLoadsAndCachesToMemory() = runTest {
        val tempDir = NSTemporaryDirectory().toPath() / "glide-apple-e2e-${NSUUID().UUIDString}"
        val cacheDir = tempDir / "cache"
        val filePath = tempDir / "landscape.jpg"
        FileSystem.SYSTEM.createDirectories(tempDir)
        FileSystem.SYSTEM.write(filePath) { write(loadRepoFixture("exifsamples/Landscape_6.jpg")) }

        val core =
            GlideCore.Builder()
                .withAppleDefaults(cacheDirectory = cacheDir, diskCacheMaxSize = DISK_CACHE_BYTES)
                .build()
        try {
            // 1. Decode inline data:image/png;base64,... URL end-to-end.
            val dataUrlRequest =
                ImageRequest.Builder(ONE_BY_ONE_PNG_DATA_URL, ApplePlatformImage::class)
                    .config(
                        RequestConfig.Builder()
                            .diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                            .build()
                    )
                    .build()
            val dataUrlResult =
                assertIs<GlideResult.Success<ApplePlatformImage>>(core.execute(dataUrlRequest))
            dataUrlResult.use { success ->
                assertEquals(1, success.value.width)
                assertEquals(1, success.value.height)
                assertTrue(success.value.byteSize > 0)
            }

            // 2. Decode local filesystem Path with zero-copy ImageIO and verify memory cache hit.
            // Use FIT_CENTER explicitly (DEFAULT is CENTER_OUTSIDE, which fits the short edge to
            // TARGET_DIM and produces 171x128 for EXIF-normalized 320x240 Landscape_6.jpg).
            val fileConfig =
                RequestConfig.Builder()
                    .override(TARGET_DIM, TARGET_DIM)
                    .option(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.FIT_CENTER)
                    .build()
            val fileRequest =
                ImageRequest.Builder(filePath, ApplePlatformImage::class).config(fileConfig).build()
            val firstLoad =
                assertIs<GlideResult.Success<ApplePlatformImage>>(core.execute(fileRequest))
            firstLoad.use { success ->
                val dims = "${success.value.width}x${success.value.height}"
                assertTrue(success.value.width > success.value.height, "Expected landscape: $dims")
                assertTrue(
                    maxOf(success.value.width, success.value.height) <= TARGET_DIM,
                    "Expected max dim <= $TARGET_DIM under FIT_CENTER, got $dims",
                )
            }

            // Second load hits memory cache synchronously.
            val secondLoad =
                assertIs<GlideResult.Success<ApplePlatformImage>>(core.execute(fileRequest))
            secondLoad.use { success ->
                assertEquals(CoreDataSource.MEMORY_CACHE, success.dataSource)
            }
        } finally {
            core.shutdown()
            FileSystem.SYSTEM.deleteRecursively(tempDir, mustExist = false)
        }
    }

    @Test
    fun withAppleDefaultsResolvesMultiplatformPlatformImageRequests() = runTest {
        val tempDir = NSTemporaryDirectory().toPath() / "glide-apple-pimg-${NSUUID().UUIDString}"
        val core =
            GlideCore.Builder()
                .withAppleDefaults(
                    cacheDirectory = tempDir / "cache",
                    diskCacheMaxSize = DISK_CACHE_BYTES,
                )
                .build()
        try {
            val platformImageRequest =
                ImageRequest.Builder(ONE_BY_ONE_PNG_DATA_URL, PlatformImage::class)
                    .config(
                        RequestConfig.Builder()
                            .diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                            .build()
                    )
                    .build()
            val platformImageResult =
                assertIs<GlideResult.Success<PlatformImage>>(core.execute(platformImageRequest))
            platformImageResult.use { success ->
                val appleImage = assertIs<ApplePlatformImage>(success.value)
                assertEquals(1, appleImage.width)
                assertEquals(1, appleImage.height)
                assertTrue(appleImage.byteSize > 0)
            }
        } finally {
            core.shutdown()
            FileSystem.SYSTEM.deleteRecursively(tempDir, mustExist = false)
        }
    }

    private companion object {
        private const val DISK_CACHE_BYTES = 4L * 1024L * 1024L
        private const val TARGET_DIM = 128

        // Valid 1x1 red RGBA PNG encoded as a base64 data URI.
        private const val ONE_BY_ONE_PNG_DATA_URL =
            "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4z8AAAAMBAQDJ/pLvAAAAAElFTkSuQmCC"
    }
}
