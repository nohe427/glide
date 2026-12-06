package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.util.CoreLruCache
import com.bumptech.glide.core.util.sha256BytesToHex

/**
 * Generates and caches safe, unique 64-character lowercase hex SHA-256 file names from [CoreKey]
 * instances.
 */
public class CoreSafeKeyGenerator {
    private val loadIdToSafeHash = CoreLruCache<CoreKey, String>(CACHE_SIZE)
    private val poolLock = ReentrantLock()
    private val digestPool = ArrayDeque<Sha256Digest>(DIGEST_POOL_SIZE)

    /** Returns the 64-character lowercase hexadecimal SHA-256 disk cache key for [key]. */
    public fun getSafeKey(key: CoreKey): String {
        val safeKey = loadIdToSafeHash.get(key) ?: calculateHexStringDigest(key)
        loadIdToSafeHash.put(key, safeKey)
        return safeKey
    }

    private fun calculateHexStringDigest(key: CoreKey): String {
        val digest = acquireDigest()
        return try {
            key.updateDiskCacheKey(digest)
            sha256BytesToHex(digest.digest())
        } finally {
            releaseDigest(digest)
        }
    }

    private fun acquireDigest(): Sha256Digest =
        poolLock.withLock { digestPool.removeLastOrNull() } ?: Sha256Digest()

    private fun releaseDigest(digest: Sha256Digest) {
        digest.reset()
        poolLock.withLock {
            if (digestPool.size < DIGEST_POOL_SIZE) {
                digestPool.addLast(digest)
            }
        }
    }

    private companion object {
        private const val CACHE_SIZE = 1000L
        private const val DIGEST_POOL_SIZE = 10
    }
}
