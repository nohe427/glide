@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.bumptech.glide.parity

import com.bumptech.glide.core.AppleMemoryWarningObserver
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.MemoryPressure
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.engine.cache.NoOpDiskCache
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.withAppleDefaults
import com.bumptech.glide.parity.fixtures.ParityFixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okio.BufferedSource
import okio.Path
import okio.Path.Companion.toPath
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

/**
 * macOS production-defaults parity suite verifying unmodified [withAppleDefaults] registers an
 * active memory-pressure observer + real disk cache, and [AppleMemoryWarningObserver] clears/trims
 * `memoryCache` + `arrayPool` and unregisters on [GlideCore.shutdown].
 */
internal class MacosMemoryPressureParityTest {
    @Test
    fun unmodifiedWithAppleDefaultsHasRealDiskCacheAndReclaimsMemoryCleanly() =
        runTest(timeout = TEST_TIMEOUT) {
            val core = GlideCore.Builder().withAppleDefaults().build()
            try {
                assertFalse(
                    core.diskCache is NoOpDiskCache,
                    "Expected unmodified withAppleDefaults() to attach a real disk cache",
                )
                val jpegBytes = ParityFixtures.loadExifSample("Landscape_1.jpg")
                populateCacheAndArrayPool(core, jpegBytes, "macos-unmod", entryCount = 1)
                val cacheSize = core.memoryCache.currentSize
                val cacheMax = core.memoryCache.maxSize
                assertTrue(
                    cacheSize > 0L,
                    "Expected memoryCache.currentSize > 0L after release " +
                        "(current=$cacheSize, max=$cacheMax)",
                )
                assertTrue(
                    core.arrayPool.currentSize > 0,
                    "Expected arrayPool.currentSize > 0 (current=${core.arrayPool.currentSize})",
                )
                assertEquals(ARRAY_POOL_CAPACITY_BYTES, core.arrayPool.currentSize)

                core.clearMemory()
                assertEquals(0L, core.memoryCache.currentSize)
                assertEquals(0, core.arrayPool.currentSize)
            } finally {
                core.clearDiskCache()
                core.shutdown()
            }
        }

    @Test
    fun macosMemoryWarningObserverReactsToNotificationsAndUnregistersOnShutdown() =
        runTest(timeout = TEST_TIMEOUT) {
            val jpegBytes = ParityFixtures.loadExifSample("Landscape_1.jpg")
            val singleImageBytes = measureSingleImageBytes(jpegBytes)
            val cacheCapacity = singleImageBytes * CACHE_ENTRY_COUNT
            val cacheDir =
                NSTemporaryDirectory().toPath() / "glide-macos-mem-parity-${NSUUID().UUIDString}"
            val warningName = "com.bumptech.glide.parity.macos.warning.${NSUUID().UUIDString}"
            val backgroundName = "com.bumptech.glide.parity.macos.background.${NSUUID().UUIDString}"
            val notificationCenter = NSNotificationCenter.defaultCenter
            val core = createObservedMacosCore(cacheDir, cacheCapacity)
            val observer =
                AppleMemoryWarningObserver(
                    glideCore = core,
                    notificationCenter = notificationCenter,
                    memoryWarningNotificationName = warningName,
                    enterBackgroundNotificationName = backgroundName,
                )
            observer.register()
            core.registerShutdownHook { observer.unregister() }
            try {
                assertFalse(core.diskCache is NoOpDiskCache)
                assertTrue(observer.isRegistered)
                populateCacheAndArrayPool(core, jpegBytes, "macos-obs", CACHE_ENTRY_COUNT)
                assertEquals(cacheCapacity, core.memoryCache.currentSize)
                assertEquals(ARRAY_POOL_CAPACITY_BYTES, core.arrayPool.currentSize)

                notificationCenter.postNotificationName(aName = backgroundName, `object` = null)
                assertTrue(core.memoryCache.currentSize <= cacheCapacity / 2L)
                assertTrue(core.memoryCache.currentSize < cacheCapacity)
                assertTrue(core.arrayPool.currentSize <= ARRAY_POOL_CAPACITY_BYTES / 2)
                assertTrue(core.arrayPool.currentSize < ARRAY_POOL_CAPACITY_BYTES)

                notificationCenter.postNotificationName(aName = warningName, `object` = null)
                assertEquals(0L, core.memoryCache.currentSize)
                assertEquals(0, core.arrayPool.currentSize)
            } finally {
                core.clearDiskCache()
                core.shutdown()
                deleteAppleCacheDirWithRetry(cacheDir)
            }

            assertFalse(observer.isRegistered)
            notificationCenter.postNotificationName(aName = backgroundName, `object` = null)
            notificationCenter.postNotificationName(aName = warningName, `object` = null)
        }

    @Test
    fun macosArrayPoolReachesFull128KiBCapacityAndHalvesOnRunningCriticalAndUiHidden() =
        runTest(timeout = TEST_TIMEOUT) {
            val jpegBytes = ParityFixtures.loadExifSample("Landscape_1.jpg")
            val singleImageBytes = measureSingleImageBytes(jpegBytes)
            val cacheCapacity = singleImageBytes * CACHE_ENTRY_COUNT
            val cacheDir =
                NSTemporaryDirectory().toPath() / "glide-macos-trim-parity-${NSUUID().UUIDString}"
            val core = createObservedMacosCore(cacheDir, cacheCapacity)
            try {
                populateCacheAndArrayPool(core, jpegBytes, "macos-critical", CACHE_ENTRY_COUNT)
                assertEquals(cacheCapacity, core.memoryCache.currentSize)
                assertEquals(ARRAY_POOL_CAPACITY_BYTES, core.arrayPool.currentSize)

                core.trimMemory(MemoryPressure.RUNNING_CRITICAL)
                assertTrue(core.memoryCache.currentSize <= cacheCapacity / 2L)
                assertTrue(core.memoryCache.currentSize < cacheCapacity)
                assertEquals(ARRAY_POOL_CAPACITY_BYTES / 2, core.arrayPool.currentSize)

                core.clearMemory()
                populateCacheAndArrayPool(core, jpegBytes, "macos-uihidden", CACHE_ENTRY_COUNT)
                assertEquals(cacheCapacity, core.memoryCache.currentSize)
                assertEquals(ARRAY_POOL_CAPACITY_BYTES, core.arrayPool.currentSize)

                core.trimMemory(MemoryPressure.UI_HIDDEN)
                assertTrue(core.memoryCache.currentSize <= cacheCapacity / 2L)
                assertTrue(core.memoryCache.currentSize < cacheCapacity)
                assertEquals(ARRAY_POOL_CAPACITY_BYTES / 2, core.arrayPool.currentSize)

                core.clearMemory()
                populateCacheAndArrayPool(core, jpegBytes, "macos-bg", CACHE_ENTRY_COUNT)
                assertEquals(ARRAY_POOL_CAPACITY_BYTES, core.arrayPool.currentSize)
                core.trimMemory(MemoryPressure.BACKGROUND)
                assertEquals(0L, core.memoryCache.currentSize)
                assertEquals(0, core.arrayPool.currentSize)
            } finally {
                core.clearDiskCache()
                core.shutdown()
                deleteAppleCacheDirWithRetry(cacheDir)
            }
        }

    private fun createObservedMacosCore(cacheDir: Path, memoryCacheCapacityBytes: Long): GlideCore =
        GlideCore.Builder()
            .withAppleDefaults(cacheDirectory = cacheDir)
            .memoryCache(LruCoreMemoryCache(memoryCacheCapacityBytes))
            .arrayPool(CoreLruArrayPool(ARRAY_POOL_CAPACITY_BYTES))
            .components {
                append(
                    ParityBytePayload::class,
                    BufferedSource::class,
                    ParityBytePayloadModelLoader.Factory(),
                )
            }
            .build()

    private suspend fun measureSingleImageBytes(jpegBytes: ByteArray): Long {
        val probe = ParityPlatformHarness.createGlideCore()
        return try {
            val result =
                probe.execute(
                    ImageRequest.Builder(
                            ParityBytePayload("macos-probe", jpegBytes),
                            PlatformImage::class,
                        )
                        .build()
                )
            val success = assertIs<GlideResult.Success<PlatformImage>>(result)
            try {
                success.value.byteSize.toLong()
            } finally {
                success.release()
            }
        } finally {
            ParityPlatformHarness.shutdown(probe)
        }
    }

    private suspend fun populateCacheAndArrayPool(
        core: GlideCore,
        jpegBytes: ByteArray,
        prefix: String,
        entryCount: Int,
    ) {
        var totalExpected = 0L
        for (i in 0 until entryCount) {
            val requestBuilder =
                if (entryCount == 1) {
                    // Raw ByteArray skips memory cache by default unless skipMemoryCache(false) is
                    // set.
                    ImageRequest.Builder(jpegBytes, PlatformImage::class)
                        .config(RequestConfig.Builder().skipMemoryCache(false).build())
                } else {
                    ImageRequest.Builder(
                        ParityBytePayload("$prefix-$i", jpegBytes),
                        PlatformImage::class,
                    )
                }
            val result = core.execute(requestBuilder.build())
            val success = assertIs<GlideResult.Success<PlatformImage>>(result)
            totalExpected += success.value.byteSize.toLong()
            success.release()
        }
        val mark = TimeSource.Monotonic.markNow()
        while (core.memoryCache.currentSize < totalExpected && mark.elapsedNow() < SETTLE_TIMEOUT) {
            withContext(Dispatchers.Default) { delay(POLL_INTERVAL) }
        }
        core.arrayPool.clearMemory()
        repeat(POOL_CHUNKS) {
            core.arrayPool.put(ByteArray(POOL_CHUNK_BYTES))
            core.arrayPool.put(IntArray(POOL_INT_ELEMENTS))
        }
    }

    private companion object {
        private val TEST_TIMEOUT = 60.seconds
        private val SETTLE_TIMEOUT = 3.seconds
        private val POLL_INTERVAL = 10.milliseconds
        private const val CACHE_ENTRY_COUNT = 4
        private const val ARRAY_POOL_CAPACITY_BYTES = 128 * 1024
        private const val POOL_CHUNKS = 4
        private const val POOL_CHUNK_BYTES = 16 * 1024
        private const val POOL_INT_ELEMENTS = 4 * 1024
    }
}
