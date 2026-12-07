package com.bumptech.glide.parity

import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.engine.cache.NoOpDiskCache
import com.bumptech.glide.core.withAppleDefaults
import com.bumptech.glide.parity.fixtures.ParityFixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import okio.BufferedSource
import platform.Foundation.NSDate
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSRunLoop
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationDidReceiveMemoryWarningNotification

/**
 * iOS Jetsam protection parity suite verifying that posting
 * `UIApplicationDidReceiveMemoryWarningNotification` reclaims 100% of `GlideCore`'s memory cache
 * and array pool within `<= 100ms`, and `UIApplicationDidEnterBackgroundNotification` trims both by
 * `>= 50%` via `withAppleDefaults(registerMemoryWarningObserver = true)`.
 */
internal class IosMemoryWarningParityTest {
    @Test
    fun uiApplicationMemoryWarningClears100PercentOfCacheAndArrayPoolWithin100Ms() =
        runTest(timeout = TEST_TIMEOUT) {
            val jpegBytes = ParityFixtures.loadExifSample("Landscape_1.jpg")
            val singleImageBytes = measureSingleImageBytes(jpegBytes)
            assertTrue(singleImageBytes > 0L, "Decoded ApplePlatformImage byteSize must be > 0")

            val cacheCapacity = singleImageBytes * CACHE_IMAGE_COUNT
            val core = createObservedAppleCore(cacheCapacity)
            try {
                populateCacheAndPool(core, jpegBytes, "ios-mem", cacheCapacity)
                assertEquals(cacheCapacity, core.memoryCache.currentSize)
                assertEquals(ARRAY_POOL_CAPACITY_BYTES, core.arrayPool.currentSize)

                val startMark = TimeSource.Monotonic.markNow()
                NSNotificationCenter.defaultCenter.postNotificationName(
                    aName = UIApplicationDidReceiveMemoryWarningNotification,
                    `object` = null,
                )
                if (core.memoryCache.currentSize > 0L || core.arrayPool.currentSize > 0) {
                    NSRunLoop.currentRunLoop.runUntilDate(
                        NSDate.dateWithTimeIntervalSinceNow(RUNLOOP_PUMP_SECONDS)
                    )
                }
                val elapsed = startMark.elapsedNow()

                assertEquals(0L, core.memoryCache.currentSize, "memoryCache must clear 100%")
                assertEquals(0, core.arrayPool.currentSize, "arrayPool must clear 100%")
                assertTrue(
                    elapsed <= MAX_RECLAMATION_LATENCY,
                    "Memory warning reclamation took $elapsed (> $MAX_RECLAMATION_LATENCY)",
                )

                populateCacheAndPool(core, jpegBytes, "ios-bg", cacheCapacity)
                assertEquals(cacheCapacity, core.memoryCache.currentSize)
                assertEquals(ARRAY_POOL_CAPACITY_BYTES, core.arrayPool.currentSize)

                NSNotificationCenter.defaultCenter.postNotificationName(
                    aName = UIApplicationDidEnterBackgroundNotification,
                    `object` = null,
                )
                assertTrue(core.memoryCache.currentSize <= cacheCapacity / 2L)
                assertTrue(core.memoryCache.currentSize < cacheCapacity)
                assertTrue(core.arrayPool.currentSize <= ARRAY_POOL_CAPACITY_BYTES / 2)
                assertTrue(core.arrayPool.currentSize < ARRAY_POOL_CAPACITY_BYTES)
            } finally {
                core.shutdown()
            }
        }

    private suspend fun measureSingleImageBytes(jpegBytes: ByteArray): Long {
        val probeCore = ParityPlatformHarness.createGlideCore()
        return try {
            val probeResult =
                probeCore.execute(
                    ImageRequest.Builder(
                            ParityBytePayload("ios-probe", jpegBytes),
                            PlatformImage::class,
                        )
                        .build()
                )
            val success = assertIs<GlideResult.Success<PlatformImage>>(probeResult)
            try {
                success.value.byteSize.toLong()
            } finally {
                success.release()
            }
        } finally {
            probeCore.shutdown()
        }
    }

    private fun createObservedAppleCore(memoryCacheCapacityBytes: Long): GlideCore =
        GlideCore.Builder()
            .withAppleDefaults(registerMemoryWarningObserver = true)
            .memoryCache(LruCoreMemoryCache(memoryCacheCapacityBytes))
            .arrayPool(CoreLruArrayPool(ARRAY_POOL_CAPACITY_BYTES))
            .diskCache(NoOpDiskCache())
            .components {
                append(
                    ParityBytePayload::class,
                    BufferedSource::class,
                    ParityBytePayloadModelLoader.Factory(),
                )
            }
            .build()

    private suspend fun populateCacheAndPool(
        core: GlideCore,
        jpegBytes: ByteArray,
        prefix: String,
        expectedCacheBytes: Long,
    ) {
        for (i in 0 until CACHE_IMAGE_COUNT) {
            val result =
                core.execute(
                    ImageRequest.Builder(
                            ParityBytePayload("$prefix-$i", jpegBytes),
                            PlatformImage::class,
                        )
                        .build()
                )
            val success = assertIs<GlideResult.Success<PlatformImage>>(result)
            success.release()
        }
        val settleMark = TimeSource.Monotonic.markNow()
        while (
            core.memoryCache.currentSize < expectedCacheBytes &&
                settleMark.elapsedNow() < SETTLE_TIMEOUT
        ) {
            yield()
        }
        core.arrayPool.clearMemory()
        repeat(ARRAY_CHUNK_COUNT) {
            core.arrayPool.put(ByteArray(BYTE_CHUNK_BYTES))
            core.arrayPool.put(IntArray(INT_CHUNK_ELEMENTS))
        }
    }

    private companion object {
        private val TEST_TIMEOUT = 60.seconds
        private val SETTLE_TIMEOUT = 2.seconds
        private val MAX_RECLAMATION_LATENCY = 100.milliseconds
        private const val RUNLOOP_PUMP_SECONDS = 0.01
        private const val ARRAY_POOL_CAPACITY_BYTES = 128 * 1024
        private const val CACHE_IMAGE_COUNT = 4
        private const val ARRAY_CHUNK_COUNT = 4
        private const val BYTE_CHUNK_BYTES = 16 * 1024
        private const val INT_CHUNK_ELEMENTS = 4 * 1024
    }
}
