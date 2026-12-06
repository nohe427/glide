package com.bumptech.glide.core.util

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING", "TooManyFunctions")
public actual open class CoreLruCache<T : Any, Y : Any> actual constructor(size: Long) {
    private val store = CoreLruCacheStore<T, Y>(size)

    public actual val maxSize: Long
        get() = synchronized(this) { store.maxSize }

    public actual val currentSize: Long
        get() = synchronized(this) { store.currentSize }

    public actual fun setSizeMultiplier(multiplier: Float) {
        synchronized(this) {
            if (store.setSizeMultiplier(multiplier)) {
                trimToSize(store.maxSize)
            }
        }
    }

    protected actual open fun getSize(item: Y?): Int = 1

    protected actual fun getCount(): Int = synchronized(this) { store.count }

    protected actual open fun onItemEvicted(key: T, item: Y?) {
        // Optional override.
    }

    public actual fun contains(key: T): Boolean = synchronized(this) { store.contains(key) }

    public actual fun get(key: T): Y? = synchronized(this) { store.get(key) }

    public actual fun put(key: T, item: Y?): Y? =
        synchronized(this) {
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

    public actual fun remove(key: T): Y? = synchronized(this) { store.remove(key) }

    public actual fun clearMemory() {
        trimToSize(0L)
    }

    protected actual open fun trimToSize(size: Long) {
        synchronized(this) {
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
