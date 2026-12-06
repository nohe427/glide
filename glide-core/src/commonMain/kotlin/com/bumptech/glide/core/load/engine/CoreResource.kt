package com.bumptech.glide.core.load.engine

import kotlin.reflect.KClass

/**
 * A resource interface that wraps a particular type so that it can be pooled and reused across
 * platforms.
 *
 * @param Z The type of resource wrapped by this instance.
 */
public interface CoreResource<Z : Any> {
    /** Returns the [KClass] of the wrapped resource. */
    public val resourceClass: KClass<Z>

    /** Returns an instance of the wrapped resource. */
    public fun get(): Z

    /** Returns the size in bytes of the wrapped resource used to account for memory cache usage. */
    public val size: Int

    /**
     * Cleans up and recycles internal resources once there are no active consumers and this
     * resource has been evicted from cache or replaced during transformation/transcoding.
     */
    public fun recycle()
}
