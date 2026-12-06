package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.MemoryPressure
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.engine.CoreResource
import kotlin.concurrent.Volatile

/**
 * A no-op [CoreMemoryCache] implementation that never retains entries and immediately notifies its
 * [CoreMemoryCache.ResourceRemovedListener] whenever a non-null resource is passed to [put].
 */
public class NoOpCoreMemoryCache : CoreMemoryCache {
    @Volatile private var listener: CoreMemoryCache.ResourceRemovedListener? = null

    override val currentSize: Long = 0L

    override val maxSize: Long = 0L

    override fun setSizeMultiplier(multiplier: Float) {
        // Do nothing.
    }

    override fun remove(key: CoreKey): CoreResource<*>? = null

    override fun put(key: CoreKey, resource: CoreResource<*>?): CoreResource<*>? {
        if (resource != null) {
            listener?.onResourceRemoved(resource)
        }
        return null
    }

    override fun setResourceRemovedListener(listener: CoreMemoryCache.ResourceRemovedListener?) {
        this.listener = listener
    }

    override fun clearMemory() {
        // Do nothing.
    }

    override fun trimMemory(pressure: MemoryPressure) {
        // Do nothing.
    }
}
