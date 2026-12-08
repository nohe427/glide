package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.load.CoreKey
import okio.BufferedSink
import okio.BufferedSource
import okio.Path

/**
 * Multiplatform suspending interface for reading from and writing to a disk cache.
 *
 * All operations are `suspend` functions so implementations may back onto local filesystem I/O
 * (such as [OkioDiskLruCache]) or asynchronous browser storage without blocking the calling thread
 * or event loop.
 */
public interface CoreDiskCache {
    /**
     * Returns a [Snapshot] of the cached entry for [key], or `null` if no entry exists or it could
     * not be opened.
     *
     * Callers must close the returned [Snapshot] when finished reading.
     */
    public suspend fun get(key: CoreKey): Snapshot?

    /**
     * Writes an entry for [key] using [writer].
     *
     * [writer] receives a [BufferedSink] backed by a staging file or buffer and must return `true`
     * to commit the entry or `false` to abort it.
     */
    public suspend fun put(key: CoreKey, writer: suspend (BufferedSink) -> Boolean)

    /** Removes the cached entry for [key] if present. */
    public suspend fun delete(key: CoreKey)

    /** Removes all entries from the disk cache. */
    public suspend fun clear()

    /**
     * A snapshot of a cached disk entry.
     *
     * Filesystem-backed caches expose a non-null [filePath] so platform adapters (for example
     * Android `ByteBufferUtil.fromFile`, `ParcelFileDescriptor`, and
     * `ImageDecoder.createSource(file)`) can read directly without extra byte copies. Virtual or
     * browser caches return `null` for [filePath].
     */
    public interface Snapshot : AutoCloseable {
        /** Opens a [BufferedSource] to read the cached bytes from the beginning. */
        public fun openSource(): BufferedSource

        /**
         * Local filesystem [Path] of the cached file, or `null` when this cache is not backed by a
         * local filesystem path.
         */
        public val filePath: Path?
    }
}

/**
 * Internal lifecycle extension for [CoreDiskCache] implementations (and test doubles) that hold
 * closeable resources such as journal writers or open file handles.
 */
internal interface CloseableCoreDiskCache {
    /** Closes underlying resources idempotently without throwing on repeated calls. */
    fun close()
}

/**
 * Closes [this] disk cache if it supports lifecycle teardown via [CloseableCoreDiskCache] or
 * [CoreDiskLruCacheWrapper], without exposing a public ABI change on [CoreDiskCache].
 */
internal fun CoreDiskCache.closeIfCloseable() {
    when (this) {
        is CloseableCoreDiskCache -> close()
        is CoreDiskLruCacheWrapper -> close()
    }
}
