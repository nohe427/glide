@file:Suppress("PackageNaming")

package com.bumptech.glide.core.load.engine.bitmap_recycle

import com.bumptech.glide.core.MemoryPressure
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@Suppress("TooManyFunctions")
public class CoreLruArrayPoolTest {
    private lateinit var pool: CoreLruArrayPool

    @BeforeTest
    public fun setUp() {
        pool = CoreLruArrayPool(MAX_SIZE)
    }

    @Test
    public fun intSortedMultisetBinarySearchAndCeilingKey() {
        val multiset = IntSortedMultiset()
        assertTrue(multiset.isEmpty())
        assertEquals(IntSortedMultiset.NOT_FOUND, multiset.ceilingKeyOrMinusOne(0))
        assertNull(multiset.ceilingKey(0))

        multiset.increment(SIZE_SIXTEEN)
        multiset.increment(SIZE_FOUR)
        multiset.increment(SIZE_EIGHT)
        multiset.increment(SIZE_EIGHT)

        assertEquals(THREE_DISTINCT, multiset.distinctCount)
        assertEquals(2, multiset.countOf(SIZE_EIGHT))
        assertEquals(SIZE_FOUR, multiset.ceilingKeyOrMinusOne(1))
        assertEquals(SIZE_FOUR, multiset.ceilingKeyOrMinusOne(SIZE_FOUR))
        assertEquals(SIZE_EIGHT, multiset.ceilingKeyOrMinusOne(SIZE_FIVE))
        assertEquals(SIZE_SIXTEEN, multiset.ceilingKeyOrMinusOne(SIZE_NINE))
        assertEquals(IntSortedMultiset.NOT_FOUND, multiset.ceilingKeyOrMinusOne(SIZE_SEVENTEEN))
        assertNull(multiset.ceilingKey(SIZE_SEVENTEEN))

        multiset.decrement(SIZE_EIGHT)
        assertEquals(1, multiset.countOf(SIZE_EIGHT))
        assertEquals(SIZE_EIGHT, multiset.ceilingKeyOrMinusOne(SIZE_FIVE))

        multiset.decrement(SIZE_EIGHT)
        assertEquals(0, multiset.countOf(SIZE_EIGHT))
        assertEquals(SIZE_SIXTEEN, multiset.ceilingKeyOrMinusOne(SIZE_FIVE))

        assertFailsWith<IllegalStateException> { multiset.decrement(SIZE_EIGHT) }
        multiset.clear()
        assertTrue(multiset.isEmpty())
    }

    @Test
    public fun newPoolIsEmptyAndSizeLimited() {
        assertEquals(0, pool.currentSize)
        repeat(MAX_SIZE + 1) { pool.put(ByteArray(1)) }
        assertTrue(pool.currentSize <= MAX_SIZE)
    }

    @Test
    public fun arrayLargerThanHalfPoolIsNotRetained() {
        val oversized = ByteArray(MAX_PUT_SIZE + 1)
        pool.put(oversized)
        assertEquals(0, pool.currentSize)
        assertNotSame(oversized, pool.getByteArray(MAX_PUT_SIZE + 1))

        val intPool = CoreLruArrayPool(INT_POOL_SIZE)
        val oversizedInts =
            IntArray((INT_POOL_SIZE / 2 / ArrayKind.INT_ARRAY.elementSizeInBytes) + 1)
        intPool.put(oversizedInts)
        assertEquals(0, intPool.currentSize)
    }

    @Test
    public fun clearMemoryAndTrimMemoryRespectMemoryPressure() {
        repeat(MAX_SIZE) { pool.put(ByteArray(1)) }
        assertEquals(MAX_SIZE, pool.currentSize)
        pool.clearMemory()
        assertEquals(0, pool.currentSize)

        repeat(MAX_SIZE) { pool.put(ByteArray(1)) }
        pool.trimMemory(MemoryPressure.UI_HIDDEN)
        assertEquals(MAX_SIZE / 2, pool.currentSize)

        // Already half full -> UI_HIDDEN removes nothing further.
        pool.trimMemory(MemoryPressure.UI_HIDDEN)
        assertEquals(MAX_SIZE / 2, pool.currentSize)

        repeat(MAX_SIZE / 2) { pool.put(ByteArray(1)) }
        pool.trimMemory(MemoryPressure.RUNNING_CRITICAL)
        assertEquals(MAX_SIZE / 2, pool.currentSize)

        pool.trimMemory(MemoryPressure.BACKGROUND)
        assertEquals(0, pool.currentSize)
    }

    @Test
    public fun getByteArrayReusesCeilingArrayAccordingToOverSizeThreshold() {
        assertEquals(MAX_PUT_SIZE, pool.getByteArray(MAX_PUT_SIZE).size)

        val expected = ByteArray(MAX_PUT_SIZE)
        pool.put(expected)
        assertSame(expected, pool.getByteArray(MAX_PUT_SIZE - 1))

        pool.put(ByteArray(MAX_PUT_SIZE - 1))
        assertEquals(MAX_PUT_SIZE, pool.getByteArray(MAX_PUT_SIZE).size)

        // Pool <= half full -> returns much larger array for size 1.
        pool.clearMemory()
        val halfArray = ByteArray(MAX_SIZE / 2)
        pool.put(halfArray)
        assertSame(halfArray, pool.getByteArray(1))

        // Pool > half full and requested size within MAX_OVER_SIZE_MULTIPLE -> reuses.
        pool.clearMemory()
        val pooled = HashSet<ByteArray>()
        repeat(THREE_ARRAYS) {
            val arr = ByteArray(MAX_SIZE / THREE_ARRAYS)
            pooled.add(arr)
            pool.put(arr)
        }
        val received = pool.getByteArray(2)
        assertTrue(pooled.contains(received))

        // Pool > half full and requested size below threshold -> allocates exact new array.
        val largePool = CoreLruArrayPool(LARGE_POOL_SIZE)
        repeat(THREE_ARRAYS) { largePool.put(ByteArray(LARGE_POOL_SIZE / THREE_ARRAYS)) }
        val smallRequested =
            LARGE_POOL_SIZE / THREE_ARRAYS / CoreLruArrayPool.MAX_OVER_SIZE_MULTIPLE
        assertEquals(smallRequested, largePool.getByteArray(smallRequested).size)
    }

    @Test
    public fun getExactByteArrayAndIntArrayMatchStrictLength() {
        val exactByte = ByteArray(MAX_PUT_SIZE)
        pool.put(exactByte)
        assertEquals(MAX_PUT_SIZE - 1, pool.getExactByteArray(MAX_PUT_SIZE - 1).size)
        assertEquals(MAX_PUT_SIZE + 1, pool.getExactByteArray(MAX_PUT_SIZE + 1).size)
        assertSame(exactByte, pool.getExactByteArray(MAX_PUT_SIZE))

        val intPool = CoreLruArrayPool(INT_POOL_SIZE)
        val intArr = IntArray(SIZE_FOUR)
        intPool.put(intArr)
        assertEquals(SIZE_FOUR * ArrayKind.INT_ARRAY.elementSizeInBytes, intPool.currentSize)
        assertEquals(2, intPool.getExactIntArray(2).size)
        assertSame(intArr, intPool.getExactIntArray(SIZE_FOUR))
        assertEquals(0, intPool.currentSize)

        intPool.put(intArr)
        assertSame(intArr, intPool.getIntArray(2))
        assertEquals(0, intPool.currentSize)
    }

    @Test
    public fun supportsMixedByteAndIntArraysInSamePool() {
        val mixedPool = CoreLruArrayPool(INT_POOL_SIZE)
        val bytes = ByteArray(SIZE_EIGHT)
        val ints = IntArray(SIZE_FOUR)

        mixedPool.put(bytes)
        mixedPool.put(ints)
        assertEquals(
            SIZE_EIGHT + SIZE_FOUR * ArrayKind.INT_ARRAY.elementSizeInBytes,
            mixedPool.currentSize,
        )

        assertSame(bytes, mixedPool.getByteArray(SIZE_EIGHT))
        assertSame(ints, mixedPool.getIntArray(SIZE_FOUR))
        assertEquals(0, mixedPool.currentSize)
    }

    @Test
    public fun zeroLengthArraysAreRejectedAndClearOrBackgroundTrimDrainsPool() {
        val emptyBytes = ByteArray(0)
        val emptyInts = IntArray(0)

        repeat(ZERO_PUT_REPEAT) {
            pool.put(emptyBytes)
            pool.put(emptyInts)
        }

        assertEquals(0, pool.currentSize)
        assertFalse(pool.hasPooledSizes())
        assertNotSame(emptyBytes, pool.getExactByteArray(0))
        assertNotSame(emptyBytes, pool.getByteArray(0))
        assertNotSame(emptyInts, pool.getExactIntArray(0))
        assertNotSame(emptyInts, pool.getIntArray(0))

        // Mixed valid + zero-length arrays drain completely on clearMemory() and BACKGROUND trim.
        val validBytes = ByteArray(SIZE_FOUR)
        val validInts = IntArray(1)
        pool.put(validBytes)
        pool.put(validInts)
        pool.put(emptyBytes)
        pool.put(emptyInts)
        assertNotSame(emptyBytes, pool.getByteArray(0))

        pool.clearMemory()
        assertEquals(0, pool.currentSize)
        assertFalse(pool.hasPooledSizes())

        val validBytes2 = ByteArray(SIZE_FOUR)
        pool.put(validBytes2)
        pool.put(emptyBytes)
        pool.trimMemory(MemoryPressure.BACKGROUND)
        assertEquals(0, pool.currentSize)
        assertFalse(pool.hasPooledSizes())
        assertNotSame(validBytes2, pool.getExactByteArray(SIZE_FOUR))
    }

    @Test
    public fun zeroMaxSizePoolNeverRetainsGroupedMapEntriesOrArrays() {
        val zeroPool = CoreLruArrayPool(0)
        for (size in 0 until DISTINCT_MISS_ITERATIONS) {
            assertEquals(size, zeroPool.getByteArray(size).size)
            assertEquals(size, zeroPool.getExactByteArray(size).size)
            assertEquals(size, zeroPool.getIntArray(size).size)
            assertEquals(size, zeroPool.getExactIntArray(size).size)
        }
        zeroPool.put(ByteArray(SIZE_SIXTEEN))
        zeroPool.put(IntArray(SIZE_EIGHT))
        zeroPool.trimMemory(MemoryPressure.UI_HIDDEN)
        zeroPool.clearMemory()

        assertEquals(0, zeroPool.currentSize)
        assertFalse(zeroPool.hasPooledSizes())
        assertEquals(0, zeroPool.groupedMapEntryCount())
    }

    @Test
    public fun oversizedAndEmptyPoolMissesNeverRetainGroupedMapEntries() {
        val boundedPool = CoreLruArrayPool(BOUNDED_POOL_SIZE)

        // Empty-pool 0-length gets and exact 0-length gets must leave groupedMap empty.
        repeat(ZERO_PUT_REPEAT) {
            assertEquals(0, boundedPool.getByteArray(0).size)
            assertEquals(0, boundedPool.getExactByteArray(0).size)
            assertEquals(0, boundedPool.getIntArray(0).size)
            assertEquals(0, boundedPool.getExactIntArray(0).size)
        }
        assertEquals(0, boundedPool.groupedMapEntryCount())

        // Oversized misses (> maxSize / 2) for both byte and int arrays must not enter groupedMap.
        val minOversizedBytes = (BOUNDED_POOL_SIZE / 2) + 1
        for (offset in 0 until OVERSIZED_MISS_ITERATIONS) {
            val byteSize = minOversizedBytes + offset
            assertEquals(byteSize, boundedPool.getByteArray(byteSize).size)
            assertEquals(byteSize, boundedPool.getExactByteArray(byteSize).size)

            val intSize =
                (BOUNDED_POOL_SIZE / 2 / ArrayKind.INT_ARRAY.elementSizeInBytes) + 1 + offset
            assertEquals(intSize, boundedPool.getIntArray(intSize).size)
            assertEquals(intSize, boundedPool.getExactIntArray(intSize).size)
        }
        assertEquals(0, boundedPool.groupedMapEntryCount())

        // Poolable-sized misses on an empty pool must also leave groupedMap empty.
        for (size in 1..POOLABLE_MISS_RANGE) {
            assertEquals(size, boundedPool.getByteArray(size).size)
            assertEquals(size, boundedPool.getExactByteArray(size).size)
            assertEquals(size, boundedPool.getIntArray(size).size)
            assertEquals(size, boundedPool.getExactIntArray(size).size)
        }
        assertEquals(0, boundedPool.groupedMapEntryCount())

        // With one pooled array, misses on other sizes do not grow groupedMap, and hitting it
        // empties groupedMap cleanly (including getByteArray(0) reuse when <= half full).
        val pooledBytes = ByteArray(SIZE_SIXTEEN)
        boundedPool.put(pooledBytes)
        assertEquals(1, boundedPool.groupedMapEntryCount())
        assertEquals(SIZE_EIGHT, boundedPool.getExactByteArray(SIZE_EIGHT).size)
        assertEquals(SIZE_NINE, boundedPool.getExactByteArray(SIZE_NINE).size)
        assertEquals(1, boundedPool.groupedMapEntryCount())

        assertSame(pooledBytes, boundedPool.getByteArray(0))
        assertEquals(0, boundedPool.currentSize)
        assertEquals(0, boundedPool.groupedMapEntryCount())
    }

    private companion object {
        private const val MAX_SIZE = 10
        private const val MAX_PUT_SIZE = MAX_SIZE / 2
        private const val LARGE_POOL_SIZE = 100
        private const val INT_POOL_SIZE = 64
        private const val BOUNDED_POOL_SIZE = 4096
        private const val DISTINCT_MISS_ITERATIONS = 1024
        private const val OVERSIZED_MISS_ITERATIONS = 256
        private const val POOLABLE_MISS_RANGE = 128
        private const val THREE_DISTINCT = 3
        private const val THREE_ARRAYS = 3
        private const val ZERO_PUT_REPEAT = 32
        private const val SIZE_FOUR = 4
        private const val SIZE_FIVE = 5
        private const val SIZE_EIGHT = 8
        private const val SIZE_NINE = 9
        private const val SIZE_SIXTEEN = 16
        private const val SIZE_SEVENTEEN = 17
    }
}
