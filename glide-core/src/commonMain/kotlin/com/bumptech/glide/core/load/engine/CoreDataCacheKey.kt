package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.KeyDigest

/**
 * Disk cache key for original unmodified source data combined with a request [signature].
 *
 * [updateDiskCacheKey] digests [sourceKey] followed by [signature] in the exact byte order of
 * Glide's `DataCacheKey`.
 */
public class CoreDataCacheKey(public val sourceKey: CoreKey, public val signature: CoreKey) :
    CoreKey {
    override fun equals(other: Any?): Boolean =
        other is CoreDataCacheKey && sourceKey == other.sourceKey && signature == other.signature

    override fun hashCode(): Int {
        var result = sourceKey.hashCode()
        result = HASH_MULTIPLIER * result + signature.hashCode()
        return result
    }

    override fun updateDiskCacheKey(digest: KeyDigest) {
        sourceKey.updateDiskCacheKey(digest)
        signature.updateDiskCacheKey(digest)
    }

    override fun toString(): String = "CoreDataCacheKey{sourceKey=$sourceKey, signature=$signature}"

    private companion object {
        private const val HASH_MULTIPLIER = 31
    }
}
