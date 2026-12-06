package com.bumptech.glide.core.util

import kotlin.math.roundToLong

private const val INITIAL_TABLE_CAPACITY = 16
private const val MAX_TABLE_CAPACITY = 1 shl 30
private const val HASH_SPREAD_SHIFT = 16

/**
 * Unsynchronized intrusive hash-table + doubly-linked-list LRU core shared across platform-specific
 * [CoreLruCache] actual implementations.
 *
 * Each entry is stored in a single [Node] that participates in both the hash bucket chain
 * ([Node.bucketNext]) and the MRU/LRU doubly-linked list ([Node.prev]/[Node.next]), eliminating
 * `HashMap.Node` wrapper allocations and extra pointer indirections on every lookup and eviction.
 *
 * Callers must hold the enclosing cache's re-entrant synchronization primitive for all accesses.
 */
@Suppress("TooManyFunctions")
internal class CoreLruCacheStore<T : Any, Y : Any>(size: Long) {
    private var table: Array<Node<T, Y>?> = arrayOfNulls(INITIAL_TABLE_CAPACITY)
    private var threshold: Int = computeThreshold(INITIAL_TABLE_CAPACITY)
    private val head = Node<T, Y>(key = null, value = null, size = 0, hash = 0)
    private val tail = Node<T, Y>(key = null, value = null, size = 0, hash = 0)
    private var recycledNode: Node<T, Y>? = null
    private val initialMaxSize: Long = size
    private var lastEvictedKey: T? = null
    private var lastEvictedValue: Y? = null

    var count: Int = 0
        private set

    var maxSize: Long = size
        private set

    var currentSize: Long = 0L
        private set

    init {
        head.next = tail
        tail.prev = head
    }

    fun setSizeMultiplier(multiplier: Float): Boolean {
        require(multiplier >= 0f) { "Multiplier must be >= 0" }
        maxSize = (initialMaxSize * multiplier).roundToLong()
        return currentSize > maxSize
    }

    fun contains(key: T): Boolean = findNode(key, spreadHash(key)) != null

    fun get(key: T): Y? {
        val node = findNode(key, spreadHash(key)) ?: return null
        moveToHead(node)
        return node.value
    }

    fun putEntry(key: T, item: Y?, newEntrySize: Int): Y? {
        val hash = spreadHash(key)
        val bucketIndex = hash and (table.size - 1)
        var existing = table[bucketIndex]
        while (existing != null) {
            if (existing.hash == hash) {
                val existingKey = existing.key
                if (existingKey === key || existingKey == key) {
                    val oldValue = existing.value
                    val oldSize = existing.size
                    existing.value = item
                    existing.size = newEntrySize
                    moveToHead(existing)
                    currentSize += newEntrySize - oldSize
                    return oldValue
                }
            }
            existing = existing.bucketNext
        }

        val node = obtainNode(key, item, newEntrySize, hash)
        node.bucketNext = table[bucketIndex]
        table[bucketIndex] = node
        count++
        insertAfterHead(node)
        currentSize += newEntrySize
        if (count > threshold) {
            resize()
        }
        return null
    }

    fun needsEviction(): Boolean = currentSize > maxSize

    fun remove(key: T): Y? {
        val hash = spreadHash(key)
        val bucketIndex = hash and (table.size - 1)
        var prevBucket: Node<T, Y>? = null
        var node = table[bucketIndex]
        while (node != null) {
            if (node.hash == hash) {
                val nodeKey = node.key
                if (nodeKey === key || nodeKey == key) {
                    if (prevBucket == null) {
                        table[bucketIndex] = node.bucketNext
                    } else {
                        prevBucket.bucketNext = node.bucketNext
                    }
                    node.bucketNext = null
                    count--
                    val value = node.value
                    unlinkLru(node)
                    currentSize -= node.size
                    recycleNode(node)
                    return value
                }
            }
            prevBucket = node
            node = node.bucketNext
        }
        return null
    }

    fun evictOneIfExceeds(size: Long): Boolean {
        val lru = tail.prev
        if (currentSize <= size || lru == null || lru === head) {
            return false
        }
        val lruKey = lru.key
        val lruValue = lru.value
        val lruSize = lru.size
        unlinkFromBucket(lru)
        val prevNode = lru.prev
        prevNode?.next = tail
        tail.prev = prevNode
        lru.prev = null
        lru.next = null
        recycleNode(lru)
        if (lruKey != null) {
            currentSize -= lruSize
            lastEvictedKey = lruKey
            lastEvictedValue = lruValue
        } else {
            lastEvictedKey = null
            lastEvictedValue = null
        }
        return true
    }

    fun takeEvictedKey(): T? {
        val key = lastEvictedKey
        lastEvictedKey = null
        return key
    }

    fun takeEvictedValue(): Y? {
        val value = lastEvictedValue
        lastEvictedValue = null
        return value
    }

    private fun findNode(key: T, hash: Int): Node<T, Y>? {
        var node = table[hash and (table.size - 1)]
        while (node != null) {
            if (node.hash == hash) {
                val nodeKey = node.key
                if (nodeKey === key || nodeKey == key) {
                    return node
                }
            }
            node = node.bucketNext
        }
        return null
    }

    private fun obtainNode(key: T, value: Y?, size: Int, hash: Int): Node<T, Y> {
        val recycled = recycledNode
        if (recycled != null) {
            recycledNode = null
            recycled.key = key
            recycled.value = value
            recycled.size = size
            recycled.hash = hash
            return recycled
        }
        return Node(key, value, size, hash)
    }

    private fun unlinkFromBucket(target: Node<T, Y>) {
        val bucketIndex = target.hash and (table.size - 1)
        var prev: Node<T, Y>? = null
        var cur = table[bucketIndex]
        while (cur != null) {
            if (cur === target) {
                if (prev == null) {
                    table[bucketIndex] = cur.bucketNext
                } else {
                    prev.bucketNext = cur.bucketNext
                }
                cur.bucketNext = null
                count--
                return
            }
            prev = cur
            cur = cur.bucketNext
        }
    }

    private fun resize() {
        val oldTable = table
        val oldCap = oldTable.size
        if (oldCap >= MAX_TABLE_CAPACITY) {
            threshold = Int.MAX_VALUE
            return
        }
        val newCap = oldCap shl 1
        val newMask = newCap - 1
        val newTable = arrayOfNulls<Node<T, Y>?>(newCap)
        var node = head.next
        while (node != null && node !== tail) {
            val bucketIndex = node.hash and newMask
            node.bucketNext = newTable[bucketIndex]
            newTable[bucketIndex] = node
            node = node.next
        }
        table = newTable
        threshold = computeThreshold(newCap)
    }

    private fun recycleNode(node: Node<T, Y>) {
        node.key = null
        node.value = null
        node.size = 0
        node.hash = 0
        node.bucketNext = null
        recycledNode = node
    }

    private fun insertAfterHead(node: Node<T, Y>) {
        val first = head.next
        node.prev = head
        node.next = first
        head.next = node
        first?.prev = node
    }

    private fun unlinkLru(node: Node<T, Y>) {
        val prevNode = node.prev
        val nextNode = node.next
        prevNode?.next = nextNode
        nextNode?.prev = prevNode
        node.prev = null
        node.next = null
    }

    private fun moveToHead(node: Node<T, Y>) {
        val first = head.next
        if (first === node) return
        val prevNode = node.prev
        val nextNode = node.next
        prevNode?.next = nextNode
        nextNode?.prev = prevNode
        node.prev = head
        node.next = first
        head.next = node
        first?.prev = node
    }

    private fun spreadHash(key: T): Int {
        val h = key.hashCode()
        return h xor (h ushr HASH_SPREAD_SHIFT)
    }

    private fun computeThreshold(capacity: Int): Int = capacity - (capacity ushr 2)

    private class Node<T, Y>(var key: T?, var value: Y?, var size: Int, var hash: Int) {
        var prev: Node<T, Y>? = null
        var next: Node<T, Y>? = null
        var bucketNext: Node<T, Y>? = null
    }
}
