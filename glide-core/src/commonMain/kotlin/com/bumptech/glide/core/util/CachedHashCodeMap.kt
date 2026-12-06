package com.bumptech.glide.core.util

/**
 * Pure-Kotlin hash-ordered array map that caches its [hashCode] and invalidates the cached value on
 * every mutating operation.
 *
 * Entries are stored in ascending `key.hashCode()` order (matching `androidx.collection.ArrayMap`),
 * ensuring deterministic iteration order independent of insertion order.
 */
@Suppress("TooManyFunctions")
public class CachedHashCodeMap<K, V> : MutableMap<K, V> {
    private var hashes: IntArray = EMPTY_INTS
    private var array: Array<Any?> = EMPTY_OBJECTS
    private var _size: Int = 0
    private var cachedHashCode: Int = 0

    override val size: Int
        get() = _size

    override fun isEmpty(): Boolean = _size == 0

    override fun containsKey(key: K): Boolean = indexOfKey(key) >= 0

    override fun containsValue(value: V): Boolean {
        for (i in 0 until _size) {
            if (array[(i shl 1) + 1] == value) {
                return true
            }
        }
        return false
    }

    @Suppress("UNCHECKED_CAST")
    override fun get(key: K): V? {
        val index = indexOfKey(key)
        return if (index >= 0) array[(index shl 1) + 1] as V else null
    }

    /** Returns the key at [index] in ascending hash order. */
    @Suppress("UNCHECKED_CAST")
    public fun keyAt(index: Int): K {
        checkIndex(index)
        return array[index shl 1] as K
    }

    /** Returns the value at [index] in ascending hash order. */
    @Suppress("UNCHECKED_CAST")
    public fun valueAt(index: Int): V {
        checkIndex(index)
        return array[(index shl 1) + 1] as V
    }

    /** Replaces the value at [index] and returns the previous value. */
    @Suppress("UNCHECKED_CAST")
    public fun setValueAt(index: Int, value: V): V {
        checkIndex(index)
        cachedHashCode = 0
        val valueIndex = (index shl 1) + 1
        val old = array[valueIndex] as V
        array[valueIndex] = value
        return old
    }

    /** Removes the entry at [index] and returns its previous value. */
    @Suppress("UNCHECKED_CAST")
    public fun removeAt(index: Int): V {
        checkIndex(index)
        cachedHashCode = 0
        val old = array[(index shl 1) + 1] as V
        val newSize = _size - 1
        if (index < newSize) {
            hashes.copyInto(
                hashes,
                destinationOffset = index,
                startIndex = index + 1,
                endIndex = _size,
            )
            array.copyInto(
                array,
                destinationOffset = index shl 1,
                startIndex = (index + 1) shl 1,
                endIndex = _size shl 1,
            )
        }
        array[newSize shl 1] = null
        array[(newSize shl 1) + 1] = null
        _size = newSize
        return old
    }

    @Suppress("UNCHECKED_CAST")
    override fun put(key: K, value: V): V? {
        cachedHashCode = 0
        val hash = key?.hashCode() ?: 0
        val index = indexOf(key, hash)
        if (index >= 0) {
            val valueIndex = (index shl 1) + 1
            val old = array[valueIndex] as V
            array[valueIndex] = value
            return old
        }

        val insertIndex = index.inv()
        ensureCapacity(_size + 1)
        if (insertIndex < _size) {
            hashes.copyInto(
                hashes,
                destinationOffset = insertIndex + 1,
                startIndex = insertIndex,
                endIndex = _size,
            )
            array.copyInto(
                array,
                destinationOffset = (insertIndex + 1) shl 1,
                startIndex = insertIndex shl 1,
                endIndex = _size shl 1,
            )
        }
        hashes[insertIndex] = hash
        array[insertIndex shl 1] = key
        array[(insertIndex shl 1) + 1] = value
        _size++
        return null
    }

    override fun putAll(from: Map<out K, V>) {
        cachedHashCode = 0
        ensureCapacity(_size + from.size)
        if (from is CachedHashCodeMap<out K, V>) {
            for (i in 0 until from.size) {
                put(from.keyAt(i), from.valueAt(i))
            }
        } else {
            for ((k, v) in from) {
                put(k, v)
            }
        }
    }

    override fun remove(key: K): V? {
        val index = indexOfKey(key)
        return if (index >= 0) removeAt(index) else null
    }

    override fun clear() {
        cachedHashCode = 0
        if (_size > 0) {
            array.fill(null, 0, _size shl 1)
            _size = 0
        }
    }

    override val entries: MutableSet<MutableMap.MutableEntry<K, V>>
        get() = EntrySet()

    override val keys: MutableSet<K>
        get() = KeySet()

    override val values: MutableCollection<V>
        get() = ValueCollection()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Map<*, *>) return false
        if (_size != other.size) return false
        for (i in 0 until _size) {
            val key = array[i shl 1]
            val value = array[(i shl 1) + 1]
            val otherValue = other[key]
            if (value == null) {
                if (otherValue != null || !other.containsKey(key)) return false
            } else if (value != otherValue) {
                return false
            }
        }
        return true
    }

    override fun hashCode(): Int {
        if (cachedHashCode == 0) {
            var result = 0
            for (i in 0 until _size) {
                val key = array[i shl 1]
                val value = array[(i shl 1) + 1]
                result += (key?.hashCode() ?: 0) xor (value?.hashCode() ?: 0)
            }
            cachedHashCode = result
        }
        return cachedHashCode
    }

    override fun toString(): String {
        if (_size == 0) return "{}"
        val sb = StringBuilder(_size * ESTIMATED_ENTRY_CHARS)
        sb.append('{')
        for (i in 0 until _size) {
            if (i > 0) sb.append(", ")
            val key = array[i shl 1]
            sb.append(if (key === this) "(this Map)" else key)
            sb.append('=')
            val value = array[(i shl 1) + 1]
            sb.append(if (value === this) "(this Map)" else value)
        }
        sb.append('}')
        return sb.toString()
    }

    private fun indexOfKey(key: Any?): Int = indexOf(key, key?.hashCode() ?: 0)

    private fun indexOf(key: Any?, hash: Int): Int {
        if (_size == 0) return NOT_FOUND
        val index = binarySearch(hashes, _size, hash)
        return if (index < 0 || key == array[index shl 1]) {
            index
        } else {
            findInHashBucket(key, hash, index)
        }
    }

    private fun findInHashBucket(key: Any?, hash: Int, initialIndex: Int): Int {
        var found = NOT_FOUND
        var end = initialIndex + 1
        while (end < _size && hashes[end] == hash && found == NOT_FOUND) {
            if (key == array[end shl 1]) {
                found = end
            } else {
                end++
            }
        }
        var i = initialIndex - 1
        while (i >= 0 && hashes[i] == hash && found == NOT_FOUND) {
            if (key == array[i shl 1]) {
                found = i
            } else {
                i--
            }
        }
        return if (found != NOT_FOUND) found else end.inv()
    }

    private fun ensureCapacity(minimumCapacity: Int) {
        if (hashes.size >= minimumCapacity) return
        val grown =
            when {
                _size >= GROWTH_THRESHOLD -> _size + (_size shr 1)
                _size >= BASE_CAPACITY -> GROWTH_THRESHOLD
                else -> BASE_CAPACITY
            }
        val newCapacity = maxOf(minimumCapacity, grown)
        hashes = hashes.copyOf(newCapacity)
        array = array.copyOf(newCapacity shl 1)
    }

    private fun checkIndex(index: Int) {
        if (index !in 0 until _size) {
            throw IndexOutOfBoundsException("Index $index out of bounds for size $_size")
        }
    }

    private inner class MapEntry(private var index: Int) : MutableMap.MutableEntry<K, V> {
        override val key: K
            get() = keyAt(index)

        override val value: V
            get() = valueAt(index)

        override fun setValue(newValue: V): V = setValueAt(index, newValue)

        override fun equals(other: Any?): Boolean =
            other is Map.Entry<*, *> && key == other.key && value == other.value

        override fun hashCode(): Int = (key?.hashCode() ?: 0) xor (value?.hashCode() ?: 0)

        override fun toString(): String = "$key=$value"
    }

    private abstract inner class IndexIterator<E> : MutableIterator<E> {
        protected var cursor: Int = 0
        protected var lastReturned: Int = NOT_FOUND

        override fun hasNext(): Boolean = cursor < _size

        override fun remove() {
            check(lastReturned >= 0) { "next() must be called before remove()" }
            removeAt(lastReturned)
            cursor = lastReturned
            lastReturned = NOT_FOUND
        }
    }

    private inner class EntrySet : AbstractMutableSet<MutableMap.MutableEntry<K, V>>() {
        override val size: Int
            get() = _size

        override fun add(element: MutableMap.MutableEntry<K, V>): Boolean =
            throw UnsupportedOperationException()

        override fun clear() {
            this@CachedHashCodeMap.clear()
        }

        override fun contains(element: MutableMap.MutableEntry<K, V>): Boolean {
            val idx = indexOfKey(element.key)
            return idx >= 0 && valueAt(idx) == element.value
        }

        override fun remove(element: MutableMap.MutableEntry<K, V>): Boolean {
            val idx = indexOfKey(element.key)
            if (idx >= 0 && valueAt(idx) == element.value) {
                removeAt(idx)
                return true
            }
            return false
        }

        override fun iterator(): MutableIterator<MutableMap.MutableEntry<K, V>> =
            object : IndexIterator<MutableMap.MutableEntry<K, V>>() {
                override fun next(): MutableMap.MutableEntry<K, V> {
                    if (!hasNext()) throw NoSuchElementException()
                    lastReturned = cursor++
                    return MapEntry(lastReturned)
                }
            }
    }

    private inner class KeySet : AbstractMutableSet<K>() {
        override val size: Int
            get() = _size

        override fun add(element: K): Boolean = throw UnsupportedOperationException()

        override fun clear() {
            this@CachedHashCodeMap.clear()
        }

        override fun contains(element: K): Boolean = containsKey(element)

        override fun remove(element: K): Boolean {
            val idx = indexOfKey(element)
            if (idx >= 0) {
                removeAt(idx)
                return true
            }
            return false
        }

        override fun iterator(): MutableIterator<K> =
            object : IndexIterator<K>() {
                override fun next(): K {
                    if (!hasNext()) throw NoSuchElementException()
                    lastReturned = cursor++
                    return keyAt(lastReturned)
                }
            }
    }

    private inner class ValueCollection : AbstractMutableCollection<V>() {
        override val size: Int
            get() = _size

        override fun add(element: V): Boolean = throw UnsupportedOperationException()

        override fun clear() {
            this@CachedHashCodeMap.clear()
        }

        override fun contains(element: V): Boolean = containsValue(element)

        override fun iterator(): MutableIterator<V> =
            object : IndexIterator<V>() {
                override fun next(): V {
                    if (!hasNext()) throw NoSuchElementException()
                    lastReturned = cursor++
                    return valueAt(lastReturned)
                }
            }
    }

    private companion object {
        private const val NOT_FOUND = -1
        private const val BASE_CAPACITY = 4
        private const val GROWTH_THRESHOLD = 8
        private const val ESTIMATED_ENTRY_CHARS = 28
        private val EMPTY_INTS = IntArray(0)
        private val EMPTY_OBJECTS = emptyArray<Any?>()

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
