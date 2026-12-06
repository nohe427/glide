package com.bumptech.glide.core.load

/**
 * Uniquely identifies a piece of cached data across memory and disk caches.
 *
 * Implementations must implement [equals] and [hashCode], and must contribute all uniquely
 * identifying state to [updateDiskCacheKey].
 */
public interface CoreKey {
    /**
     * Adds all uniquely identifying information to [digest].
     *
     * Calling reset on the digest inside this method results in undefined behavior.
     */
    public fun updateDiskCacheKey(digest: KeyDigest)

    override fun equals(other: Any?): Boolean

    override fun hashCode(): Int

    public companion object {
        /** Canonical charset name used when encoding string keys. */
        public const val STRING_CHARSET_NAME: String = "UTF-8"
    }
}
