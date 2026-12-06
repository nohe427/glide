package com.bumptech.glide.core.util

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING", "TooManyFunctions")
public actual open class CoreLruCache<T : Any, Y : Any> actual constructor(size: Long) {
    private val lock = ReentrantLock()
    private val store = CoreLruCacheStore<T, Y>(size)

    public actual val maxSize: Long
        get() = lock.withLock { store.maxSize }

    public actual val currentSize: Long
        get() = lock.withLock { store.currentSize }

    public actual fun setSizeMultiplier(multiplier: Float) {
        lock.withLock {
            if (store.setSizeMultiplier(multiplier)) {
                trimToSize(store.maxSize)
            }
        }
    }

    protected actual open fun getSize(item: Y?): Int = 1

    protected actual fun getCount(): Int = lock.withLock { store.count }

    protected actual open fun onItemEvicted(key: T, item: Y?) {
        // Optional override.
    }

    public actual fun contains(key: T): Boolean = lock.withLock { store.contains(key) }

    public actual fun get(key: T): Y? = lock.withLock { store.get(key) }

    public actual fun put(key: T, item: Y?): Y? =
        lock.withLock {
            val itemSize = getSize(item)
            if (itemSize >= store.maxSize) {
                onItemEvicted(key, item)
                return null
            }

            val newEntrySize = if (item != null) itemSize else 0
            val oldValue = store.putEntry(key, item, newEntrySize)
            if (oldValue != null && oldValue != item) {
                onItemEvicted(key, oldValue)
            }
            if (store.needsEviction()) {
                trimToSize(store.maxSize)
            }
            oldValue
        }

    public actual fun remove(key: T): Y? = lock.withLock { store.remove(key) }

    public actual fun clearMemory() {
        trimToSize(0L)
    }

    protected actual open fun trimToSize(size: Long) {
        lock.withLock {
            while (store.evictOneIfExceeds(size)) {
                val evictedKey = store.takeEvictedKey()
                val evictedValue = store.takeEvictedValue()
                if (evictedKey != null) {
                    onItemEvicted(evictedKey, evictedValue)
                }
            }
        }
    }
}
