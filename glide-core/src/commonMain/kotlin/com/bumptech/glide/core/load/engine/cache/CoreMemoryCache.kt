package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.MemoryPressure
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.engine.CoreResource

/** An interface for adding and removing [CoreResource] instances from an in-memory cache. */
public interface CoreMemoryCache {
    /** Listener invoked whenever a [CoreResource] is evicted or replaced in the cache. */
    public fun interface ResourceRemovedListener {
        /** Called when [removed] has been evicted or replaced in the cache. */
        public fun onResourceRemoved(removed: CoreResource<*>)
    }

    /** Returns the sum of the sizes of all contents currently stored in the cache, in bytes. */
    public val currentSize: Long

    /** Returns the current maximum size of the cache, in bytes. */
    public val maxSize: Long

    /**
     * Adjusts the maximum size of the cache by multiplying its initial maximum size by
     * [multiplier].
     *
     * If the updated maximum size is smaller than [currentSize], least-recently-used items are
     * evicted until [currentSize] is less than or equal to [maxSize].
     *
     * @param multiplier A size multiplier `>= 0`.
     */
    public fun setSizeMultiplier(multiplier: Float)

    /** Removes the value for [key] and returns it if present, or `null` otherwise. */
    public fun remove(key: CoreKey): CoreResource<*>?

    /**
     * Adds [resource] to the cache under [key] and returns the previous value associated with
     * [key], or `null` if no entry was present.
     */
    public fun put(key: CoreKey, resource: CoreResource<*>?): CoreResource<*>?

    /** Sets the [listener] to be notified when a resource is removed from the cache. */
    public fun setResourceRemovedListener(listener: ResourceRemovedListener?)

    /** Evicts all items from the memory cache. */
    public fun clearMemory()

    /** Trims the memory cache in response to the platform-independent [pressure] signal. */
    public fun trimMemory(pressure: MemoryPressure)
}
