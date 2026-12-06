@file:Suppress("PackageNaming")

package com.bumptech.glide.core.load.engine.bitmap_recycle

/**
 * Primitive sorted multiset of `Int` keys backed by sorted parallel [IntArray]s and binary search.
 *
 * Replaces `java.util.TreeMap<Integer, Integer>` with zero boxing on `ceilingKeyOrMinusOne`,
 * `increment`, and `decrement`.
 */
public class IntSortedMultiset {
    private var keys: IntArray = IntArray(INITIAL_CAPACITY)
    private var counts: IntArray = IntArray(INITIAL_CAPACITY)
    private var _distinctCount: Int = 0

    /** Number of distinct keys currently stored with a positive count. */
    public val distinctCount: Int
        get() = _distinctCount

    /** Returns `true` if no keys are stored. */
    public fun isEmpty(): Boolean = _distinctCount == 0

    /** Increments the multiplicity of [key] by `1`, inserting it if absent. */
    public fun increment(key: Int) {
        val index = binarySearch(keys, _distinctCount, key)
        if (index >= 0) {
            counts[index]++
        } else {
            val insertIndex = index.inv()
            ensureCapacity(_distinctCount + 1)
            if (insertIndex < _distinctCount) {
                keys.copyInto(
                    keys,
                    destinationOffset = insertIndex + 1,
                    startIndex = insertIndex,
                    endIndex = _distinctCount,
                )
                counts.copyInto(
                    counts,
                    destinationOffset = insertIndex + 1,
                    startIndex = insertIndex,
                    endIndex = _distinctCount,
                )
            }
            keys[insertIndex] = key
            counts[insertIndex] = 1
            _distinctCount++
        }
    }

    /**
     * Decrements the multiplicity of [key] by `1`, removing [key] if its count reaches zero.
     *
     * @throws IllegalStateException if [key] is not present.
     */
    public fun decrement(key: Int) {
        val index = binarySearch(keys, _distinctCount, key)
        if (index < 0) {
            throw IllegalStateException("Tried to decrement empty size: $key")
        }
        val current = counts[index]
        if (current == 1) {
            val newSize = _distinctCount - 1
            if (index < newSize) {
                keys.copyInto(
                    keys,
                    destinationOffset = index,
                    startIndex = index + 1,
                    endIndex = _distinctCount,
                )
                counts.copyInto(
                    counts,
                    destinationOffset = index,
                    startIndex = index + 1,
                    endIndex = _distinctCount,
                )
            }
            _distinctCount = newSize
        } else {
            counts[index] = current - 1
        }
    }

    /** Returns the multiplicity of [key], or `0` if absent. */
    public fun countOf(key: Int): Int {
        val index = binarySearch(keys, _distinctCount, key)
        return if (index >= 0) counts[index] else 0
    }

    /**
     * Returns the smallest key greater than or equal to [key], or [NOT_FOUND] (`-1`) if no such key
     * exists. Performs zero boxing.
     */
    public fun ceilingKeyOrMinusOne(key: Int): Int {
        val index = binarySearch(keys, _distinctCount, key)
        return if (index >= 0) {
            keys[index]
        } else {
            val insertionPoint = index.inv()
            if (insertionPoint < _distinctCount) keys[insertionPoint] else NOT_FOUND
        }
    }

    /** Returns the smallest key greater than or equal to [key], or `null` if no such key exists. */
    public fun ceilingKey(key: Int): Int? {
        val found = ceilingKeyOrMinusOne(key)
        return if (found == NOT_FOUND) null else found
    }

    /** Removes all entries from this multiset. */
    public fun clear() {
        _distinctCount = 0
    }

    private fun ensureCapacity(minimumCapacity: Int) {
        if (keys.size >= minimumCapacity) return
        val newCapacity = maxOf(minimumCapacity, keys.size shl 1)
        keys = keys.copyOf(newCapacity)
        counts = counts.copyOf(newCapacity)
    }

    public companion object {
        /** Primitive sentinel returned by [ceilingKeyOrMinusOne] when no ceiling key exists. */
        public const val NOT_FOUND: Int = -1

        private const val INITIAL_CAPACITY = 8

        private fun binarySearch(array: IntArray, size: Int, value: Int): Int {
            var lo = 0
            var hi = size - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val midVal = array[mid]
                when {
                    midVal < value -> lo = mid + 1
                    midVal > value -> hi = mid - 1
                    else -> return mid
                }
            }
            return lo.inv()
        }
    }
}
