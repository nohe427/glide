package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.engine.cache.CloseableCoreDiskCache
import com.bumptech.glide.core.load.engine.cache.CoreDiskCache
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import kotlin.test.Test
import kotlin.test.assertEquals
import okio.BufferedSink

public class CoreEngineDiskCacheCloseTest {
    @Test
    public fun shutdownClosesCloseableDiskCache327() {
        val closeableDiskCache =
            object : CoreDiskCache, CloseableCoreDiskCache {
                var closeCount: Int = 0
                    private set

                override suspend fun get(key: CoreKey): CoreDiskCache.Snapshot? = null

                override suspend fun put(key: CoreKey, writer: suspend (BufferedSink) -> Boolean) =
                    Unit

                override suspend fun delete(key: CoreKey) = Unit

                override suspend fun clear() = Unit

                override fun close() {
                    closeCount++
                }
            }
        val engine =
            CoreEngine(
                memoryCache = LruCoreMemoryCache(size = CACHE_BYTES),
                diskCache = closeableDiskCache,
            )

        engine.shutdown()

        assertEquals(1, closeableDiskCache.closeCount)
    }

    private companion object {
        private const val CACHE_BYTES = 1024L
    }
}
