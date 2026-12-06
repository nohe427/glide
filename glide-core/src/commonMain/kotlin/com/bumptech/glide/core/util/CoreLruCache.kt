package com.bumptech.glide.core.util

/**
 * General-purpose size-limited LRU cache backed by an intrusive doubly-linked list and a [HashMap].
 *
 * All core operations (`get`, `put`, `remove`, `trimToSize`) execute in `O(1)` time per touched
 * element without relying on JVM-only `LinkedHashMap(accessOrder = true)`. Re-entrant calls from
 * [onItemEvicted] into this cache are safe and do not deadlock.
 *
 * On JVM and Android synchronization uses intrinsic monitor locking (`synchronized(this)`), on
 * Apple platforms it uses a re-entrant lock, and on single-threaded WasmJs it executes lock-free.
 *
 * @param T The non-null key type.
 * @param Y The non-null value type.
 * @param size Initial maximum size of the cache in the same units returned by [getSize].
 */
@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING", "TooManyFunctions")
public expect open class CoreLruCache<T : Any, Y : Any>(size: Long) {
    /** Returns the current maximum size of the cache. */
    public val maxSize: Long

    /** Returns the sum of sizes of all items currently stored in the cache. */
    public val currentSize: Long

    /**
     * Applies [multiplier] to the initial maximum size passed to the constructor and evicts entries
     * if the cache now exceeds the updated maximum size.
     */
    public fun setSizeMultiplier(multiplier: Float)

    /**
     * Returns the size of [item], defaulting to `1`. Subclasses can override this to report sizes
     * in bytes or another unit matching the constructor `size`.
     */
    protected open fun getSize(item: Y?): Int

    /** Returns the number of entries stored in the cache. */
    protected fun getCount(): Int

    /** Callback invoked whenever an entry is evicted or replaced in the cache. */
    protected open fun onItemEvicted(key: T, item: Y?)

    /** Returns `true` if there is an entry for [key] in the cache. */
    public fun contains(key: T): Boolean

    /** Returns the value for [key] and marks it as most recently used, or `null` if not present. */
    public fun get(key: T): Y?

    /**
     * Adds [item] under [key] and returns any previous value associated with [key].
     *
     * If `getSize(item) >= maxSize`, the item is not inserted and [onItemEvicted] is invoked
     * synchronously with [key] and [item].
     */
    public fun put(key: T, item: Y?): Y?

    /** Removes the entry for [key] without invoking [onItemEvicted] and returns its value. */
    public fun remove(key: T): Y?

    /** Evicts all items from the cache. */
    public fun clearMemory()

    /** Removes least-recently-used entries until [currentSize] is less than or equal to [size]. */
    protected open fun trimToSize(size: Long)
}
