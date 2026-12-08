@file:OptIn(ExperimentalForeignApi::class)

package com.bumptech.glide.core

import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.KeyDigest
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.CoreResourceCacheKey
import com.bumptech.glide.core.load.engine.cache.AppleMemorySizeCalculator
import com.bumptech.glide.core.load.engine.cache.CoreDiskCache
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.resource.CoreUnitTransformation
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.signature.CoreEmptySignature
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.delay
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

    @Test
    fun withAppleDefaultsDecodesAnimatedGifAndByteArrayTarget() = runTest {
        val tempDir = NSTemporaryDirectory().toPath() / "glide-apple-gif-${NSUUID().UUIDString}"
        val gifBytes = loadGifFixture("transparent_disposal_background.gif")
        val gifPath = tempDir / "anim.gif"
        FileSystem.SYSTEM.createDirectories(tempDir)
        FileSystem.SYSTEM.write(gifPath) { write(gifBytes) }

        val core =
            GlideCore.Builder()
                .withAppleDefaults(
                    cacheDirectory = tempDir / "cache",
                    diskCacheMaxSize = DISK_CACHE_BYTES,
                )
                .build()
        try {
            val pathBytes =
                assertIs<GlideResult.Success<ByteArray>>(
                    core.execute(ImageRequest.Builder(gifPath, ByteArray::class).build())
                )
            assertContentEquals(gifBytes, pathBytes.value)
            pathBytes.release()

            val animResult =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(ImageRequest.Builder(gifPath, PlatformImage::class).build())
                )
            val appleImage = assertIs<ApplePlatformImage>(animResult.value)
            assertTrue(appleImage.isAnimated)
            val decoder = assertNotNull(CoreGifDecoder.fromPlatformImage(appleImage))
            assertTrue(decoder.frameCount > 1)
            decoder.clear()
            animResult.release()

            verifyDisabledAnimationAndByteArrayDefaults(core, gifBytes)
        } finally {
            core.shutdown()
            FileSystem.SYSTEM.deleteRecursively(tempDir, mustExist = false)
        }
    }

    private suspend fun verifyDisabledAnimationAndByteArrayDefaults(
        core: GlideCore,
        gifBytes: ByteArray,
    ) {
        val disabledConfig =
            RequestConfig.Builder()
                .option(CoreGifDecoder.DISABLE_ANIMATION_OPTION, true)
                .skipMemoryCache(true)
                .build()
        val staticResult =
            assertIs<GlideResult.Success<PlatformImage>>(
                core.execute(
                    ImageRequest.Builder(gifBytes, PlatformImage::class)
                        .config(disabledConfig)
                        .build()
                )
            )
        assertFalse(staticResult.value.isAnimated)
        assertNull(CoreGifDecoder.fromPlatformImage(staticResult.value))
        staticResult.release()

        val direct1 =
            assertIs<GlideResult.Success<PlatformImage>>(
                core.execute(ImageRequest.Builder(gifBytes, PlatformImage::class).build())
            )
        assertEquals(CoreDataSource.LOCAL, direct1.dataSource)
        direct1.release()

        val direct2 =
            assertIs<GlideResult.Success<PlatformImage>>(
                core.execute(ImageRequest.Builder(gifBytes, PlatformImage::class).build())
            )
        assertEquals(CoreDataSource.LOCAL, direct2.dataSource)
        direct2.release()
    }

    @Test
    fun withAppleDefaultsCachesTransformedResourcesAndAppliesMemorySizing() = runTest {
        val tempDir = NSTemporaryDirectory().toPath() / "glide-apple-res-${NSUUID().UUIDString}"
        val cacheDir = tempDir / "cache"
        val pngPath = tempDir / "sample.png"
        FileSystem.SYSTEM.createDirectories(tempDir)
        FileSystem.SYSTEM.write(pngPath) { write(loadRepoFixture("exifsamples/Landscape_6.jpg")) }

        val core =
            GlideCore.Builder()
                .withAppleDefaults(cacheDirectory = cacheDir, diskCacheMaxSize = DISK_CACHE_BYTES)
                .build()
        try {
            assertEquals(AppleMemorySizeCalculator().memoryCacheSize, core.memoryCache.maxSize)
            verifyAppleResourceDiskCacheHit(core, pngPath)
            verifyAppleAllDiskCacheHit(core, pngPath)
            verifyChainedMemoryCacheOverride(cacheDir)
        } finally {
            core.shutdown()
            FileSystem.SYSTEM.deleteRecursively(tempDir, mustExist = false)
        }
    }

    private suspend fun verifyAppleResourceDiskCacheHit(core: GlideCore, pngPath: okio.Path) {
        var transformCalls = 0
        val identityMarkerTransform =
            object : CoreTransformation<ApplePlatformImage> {
                override fun transform(
                    resource: CoreResource<ApplePlatformImage>,
                    outWidth: Int,
                    outHeight: Int,
                ): CoreResource<ApplePlatformImage> {
                    transformCalls++
                    return ApplePlatformImageResource(
                        ApplePlatformImage.retaining(resource.get().cgImage)
                    )
                }

                override fun updateDiskCacheKey(digest: KeyDigest) {
                    digest.updateUtf8("apple-e2e-identity")
                }

                override fun equals(other: Any?): Boolean = other === this

                override fun hashCode(): Int = HASH_SEED
            }

        val resourceConfig =
            RequestConfig.Builder()
                .diskCacheStrategy(CoreDiskCacheStrategy.RESOURCE)
                .override(TARGET_DIM, TARGET_DIM)
                .transform(ApplePlatformImage::class, identityMarkerTransform)
                .build()
        val resourceRequest =
            ImageRequest.Builder(pngPath, ApplePlatformImage::class).config(resourceConfig).build()

        val first = assertIs<GlideResult.Success<ApplePlatformImage>>(core.execute(resourceRequest))
        assertEquals(CoreDataSource.LOCAL, first.dataSource)
        first.release()
        assertEquals(1, transformCalls)

        val resKey =
            CoreResourceCacheKey(
                sourceKey = CoreObjectKey(pngPath),
                signature = CoreEmptySignature,
                width = TARGET_DIM,
                height = TARGET_DIM,
                transformation = identityMarkerTransform,
                decodedResourceClass = ApplePlatformImage::class,
                options = resourceConfig.internalOptions,
            )
        awaitDiskCacheSnapshot(core.diskCache, resKey).also {
            assertNotNull(it, "Expected RESOURCE disk cache entry on Apple")
            it.close()
        }

        core.clearMemory()
        val second =
            assertIs<GlideResult.Success<ApplePlatformImage>>(core.execute(resourceRequest))
        assertEquals(CoreDataSource.RESOURCE_DISK_CACHE, second.dataSource)
        assertEquals(1, transformCalls)
        second.release()
    }

    private suspend fun verifyAppleAllDiskCacheHit(core: GlideCore, pngPath: okio.Path) {
        val allConfig =
            RequestConfig.Builder()
                .diskCacheStrategy(CoreDiskCacheStrategy.ALL)
                .override(TARGET_DIM, TARGET_DIM)
                .build()
        val allRequest =
            ImageRequest.Builder(pngPath, PlatformImage::class).config(allConfig).build()
        val allFirst = assertIs<GlideResult.Success<PlatformImage>>(core.execute(allRequest))
        assertEquals(CoreDataSource.LOCAL, allFirst.dataSource)
        allFirst.release()

        val allResKey =
            CoreResourceCacheKey(
                sourceKey = CoreObjectKey(pngPath),
                signature = CoreEmptySignature,
                width = TARGET_DIM,
                height = TARGET_DIM,
                transformation = CoreUnitTransformation.get<ApplePlatformImage>(),
                decodedResourceClass = ApplePlatformImage::class,
                options = allConfig.internalOptions,
            )
        awaitDiskCacheSnapshot(core.diskCache, allResKey).also {
            assertNotNull(it, "Expected ALL resource disk cache entry on Apple")
            it.close()
        }

        core.clearMemory()
        val allSecond = assertIs<GlideResult.Success<PlatformImage>>(core.execute(allRequest))
        assertEquals(CoreDataSource.RESOURCE_DISK_CACHE, allSecond.dataSource)
        allSecond.release()
    }

    private fun verifyChainedMemoryCacheOverride(cacheDir: okio.Path) {
        val customCache = LruCoreMemoryCache(CUSTOM_CACHE_BYTES)
        val customCore =
            GlideCore.Builder()
                .withAppleDefaults(cacheDirectory = cacheDir)
                .memoryCache(customCache)
                .build()
        try {
            assertSame(customCache, customCore.memoryCache)
        } finally {
            customCore.shutdown()
        }
    }

    private suspend fun awaitDiskCacheSnapshot(
        diskCache: CoreDiskCache,
        key: CoreKey,
    ): CoreDiskCache.Snapshot? {
        repeat(DISK_CACHE_POLL_ATTEMPTS) {
            val snap = diskCache.get(key)
            if (snap != null) {
                return snap
            }
            delay(DISK_CACHE_POLL_MILLIS)
        }
        return null
    }

    private companion object {
        private const val DISK_CACHE_BYTES = 4L * 1024L * 1024L
        private const val CUSTOM_CACHE_BYTES = 1024L * 1024L
        private const val TARGET_DIM = 128
        private const val HASH_SEED = 37
        private const val DISK_CACHE_POLL_ATTEMPTS = 200
        private const val DISK_CACHE_POLL_MILLIS = 10L

        // Valid 1x1 red RGBA PNG encoded as a base64 data URI.
        private const val ONE_BY_ONE_PNG_DATA_URL =
            "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4z8AAAAMBAQDJ/pLvAAAAAElFTkSuQmCC"
    }
}
