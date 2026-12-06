package com.bumptech.glide.core.load.model

/**
 * Factory for lazily constructing an HTTP header value (for example, an OAuth token) on demand.
 *
 * Implementations used as part of cache keys should implement [equals] and [hashCode].
 */
public fun interface CoreLazyHeaderFactory {
    /**
     * Returns an HTTP header value, or `null`/empty if this factory should be excluded from the
     * combined header value.
     */
    public fun buildHeader(): String?
}
