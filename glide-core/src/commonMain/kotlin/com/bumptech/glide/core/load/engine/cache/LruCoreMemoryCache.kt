package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.MemoryPressure
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.util.CoreLruCache
import kotlin.concurrent.Volatile

/**
 * An LRU in-memory cache for [CoreResource] instances backed by [CoreLruCache].
 *
 * @param size Initial maximum size in bytes that this memory cache may retain.
 */
@Suppress("DIFFERENT_NAMES_FOR_THE_SAME_PARAMETER_IN_SUPERTYPES")
public open class LruCoreMemoryCache(size: Long) :
    CoreLruCache<CoreKey, CoreResource<*>>(size), CoreMemoryCache {

    @Volatile private var listener: CoreMemoryCache.ResourceRemovedListener? = null

    override fun setResourceRemovedListener(listener: CoreMemoryCache.ResourceRemovedListener?) {
        this.listener = listener
    }

    override fun onItemEvicted(key: CoreKey, item: CoreResource<*>?) {
        val currentListener = listener
        if (currentListener != null && item != null) {
            currentListener.onResourceRemoved(item)
        }
    }

    override fun getSize(item: CoreResource<*>?): Int = item?.size ?: super.getSize(null)

    override fun trimMemory(pressure: MemoryPressure) {
        when (pressure) {
            MemoryPressure.BACKGROUND -> clearMemory()
            MemoryPressure.UI_HIDDEN,
            MemoryPressure.RUNNING_CRITICAL -> trimToSize(maxSize / 2)
        }
    }
}
