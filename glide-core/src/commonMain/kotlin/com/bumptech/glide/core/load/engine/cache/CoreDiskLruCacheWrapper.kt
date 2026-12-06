package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.util.CoreLogger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.BufferedSink
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.use

/**
 * Default filesystem-backed [CoreDiskCache] implementation wrapping [OkioDiskLruCache],
 * [CoreSafeKeyGenerator], and [CoreDiskCacheWriteLocker].
 *
 * Preserves Glide's write-lock short-circuiting when another writer populated the same key first
 * and Glide issue `#2465` reset-on-clear semantics so that subsequent requests recover cleanly even
 * if clearing the cache directory throws an [IOException].
 *
 * @param fileSystem The Okio [FileSystem] backing the cache.
 * @param directory Exclusive directory where cache files and the v1 journal are stored.
 * @param maxSize Maximum byte size of cached values before LRU eviction.
 * @param dispatcher [CoroutineDispatcher] used for disk I/O.
 * @param appVersion Application cache version written into the journal header.
 * @param safeKeyGenerator Generator used to hash [CoreKey] instances into safe disk cache keys.
 */
public class CoreDiskLruCacheWrapper(
    private val fileSystem: FileSystem,
    private val directory: Path,
    private val maxSize: Long,
    private val dispatcher: CoroutineDispatcher,
    private val appVersion: Int = DEFAULT_APP_VERSION,
    private val safeKeyGenerator: CoreSafeKeyGenerator = CoreSafeKeyGenerator(),
) : CoreDiskCache {
    private val writeLocker = CoreDiskCacheWriteLocker()
    private val cacheMutex = Mutex()
    private var diskLruCache: OkioDiskLruCache? = null

    private suspend fun getDiskCache(): OkioDiskLruCache =
        cacheMutex.withLock {
            val existing = diskLruCache
            if (existing != null) {
                existing
            } else {
                val created =
                    OkioDiskLruCache.open(
                        fileSystem = fileSystem,
                        directory = directory,
                        maxSize = maxSize,
                        dispatcher = dispatcher,
                        appVersion = appVersion,
                    )
                diskLruCache = created
                created
            }
        }

    override suspend fun get(key: CoreKey): CoreDiskCache.Snapshot? {
        val safeKey = safeKeyGenerator.getSafeKey(key)
        if (CoreLogger.isLoggable(TAG, CoreLogger.VERBOSE)) {
            CoreLogger.v(TAG, "Get: Obtained: $safeKey for Key: $key")
        }
        return try {
            getDiskCache().get(safeKey)
        } catch (e: IOException) {
            if (CoreLogger.isLoggable(TAG, CoreLogger.WARN)) {
                CoreLogger.w(TAG, "Unable to get from disk cache", e)
            }
            null
        }
    }

    override suspend fun put(key: CoreKey, writer: suspend (BufferedSink) -> Boolean) {
        val safeKey = safeKeyGenerator.getSafeKey(key)
        writeLocker.withWriteLock(safeKey) {
            if (CoreLogger.isLoggable(TAG, CoreLogger.VERBOSE)) {
                CoreLogger.v(TAG, "Put: Obtained: $safeKey for Key: $key")
            }
            try {
                val diskCache = getDiskCache()
                val current = diskCache.get(safeKey)
                if (current != null) {
                    current.close()
                    return
                }

                val editor =
                    diskCache.edit(safeKey)
                        ?: throw IllegalStateException("Had two simultaneous puts for: $safeKey")
                try {
                    val committed =
                        editor.newSink(0).use { sink ->
                            val wrote = writer(sink)
                            if (wrote) {
                                sink.flush()
                            }
                            wrote
                        }
                    if (committed) {
                        editor.commit()
                    }
                } finally {
                    editor.abortUnlessCommitted()
                }
            } catch (e: IOException) {
                if (CoreLogger.isLoggable(TAG, CoreLogger.WARN)) {
                    CoreLogger.w(TAG, "Unable to put to disk cache", e)
                }
            }
        }
    }

    override suspend fun delete(key: CoreKey) {
        val safeKey = safeKeyGenerator.getSafeKey(key)
        try {
            getDiskCache().remove(safeKey)
        } catch (e: IOException) {
            if (CoreLogger.isLoggable(TAG, CoreLogger.WARN)) {
                CoreLogger.w(TAG, "Unable to delete from disk cache", e)
            }
        }
    }

    override suspend fun clear() {
        cacheMutex.withLock {
            try {
                val cache =
                    diskLruCache
                        ?: OkioDiskLruCache.open(
                            fileSystem = fileSystem,
                            directory = directory,
                            maxSize = maxSize,
                            dispatcher = dispatcher,
                            appVersion = appVersion,
                        )
                diskLruCache = cache
                cache.delete()
            } catch (e: IOException) {
                if (CoreLogger.isLoggable(TAG, CoreLogger.WARN)) {
                    CoreLogger.w(
                        TAG,
                        "Unable to clear disk cache or disk cache cleared externally",
                        e,
                    )
                }
            } finally {
                // Delete can close the cache and still throw. Resetting the handle ensures
                // subsequent requests reopen a fresh cache instead of using a closed instance.
                // See Glide issue #2465.
                diskLruCache = null
            }
        }
    }

    private companion object {
        private const val TAG = "CoreDiskLruCacheWrapper"
        private const val DEFAULT_APP_VERSION = 1
    }
}
