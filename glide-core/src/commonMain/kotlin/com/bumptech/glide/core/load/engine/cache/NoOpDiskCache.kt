package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.load.CoreKey
import okio.BufferedSink

/** A no-op [CoreDiskCache] implementation that returns `null` for all reads and ignores writes. */
public class NoOpDiskCache : CoreDiskCache {
    override suspend fun get(key: CoreKey): CoreDiskCache.Snapshot? = null

    override suspend fun put(key: CoreKey, writer: suspend (BufferedSink) -> Boolean) {
        // Do nothing.
    }

    override suspend fun delete(key: CoreKey) {
        // Do nothing.
    }

    override suspend fun clear() {
        // Do nothing.
    }
}
