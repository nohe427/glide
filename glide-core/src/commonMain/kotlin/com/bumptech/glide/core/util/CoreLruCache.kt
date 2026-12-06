package com.bumptech.glide.core.util

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import kotlin.math.roundToLong

/**
 * General-purpose size-limited LRU cache backed by an intrusive doubly-linked list and a [HashMap],
 * synchronized with a re-entrant [ReentrantLock].
 *
 * All core operations (`get`, `put`, `remove`, `trimToSize`) execute in `O(1)` time per touched
 * element without relying on JVM-only `LinkedHashMap(accessOrder = true)`. Re-entrant calls from
 * [onItemEvicted] into this cache are safe and do not deadlock.
 *
 * @param T The non-null key type.
 * @param Y The non-null value type.
 * @param size Initial maximum size of the cache in the same units returned by [getSize].
 */
@Suppress("TooManyFunctions")
public open class CoreLruCache<T : Any, Y : Any>(size: Long) {
    private val lock = ReentrantLock()
    private val cache = HashMap<T, Node<T, Y>>()
    private val head = Node<T, Y>(key = null, value = null, size = 0)
    private val tail = Node<T, Y>(key = null, value = null, size = 0)
    private val initialMaxSize: Long = size
    private var maxSizeValue: Long = size
    private var currentSizeValue: Long = 0L

    init {
        head.next = tail
        tail.prev = head
    }

    /** Returns the current maximum size of the cache. */
    public val maxSize: Long
        get() = lock.withLock { maxSizeValue }

    /** Returns the sum of sizes of all items currently stored in the cache. */
    public val currentSize: Long
        get() = lock.withLock { currentSizeValue }

    /**
     * Applies [multiplier] to the initial maximum size passed to the constructor and evicts entries
     * if the cache now exceeds the updated maximum size.
     */
    public fun setSizeMultiplier(multiplier: Float) {
        lock.withLock {
            require(multiplier >= 0f) { "Multiplier must be >= 0" }
            maxSizeValue = (initialMaxSize * multiplier).roundToLong()
            evict()
        }
    }

    /**
     * Returns the size of [item], defaulting to `1`. Subclasses can override this to report sizes
     * in bytes or another unit matching the constructor `size`.
     */
    protected open fun getSize(item: Y?): Int = 1

    /** Returns the number of entries stored in the cache. */
    protected fun getCount(): Int = lock.withLock { cache.size }

    /** Callback invoked whenever an entry is evicted or replaced in the cache. */
    protected open fun onItemEvicted(key: T, item: Y?) {
        // Optional override.
    }

    /** Returns `true` if there is an entry for [key] in the cache. */
    public fun contains(key: T): Boolean = lock.withLock { cache.containsKey(key) }

    /** Returns the value for [key] and marks it as most recently used, or `null` if not present. */
    public fun get(key: T): Y? =
        lock.withLock {
            val node = cache[key]
            if (node == null) {
                null
            } else {
                moveToHead(node)
                node.value
            }
        }

    /**
     * Adds [item] under [key] and returns any previous value associated with [key].
     *
     * If `getSize(item) >= maxSize`, the item is not inserted and [onItemEvicted] is invoked
     * synchronously with [key] and [item].
     */
    public fun put(key: T, item: Y?): Y? =
        lock.withLock {
            val itemSize = getSize(item)
            if (itemSize >= maxSizeValue) {
                onItemEvicted(key, item)
                return null
            }

            val newEntrySize = if (item != null) itemSize else 0
            val existing = cache[key]
            val oldValue: Y?
            if (existing != null) {
                oldValue = existing.value
                val oldSize = existing.size
                existing.value = item
                existing.size = newEntrySize
                moveToHead(existing)
                currentSizeValue += newEntrySize - oldSize
                if (oldValue != null && oldValue != item) {
                    onItemEvicted(key, oldValue)
                }
            } else {
                oldValue = null
                val node = Node(key, item, newEntrySize)
                cache[key] = node
                insertAfterHead(node)
                currentSizeValue += newEntrySize
            }
            evict()
            oldValue
        }

    /** Removes the entry for [key] without invoking [onItemEvicted] and returns its value. */
    public fun remove(key: T): Y? =
        lock.withLock {
            val node = cache.remove(key)
            if (node == null) {
                null
            } else {
                unlink(node)
                currentSizeValue -= node.size
                node.value
            }
        }

    /** Evicts all items from the cache. */
    public fun clearMemory() {
        trimToSize(0L)
    }

    /** Removes least-recently-used entries until [currentSize] is less than or equal to [size]. */
    protected open fun trimToSize(size: Long) {
        lock.withLock {
            var lru = tail.prev
            while (currentSizeValue > size && lru != null && lru !== head) {
                val lruKey = lru.key
                unlink(lru)
                if (lruKey != null) {
                    cache.remove(lruKey)
                    currentSizeValue -= lru.size
                    onItemEvicted(lruKey, lru.value)
                }
                lru = tail.prev
            }
        }
    }

    private fun evict() {
        trimToSize(maxSizeValue)
    }

    private fun insertAfterHead(node: Node<T, Y>) {
        val first = head.next
        node.prev = head
        node.next = first
        head.next = node
        first?.prev = node
    }

    private fun unlink(node: Node<T, Y>) {
        val prevNode = node.prev
        val nextNode = node.next
        prevNode?.next = nextNode
        nextNode?.prev = prevNode
        node.prev = null
        node.next = null
    }

    private fun moveToHead(node: Node<T, Y>) {
        if (head.next === node) return
        unlink(node)
        insertAfterHead(node)
    }

    private class Node<T, Y>(val key: T?, var value: Y?, var size: Int) {
        var prev: Node<T, Y>? = null
        var next: Node<T, Y>? = null
    }
}
