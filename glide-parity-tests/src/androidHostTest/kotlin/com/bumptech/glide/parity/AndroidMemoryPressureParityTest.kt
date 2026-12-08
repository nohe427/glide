package com.bumptech.glide.parity

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.cache.NoOpDiskCache
import com.bumptech.glide.core.withAndroidDefaults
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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * Android production-defaults parity tests verifying that unmodified [withAndroidDefaults] attaches
 * a live [com.bumptech.glide.core.AndroidMemoryPressureBridge] and responds to OS `onTrimMemory` /
 * `onLowMemory` signals before unregistering cleanly on [GlideCore.shutdown].
 */
internal class AndroidMemoryPressureParityTest : PlatformParityTestBase() {
    @Suppress("DEPRECATION")
    @Test
    fun unmodifiedWithAndroidDefaultsReactsToBackgroundTrimAndLowMemoryAndUnregisters() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val application = context.applicationContext as Application
            val core = GlideCore.Builder().withAndroidDefaults(context).build()
            val jpegBytes = ParityFixtures.loadExifSample("Landscape_1.jpg")
            try {
                assertFalse(core.diskCache is NoOpDiskCache)
                populateCacheAndArrayPool(core, jpegBytes, "android-unmodified", entryCount = 1)
                assertTrue(core.memoryCache.currentSize > 0L)
                assertTrue(core.arrayPool.currentSize > 0)

                application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
                assertEquals(0L, core.memoryCache.currentSize)
                assertEquals(0, core.arrayPool.currentSize)

                populateCacheAndArrayPool(core, jpegBytes, "android-lowmem", entryCount = 1)
                assertTrue(core.memoryCache.currentSize > 0L)
                assertTrue(core.arrayPool.currentSize > 0)

                application.onLowMemory()
                assertEquals(0L, core.memoryCache.currentSize)
                assertEquals(0, core.arrayPool.currentSize)
            } finally {
                core.clearDiskCache()
                core.shutdown()
            }

            application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
            application.onLowMemory()
        }

    @Suppress("DEPRECATION")
    @Test
    fun activeAndroidBridgeEnforcesPartialTrimOnUiHiddenAndRunningCritical() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val application = context.applicationContext as Application
        val jpegBytes = ParityFixtures.loadExifSample("Landscape_1.jpg")
        val singleImageBytes = measureSingleImageBytes(jpegBytes)
        val cacheCapacity = singleImageBytes * CACHE_ENTRY_COUNT
        val core =
            ParityPlatformHarness.createGlideCore(
                memoryCacheBytes = cacheCapacity,
                arrayPoolBytes = ARRAY_POOL_CAPACITY_BYTES,
            )
        try {
            assertFalse(core.diskCache is NoOpDiskCache)
            populateCacheAndArrayPool(core, jpegBytes, "android-uihidden", CACHE_ENTRY_COUNT)
            assertEquals(cacheCapacity, core.memoryCache.currentSize)
            assertEquals(ARRAY_POOL_CAPACITY_BYTES, core.arrayPool.currentSize)

            application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            assertTrue(core.memoryCache.currentSize <= cacheCapacity / 2L)
            assertTrue(core.arrayPool.currentSize <= ARRAY_POOL_CAPACITY_BYTES / 2)

            core.clearMemory()
            populateCacheAndArrayPool(core, jpegBytes, "android-critical", CACHE_ENTRY_COUNT)
            application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
            assertTrue(core.memoryCache.currentSize <= cacheCapacity / 2L)
            assertTrue(core.arrayPool.currentSize <= ARRAY_POOL_CAPACITY_BYTES / 2)
        } finally {
            core.clearDiskCache()
            ParityPlatformHarness.shutdown(core)
        }
    }

    private suspend fun measureSingleImageBytes(jpegBytes: ByteArray): Long {
        val probe = ParityPlatformHarness.createGlideCore()
        return try {
            val result =
                probe.execute(
                    ImageRequest.Builder(
                            ParityBytePayload("android-mem-probe", jpegBytes),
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
        val memCacheConfig =
            com.bumptech.glide.core.request.RequestConfig.Builder().skipMemoryCache(false).build()
        var totalExpected = 0L
        for (i in 0 until entryCount) {
            val model: Any =
                if (entryCount == 1) jpegBytes else ParityBytePayload("$prefix-$i", jpegBytes)
            val result =
                core.execute(
                    ImageRequest.Builder(model, PlatformImage::class).config(memCacheConfig).build()
                )
            val success = assertIs<GlideResult.Success<PlatformImage>>(result)
            totalExpected += success.value.byteSize.toLong()
            success.release()
        }
        val mark = TimeSource.Monotonic.markNow()
        while (core.memoryCache.currentSize < totalExpected && mark.elapsedNow() < SETTLE_TIMEOUT) {
            withContext(Dispatchers.Default) { delay(POLL_INTERVAL) }
        }
        val probeModel: Any =
            if (entryCount == 1) jpegBytes else ParityBytePayload("$prefix-0", jpegBytes)
        val verify =
            core.execute(
                ImageRequest.Builder(probeModel, PlatformImage::class)
                    .config(memCacheConfig)
                    .build()
            )
        val hit = assertIs<GlideResult.Success<PlatformImage>>(verify)
        assertEquals(CoreDataSource.MEMORY_CACHE, hit.dataSource)
        hit.release()

        core.arrayPool.clearMemory()
        repeat(POOL_CHUNKS) {
            core.arrayPool.put(ByteArray(POOL_CHUNK_BYTES))
            core.arrayPool.put(IntArray(POOL_INT_ELEMENTS))
        }
    }

    private companion object {
        private val SETTLE_TIMEOUT = 3.seconds
        private val POLL_INTERVAL = 10.milliseconds
        private const val CACHE_ENTRY_COUNT = 4
        private const val ARRAY_POOL_CAPACITY_BYTES = 128 * 1024
        private const val POOL_CHUNKS = 4
        private const val POOL_CHUNK_BYTES = 16 * 1024
        private const val POOL_INT_ELEMENTS = 4 * 1024
    }
}
