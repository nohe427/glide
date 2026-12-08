package com.bumptech.glide.parity

import com.bumptech.glide.core.CoreMemoryPoolCleaner
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.MemoryPressure
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.engine.cache.NoOpDiskCache
import com.bumptech.glide.parity.fixtures.ParityFixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest

/**
 * Cross-platform memory pressure reclamation parity suite verifying deterministic eviction
 * percentages across [MemoryPressure] levels (`UI_HIDDEN`, `RUNNING_CRITICAL`, `BACKGROUND`),
 * `clearMemory()`, and strict `#687` cache-before-pool cleanup ordering.
 */
internal class MemoryPressureReclamationParityTest : PlatformParityTestBase() {
    @Test
    fun trimMemoryAndClearMemoryReclaimDeterministicPercentagesFromCacheAndArrayPool() =
        runTest(timeout = TEST_TIMEOUT) {
            val sampleBytes = ParityFixtures.loadExifSample("Landscape_1.jpg")
            val singleImageBytes = measureSingleImageBytes(sampleBytes)
            assertTrue(singleImageBytes > 0L, "Decoded PlatformImage byteSize must be > 0")

            val cacheCapacity = singleImageBytes * CACHE_ENTRY_COUNT
            val poolCapacity = ARRAY_POOL_CAPACITY_BYTES
            val core =
                ParityPlatformHarness.createGlideCore(
                    memoryCacheBytes = cacheCapacity,
                    arrayPoolBytes = poolCapacity,
                )
            try {
                // 1. UI_HIDDEN must evict >= 50% (down to <= maxSize / 2) of both cache and pool.
                populateCacheAndPool(core, sampleBytes, "ui-hidden", cacheCapacity)
                assertEquals(cacheCapacity, core.memoryCache.currentSize)
                assertEquals(poolCapacity, core.arrayPool.currentSize)

                core.trimMemory(MemoryPressure.UI_HIDDEN)
                assertTrue(core.memoryCache.currentSize <= cacheCapacity / 2L)
                assertTrue(core.arrayPool.currentSize <= poolCapacity / 2)

                // 2. RUNNING_CRITICAL must evict >= 50% (down to <= maxSize / 2).
                core.clearMemory()
                populateCacheAndPool(core, sampleBytes, "running-critical", cacheCapacity)
                assertEquals(cacheCapacity, core.memoryCache.currentSize)
                assertEquals(poolCapacity, core.arrayPool.currentSize)

                core.trimMemory(MemoryPressure.RUNNING_CRITICAL)
                assertTrue(core.memoryCache.currentSize <= cacheCapacity / 2L)
                assertTrue(core.arrayPool.currentSize <= poolCapacity / 2)

                // 3. BACKGROUND must evict 100% of both memory cache and array pool.
                core.clearMemory()
                populateCacheAndPool(core, sampleBytes, "background", cacheCapacity)
                assertEquals(cacheCapacity, core.memoryCache.currentSize)
                assertEquals(poolCapacity, core.arrayPool.currentSize)

                core.trimMemory(MemoryPressure.BACKGROUND)
                assertEquals(0L, core.memoryCache.currentSize, "BACKGROUND must clear 100% cache")
                assertEquals(0, core.arrayPool.currentSize, "BACKGROUND must clear 100% arrayPool")

                // 4. clearMemory() must evict 100% of both memory cache and array pool.
                populateCacheAndPool(core, sampleBytes, "clear", cacheCapacity)
                assertEquals(cacheCapacity, core.memoryCache.currentSize)
                assertEquals(poolCapacity, core.arrayPool.currentSize)

                core.clearMemory()
                assertEquals(0L, core.memoryCache.currentSize, "clearMemory must clear 100% cache")
                assertEquals(0, core.arrayPool.currentSize, "clearMemory must clear 100% pool")
            } finally {
                ParityPlatformHarness.shutdown(core)
            }
        }

    private suspend fun measureSingleImageBytes(sampleBytes: ByteArray): Long {
        val probeCore = ParityPlatformHarness.createGlideCore()
        return try {
            val probeResult =
                probeCore.execute(
                    ImageRequest.Builder(
                            ParityBytePayload("probe", sampleBytes),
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
            ParityPlatformHarness.shutdown(probeCore)
        }
    }

    @Test
    fun enforcesStrict687OrderingMemoryCacheBeforeRegisteredPoolCleaners() {
        val events = mutableListOf<String>()
        val backingCache = LruCoreMemoryCache(ORDERING_CACHE_BYTES)
        val trackingCache =
            object : com.bumptech.glide.core.load.engine.cache.CoreMemoryCache by backingCache {
                override fun clearMemory() {
                    events.add("memoryCache.clearMemory")
                    backingCache.clearMemory()
                }

                override fun trimMemory(pressure: MemoryPressure) {
                    events.add("memoryCache.trimMemory:$pressure")
                    backingCache.trimMemory(pressure)
                }
            }
        val trackingCleaner =
            object : CoreMemoryPoolCleaner {
                override fun clearMemory() {
                    events.add("poolCleaner.clearMemory")
                }

                override fun trimMemory(pressure: MemoryPressure) {
                    events.add("poolCleaner.trimMemory:$pressure")
                }
            }

        val core =
            GlideCore.Builder()
                .memoryCache(trackingCache)
                .arrayPool(CoreLruArrayPool(ARRAY_POOL_CAPACITY_BYTES))
                .diskCache(NoOpDiskCache())
                .registerPoolCleaner(trackingCleaner)
                .build()
        try {
            core.trimMemory(MemoryPressure.UI_HIDDEN)
            core.trimMemory(MemoryPressure.BACKGROUND)
            core.clearMemory()

            assertEquals(
                listOf(
                    "memoryCache.trimMemory:UI_HIDDEN",
                    "poolCleaner.trimMemory:UI_HIDDEN",
                    "memoryCache.trimMemory:BACKGROUND",
                    "poolCleaner.trimMemory:BACKGROUND",
                    "memoryCache.clearMemory",
                    "poolCleaner.clearMemory",
                ),
                events,
            )
        } finally {
            core.shutdown()
        }
    }

    private suspend fun populateCacheAndPool(
        core: GlideCore,
        jpegBytes: ByteArray,
        prefix: String,
        expectedCacheBytes: Long,
    ) {
        for (i in 0 until CACHE_ENTRY_COUNT) {
            val payload = ParityBytePayload("$prefix-$i", jpegBytes)
            val result = core.execute(ImageRequest.Builder(payload, PlatformImage::class).build())
            val success = assertIs<GlideResult.Success<PlatformImage>>(result)
            success.release()
        }
        // CoreEngineJob releases its pending-callback hold immediately after resuming
        // GlideCore.execute() on the worker thread; yield briefly until all 4 released entries
        // have moved from activeResources into LruCoreMemoryCache.
        awaitMemoryCacheSize(core, expectedCacheBytes)

        // Verify entries actually reside in memory cache via a synchronous hit check.
        val verifyHit =
            core.execute(
                ImageRequest.Builder(
                        ParityBytePayload("$prefix-0", jpegBytes),
                        PlatformImage::class,
                    )
                    .build()
            )
        val hitSuccess = assertIs<GlideResult.Success<PlatformImage>>(verifyHit)
        assertEquals(CoreDataSource.MEMORY_CACHE, hitSuccess.dataSource)
        hitSuccess.release()

        // Clear any small EXIF scratch arrays returned to arrayPool during JPEG decoding, then
        // fill arrayPool to exact 100% capacity with 4 byte arrays + 4 int arrays (16 KiB each).
        core.arrayPool.clearMemory()
        repeat(ARRAY_CHUNK_COUNT) {
            core.arrayPool.put(ByteArray(BYTE_ARRAY_CHUNK_SIZE))
            core.arrayPool.put(IntArray(INT_ARRAY_CHUNK_ELEMENTS))
        }
    }

    private suspend fun awaitMemoryCacheSize(core: GlideCore, expectedBytes: Long) {
        val mark = kotlin.time.TimeSource.Monotonic.markNow()
        while (core.memoryCache.currentSize < expectedBytes && mark.elapsedNow() < SETTLE_TIMEOUT) {
            kotlinx.coroutines.yield()
        }
    }

    private companion object {
        private val TEST_TIMEOUT = 60.seconds
        private val SETTLE_TIMEOUT = 2.seconds
        private const val CACHE_ENTRY_COUNT = 4
        private const val ORDERING_CACHE_BYTES = 1024L * 1024L
        private const val ARRAY_CHUNK_COUNT = 4
        private const val BYTE_ARRAY_CHUNK_SIZE = 16 * 1024 // 4 * 16 KiB = 64 KiB
        private const val INT_ARRAY_CHUNK_ELEMENTS = 4 * 1024 // 4 * 16 KiB = 64 KiB
        private const val ARRAY_POOL_CAPACITY_BYTES = 128 * 1024 // 128 KiB total
    }
}
