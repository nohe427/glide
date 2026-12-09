@file:Suppress("PackageNaming")

package com.bumptech.glide.core.load.engine.bitmap_recycle

import com.bumptech.glide.core.MemoryPressure
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock

/** Supported primitive array kinds pooled by [CoreLruArrayPool]. */
public enum class ArrayKind(
    /** Size in bytes of a single element in arrays of this kind. */
    public val elementSizeInBytes: Int
) {
    /** Primitive [ByteArray] (`1` byte per element). */
    BYTE_ARRAY(elementSizeInBytes = 1),

    /** Primitive [IntArray] (`4` bytes per element). */
    INT_ARRAY(elementSizeInBytes = 4),
}

/**
 * Fixed-size LRU array pool for [ByteArray] and [IntArray] instances using primitive
 * [IntSortedMultiset] lookup and [MemoryPressure] trimming with zero `TreeMap`/`Class<T>`
 * dependencies.
 *
 * @param maxSize Maximum total capacity of the pool in bytes (defaults to [DEFAULT_SIZE]).
 */
@Suppress("TooManyFunctions")
public class CoreLruArrayPool(private val maxSize: Int = DEFAULT_SIZE) {
    private val lock = ReentrantLock()
    private val groupedMap = GroupedLinkedMap<PoolKey, Any>()
    private val keyPool = PoolKeyPool()
    private val byteSizes = IntSortedMultiset()
    private val intSizes = IntSortedMultiset()
    private val maxSingleArrayBytes: Int = maxSize / SINGLE_ARRAY_MAX_SIZE_DIVISOR
    private var currentSizeValue: Int = 0

    init {
        require(maxSize >= 0) { "maxSize must be >= 0" }
    }

    /** Current total bytes retained in the pool across all array kinds. */
    public val currentSize: Int
        get() = if (maxSingleArrayBytes == 0) 0 else lock.withLock { currentSizeValue }

    /** Adds [array] to the pool if its byte size does not exceed half of [maxSize]. */
    public fun put(array: ByteArray) {
        putArray(array, array.size, ArrayKind.BYTE_ARRAY)
    }

    /** Adds [array] to the pool if its byte size does not exceed half of [maxSize]. */
    public fun put(array: IntArray) {
        putArray(array, array.size, ArrayKind.INT_ARRAY)
    }

    /**
     * Returns a [ByteArray] whose length is at least [size], reusing a pooled array when eligible
     * or allocating a new array of exact length [size].
     */
    public fun getByteArray(size: Int): ByteArray {
        require(size >= 0) { "size must be >= 0" }
        return if (!canAttemptPoolGet(size, ArrayKind.BYTE_ARRAY)) {
            ByteArray(size)
        } else {
            lock.withLock {
                val possibleSize = byteSizes.ceilingKeyOrMinusOne(size)
                if (!mayFillRequest(size, possibleSize)) {
                    ByteArray(size)
                } else {
                    getByteArrayForKey(keyPool.get(possibleSize, ArrayKind.BYTE_ARRAY))
                }
            }
        }
    }

    /** Returns a [ByteArray] whose length is strictly equal to [size]. */
    public fun getExactByteArray(size: Int): ByteArray {
        require(size >= 0) { "size must be >= 0" }
        return if (
            !isSmallEnoughForReuse(size.toLong() * ArrayKind.BYTE_ARRAY.elementSizeInBytes)
        ) {
            ByteArray(size)
        } else {
            lock.withLock {
                if (byteSizes.countOf(size) == 0) {
                    ByteArray(size)
                } else {
                    getByteArrayForKey(keyPool.get(size, ArrayKind.BYTE_ARRAY))
                }
            }
        }
    }

    /**
     * Returns an [IntArray] whose length is at least [size], reusing a pooled array when eligible
     * or allocating a new array of exact length [size].
     */
    public fun getIntArray(size: Int): IntArray {
        require(size >= 0) { "size must be >= 0" }
        return if (!canAttemptPoolGet(size, ArrayKind.INT_ARRAY)) {
            IntArray(size)
        } else {
            lock.withLock {
                val possibleSize = intSizes.ceilingKeyOrMinusOne(size)
                if (!mayFillRequest(size, possibleSize)) {
                    IntArray(size)
                } else {
                    getIntArrayForKey(keyPool.get(possibleSize, ArrayKind.INT_ARRAY))
                }
            }
        }
    }

    /** Returns an [IntArray] whose length is strictly equal to [size]. */
    public fun getExactIntArray(size: Int): IntArray {
        require(size >= 0) { "size must be >= 0" }
        return if (!isSmallEnoughForReuse(size.toLong() * ArrayKind.INT_ARRAY.elementSizeInBytes)) {
            IntArray(size)
        } else {
            lock.withLock {
                if (intSizes.countOf(size) == 0) {
                    IntArray(size)
                } else {
                    getIntArrayForKey(keyPool.get(size, ArrayKind.INT_ARRAY))
                }
            }
        }
    }

    /** Evicts all arrays from the pool. */
    public fun clearMemory() {
        if (maxSingleArrayBytes > 0) {
            lock.withLock { evictToSize(0) }
        }
    }

    /** Trims pooled arrays according to [pressure]. */
    public fun trimMemory(pressure: MemoryPressure) {
        if (maxSingleArrayBytes > 0) {
            lock.withLock {
                when (pressure) {
                    MemoryPressure.BACKGROUND -> evictToSize(0)
                    MemoryPressure.UI_HIDDEN,
                    MemoryPressure.RUNNING_CRITICAL -> evictToSize(maxSingleArrayBytes)
                }
            }
        }
    }

    internal fun hasPooledSizes(): Boolean =
        maxSingleArrayBytes > 0 && lock.withLock { !byteSizes.isEmpty() || !intSizes.isEmpty() }

    internal fun groupedMapEntryCount(): Int = lock.withLock { groupedMap.entryCount }

    private fun putArray(array: Any, length: Int, kind: ArrayKind) {
        if (length <= 0) {
            return
        }
        val arrayBytes = length.toLong() * kind.elementSizeInBytes
        if (isSmallEnoughForReuse(arrayBytes)) {
            lock.withLock {
                val key = keyPool.get(length, kind)
                groupedMap.put(key, array)
                sizesFor(kind).increment(length)
                currentSizeValue += arrayBytes.toInt()
                evictToSize(maxSize)
            }
        }
    }

    private fun canAttemptPoolGet(size: Int, kind: ArrayKind): Boolean =
        maxSingleArrayBytes >= kind.elementSizeInBytes &&
            size.toLong() * kind.elementSizeInBytes <= maxSingleArrayBytes

    private fun getByteArrayForKey(key: PoolKey): ByteArray {
        val pooled = groupedMap.get(key) as ByteArray?
        if (pooled != null) {
            currentSizeValue -= pooled.size * ArrayKind.BYTE_ARRAY.elementSizeInBytes
            byteSizes.decrement(pooled.size)
            return pooled
        }
        return ByteArray(key.size)
    }

    private fun getIntArrayForKey(key: PoolKey): IntArray {
        val pooled = groupedMap.get(key) as IntArray?
        if (pooled != null) {
            currentSizeValue -= pooled.size * ArrayKind.INT_ARRAY.elementSizeInBytes
            intSizes.decrement(pooled.size)
            return pooled
        }
        return IntArray(key.size)
    }

    private fun isSmallEnoughForReuse(byteSize: Long): Boolean =
        byteSize > 0L && byteSize <= maxSingleArrayBytes

    private fun mayFillRequest(requestedSize: Int, actualSize: Int): Boolean =
        actualSize != IntSortedMultiset.NOT_FOUND &&
            (isNoMoreThanHalfFull() ||
                actualSize <= MAX_OVER_SIZE_MULTIPLE.toLong() * requestedSize)

    private fun isNoMoreThanHalfFull(): Boolean = currentSizeValue <= maxSingleArrayBytes

    private fun evictToSize(targetSize: Int) {
        while (targetSize == 0 || currentSizeValue > targetSize) {
            val evicted = groupedMap.removeLast() ?: break
            when (evicted) {
                is ByteArray -> {
                    currentSizeValue -= evicted.size * ArrayKind.BYTE_ARRAY.elementSizeInBytes
                    byteSizes.decrement(evicted.size)
                }
                is IntArray -> {
                    currentSizeValue -= evicted.size * ArrayKind.INT_ARRAY.elementSizeInBytes
                    intSizes.decrement(evicted.size)
                }
            }
        }
    }

    private fun sizesFor(kind: ArrayKind): IntSortedMultiset =
        when (kind) {
            ArrayKind.BYTE_ARRAY -> byteSizes
            ArrayKind.INT_ARRAY -> intSizes
        }

    private class PoolKeyPool : BaseKeyPool<PoolKey>() {
        fun get(size: Int, kind: ArrayKind): PoolKey {
            val result = get()
            result.init(size, kind)
            return result
        }

        override fun create(): PoolKey = PoolKey(this)
    }

    private class PoolKey(private val pool: PoolKeyPool) : Poolable {
        var size: Int = 0
            private set

        private var kind: ArrayKind = ArrayKind.BYTE_ARRAY

        fun init(length: Int, kind: ArrayKind) {
            this.size = length
            this.kind = kind
        }

        override fun offer() {
            pool.offer(this)
        }

        override fun equals(other: Any?): Boolean =
            other is PoolKey && size == other.size && kind == other.kind

        override fun hashCode(): Int = HASH_MULTIPLIER * size + kind.hashCode()

        override fun toString(): String = "PoolKey{size=$size, kind=$kind}"
    }

    public companion object {
        /** Default maximum pool size in bytes (4 MiB). */
        public const val DEFAULT_SIZE: Int = 4 * 1024 * 1024

        /** Maximum multiple over requested size allowed when pool is more than half full. */
        public const val MAX_OVER_SIZE_MULTIPLE: Int = 8

        internal const val SINGLE_ARRAY_MAX_SIZE_DIVISOR: Int = 2

        private const val HASH_MULTIPLIER = 31
    }
}
