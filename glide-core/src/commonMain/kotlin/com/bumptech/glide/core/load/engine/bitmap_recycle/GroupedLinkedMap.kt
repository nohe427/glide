@file:Suppress("PackageNaming")

package com.bumptech.glide.core.load.engine.bitmap_recycle

internal interface Poolable {
    fun offer()
}

internal abstract class BaseKeyPool<T : Poolable> {
    private val keyPool = ArrayDeque<T>(MAX_SIZE)

    fun get(): T = keyPool.removeFirstOrNull() ?: create()

    fun offer(key: T) {
        if (keyPool.size < MAX_SIZE) {
            keyPool.addLast(key)
        }
    }

    protected abstract fun create(): T

    private companion object {
        private const val MAX_SIZE = 20
    }
}

/**
 * Access-ordered grouped linked map matching Glide's `GroupedLinkedMap` semantics.
 *
 * Groups pooled values by key so eviction targets the least-recently-used key group rather than
 * individual instances.
 */
internal class GroupedLinkedMap<K : Poolable, V : Any> {
    private val head = LinkedEntry<K, V>(key = null)
    private val keyToEntry = HashMap<K, LinkedEntry<K, V>>()

    internal val entryCount: Int
        get() = keyToEntry.size

    fun put(key: K, value: V) {
        var entry = keyToEntry[key]
        if (entry == null) {
            entry = LinkedEntry(key)
            makeTail(entry)
            keyToEntry[key] = entry
        } else {
            key.offer()
        }
        entry.add(value)
    }

    fun get(key: K): V? {
        val entry = keyToEntry[key]
        key.offer()
        if (entry == null) {
            return null
        }
        val removed = entry.removeLast()
        if (entry.isEmpty()) {
            unlinkAndOffer(entry)
        } else {
            makeHead(entry)
        }
        return removed
    }

    fun removeLast(): V? {
        var last = head.prev
        while (last !== head) {
            val removed = last.removeLast()
            if (removed != null) {
                if (last.isEmpty()) {
                    unlinkAndOffer(last)
                }
                return removed
            }
            val prev = last.prev
            unlinkAndOffer(last)
            last = prev
        }
        return null
    }

    private fun unlinkAndOffer(entry: LinkedEntry<K, V>) {
        removeEntry(entry)
        val entryKey = entry.key
        if (entryKey != null) {
            keyToEntry.remove(entryKey)
            entryKey.offer()
        }
    }

    private fun makeHead(entry: LinkedEntry<K, V>) {
        removeEntry(entry)
        entry.prev = head
        entry.next = head.next
        updateEntry(entry)
    }

    private fun makeTail(entry: LinkedEntry<K, V>) {
        removeEntry(entry)
        entry.prev = head.prev
        entry.next = head
        updateEntry(entry)
    }

    private fun updateEntry(entry: LinkedEntry<K, V>) {
        entry.next.prev = entry
        entry.prev.next = entry
    }

    private fun removeEntry(entry: LinkedEntry<K, V>) {
        entry.prev.next = entry.next
        entry.next.prev = entry.prev
    }

    private class LinkedEntry<K, V>(val key: K?) {
        private var values: MutableList<V>? = null
        var next: LinkedEntry<K, V> = this
        var prev: LinkedEntry<K, V> = this

        fun isEmpty(): Boolean = values.isNullOrEmpty()

        fun removeLast(): V? {
            val list = values
            return if (list != null && list.isNotEmpty()) {
                list.removeAt(list.size - 1)
            } else {
                null
            }
        }

        fun add(value: V) {
            val list = values ?: ArrayList<V>().also { values = it }
            list.add(value)
        }
    }
}
