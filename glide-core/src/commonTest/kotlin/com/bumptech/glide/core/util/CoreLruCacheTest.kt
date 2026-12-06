package com.bumptech.glide.core.util

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@Suppress("TooManyFunctions")
public class CoreLruCacheTest {
    private lateinit var evicted: MutableList<Pair<String, Any?>>
    private lateinit var sizeProvider: (Any?) -> Int
    private lateinit var cache: RecordingLruCache
    private var keyCounter: Int = 0

    @BeforeTest
    public fun setUp() {
        evicted = ArrayList()
        sizeProvider = { 1 }
        keyCounter = 0
        cache = RecordingLruCache(SIZE, { sizeProvider(it) }) { k, v -> evicted.add(k to v) }
    }

    @Test
    public fun canAddAndRetrieveItem() {
        val key = nextKey()
        val obj = Any()
        cache.put(key, obj)
        assertSame(obj, cache.get(key))
    }

    @Test
    public fun canPutNullItemWithoutChangingSize() {
        cache.put(nextKey(), null)
        repeat(SIZE.toInt()) { cache.put(nextKey(), Any()) }
        assertTrue(evicted.isEmpty())
    }

    @Test
    public fun replacingNonNullItemWithNullItemDecreasesSize() {
        val key = nextKey()
        val initial = Any()
        cache.put(key, initial)
        cache.put(key, null)
        repeat(SIZE.toInt()) { cache.put(nextKey(), Any()) }
        assertEquals(listOf<Pair<String, Any?>>(key to initial), evicted)
    }

    @Test
    public fun replacingNullItemWithNonNullIncreasesSize() {
        val key = nextKey()
        cache.put(key, null)
        cache.put(key, Any())
        repeat(SIZE.toInt()) { cache.put(nextKey(), Any()) }
        assertEquals(1, evicted.size)
    }

    @Test
    public fun replacingNonNullItemWithNonNullUpdatesSize() {
        val key = nextKey()
        val initial = Any()
        cache.put(key, initial)
        cache.put(key, Any())
        repeat(SIZE.toInt() - 1) { cache.put(nextKey(), Any()) }
        assertEquals(listOf<Pair<String, Any?>>(key to initial), evicted)
    }

    @Test
    public fun containsReportsPresenceCorrectly() {
        val key = nextKey()
        assertFalse(cache.contains(key))
        cache.put(key, Any())
        assertTrue(cache.contains(key))
    }

    @Test
    public fun isSizeLimitedAndEvictsLeastRecentlyAddedFirst() {
        val firstKey = nextKey()
        val firstObj = Any()
        cache.put(firstKey, firstObj)
        repeat(SIZE.toInt() - 1) { cache.put(nextKey(), Any()) }
        assertTrue(evicted.isEmpty())

        cache.put(nextKey(), Any())
        assertEquals(listOf<Pair<String, Any?>>(firstKey to firstObj), evicted)
    }

    @Test
    public fun leastRecentlyUsedKeyEvictedFirst() {
        val mruKey = nextKey()
        val mruObj = Any()
        val lruKey = nextKey()
        val lruObj = Any()

        cache.put(mruKey, mruObj)
        cache.put(lruKey, lruObj)
        cache.get(mruKey)

        repeat(SIZE.toInt() - 1) { cache.put(nextKey(), Any()) }
        assertEquals(listOf<Pair<String, Any?>>(lruKey to lruObj), evicted)
    }

    @Test
    public fun itemLargerOrEqualMaxSizeEvictedSynchronouslyWithoutInserting() {
        cache.put(nextKey(), Any())
        val tooLarge = Any()
        val tooLargeKey = nextKey()
        sizeProvider = { item -> if (item === tooLarge) (SIZE + 1).toInt() else 1 }

        assertNull(cache.put(tooLargeKey, tooLarge))
        assertFalse(cache.contains(tooLargeKey))
        assertEquals(1L, cache.currentSize)
        assertEquals(listOf<Pair<String, Any?>>(tooLargeKey to tooLarge), evicted)
    }

    @Test
    public fun putWithNullValueAndSizeGreaterThanMaxNotifiesListener() {
        val key = nextKey()
        sizeProvider = { (cache.maxSize * 2).toInt() }
        cache.put(key, null)
        assertEquals(listOf<Pair<String, Any?>>(key to null), evicted)
    }

    @Test
    public fun putWithSameKeyAndValueTwiceDoesNotEvict() {
        val key = nextKey()
        val value = Any()
        repeat(SIZE.toInt() * 2) { cache.put(key, value) }
        assertTrue(evicted.isEmpty())
    }

    @Test
    public fun putWithExistingNullValueDoesNotNotifyListener() {
        val key = nextKey()
        cache.put(key, null)
        cache.put(key, Any())
        assertTrue(evicted.isEmpty())
    }

    @Test
    public fun clearMemoryRemovesAllItems() {
        val first = nextKey()
        val second = nextKey()
        cache.put(first, Any())
        cache.put(second, Any())

        cache.clearMemory()
        assertFalse(cache.contains(first))
        assertFalse(cache.contains(second))
        assertEquals(0L, cache.currentSize)
    }

    @Test
    public fun setSizeMultiplierDynamicallyAdjustsCapacityAndEvicts() {
        cache.setSizeMultiplier(DOUBLE_MULTIPLIER)
        assertEquals(SIZE * 2, cache.maxSize)
        repeat((SIZE * 2).toInt()) { cache.put(nextKey(), Any()) }
        assertTrue(evicted.isEmpty())

        cache.setSizeMultiplier(1f)
        assertEquals(SIZE.toInt(), evicted.size)
        assertEquals(SIZE, cache.currentSize)

        evicted.clear()
        cache.setSizeMultiplier(SMALLER_MULTIPLIER)
        assertEquals(EXPECTED_EVICTIONS_AFTER_SHRINK, evicted.size)

        evicted.clear()
        cache.setSizeMultiplier(0f)
        assertEquals(0L, cache.currentSize)
        assertEquals(SIZE.toInt() - EXPECTED_EVICTIONS_AFTER_SHRINK, evicted.size)

        assertFailsWith<IllegalArgumentException> { cache.setSizeMultiplier(-1f) }
    }

    @Test
    public fun removeDeletesWithoutEvictionCallbackAndDecreasesSize() {
        val key = nextKey()
        val value = Any()
        cache.put(key, value)
        repeat(SIZE.toInt() - 1) { cache.put(nextKey(), value) }
        assertSame(value, cache.remove(key))
        assertNull(cache.get(key))
        assertFalse(cache.contains(key))
        cache.put(key, value)
        assertTrue(evicted.isEmpty())
    }

    @Test
    public fun handlesItemWhoseReportedSizeChangesAfterPut() {
        val changingItem = Any()
        var calls = 0
        sizeProvider = { item ->
            if (item === changingItem) {
                calls++
                if (calls == 1) (SIZE - 1).toInt() else (SIZE / 2).toInt()
            } else {
                1
            }
        }
        val key = nextKey()
        cache.put(key, changingItem)
        cache.remove(key)
        assertEquals(0L, cache.currentSize)
        cache.clearMemory()

        calls = 0
        cache.put(key, changingItem)
        cache.put(key, Any())
        assertEquals(1L, cache.currentSize)
        cache.clearMemory()
        assertEquals(0L, cache.currentSize)
    }

    @Test
    public fun reentrantOnItemEvictedCallbackDoesNotDeadlock() {
        lateinit var reentrantCache: RecordingLruCache
        val events = ArrayList<String>()
        reentrantCache =
            RecordingLruCache(REENTRANT_CACHE_SIZE, { 1 }) { key, _ ->
                events.add("evict:$key")
                if (key == "k1") {
                    assertFalse(reentrantCache.contains("k1"))
                    assertTrue(reentrantCache.contains("k2"))
                    reentrantCache.get("k2")
                    reentrantCache.put("reentrant", "value")
                }
            }

        reentrantCache.put("k1", "v1")
        reentrantCache.put("k2", "v2")
        // Inserting k3 evicts k1; callback re-enters get(k2) and put(reentrant), evicting k3 or k2.
        reentrantCache.put("k3", "v3")

        assertTrue(events.contains("evict:k1"))
        assertTrue(reentrantCache.currentSize <= REENTRANT_CACHE_SIZE)
        assertTrue(reentrantCache.contains("reentrant"))
    }

    private fun nextKey(): String = "key_${keyCounter++}"

    private class RecordingLruCache(
        size: Long,
        private val sizeFn: (Any?) -> Int,
        private val onEvictFn: (String, Any?) -> Unit,
    ) : CoreLruCache<String, Any>(size) {
        override fun getSize(item: Any?): Int = sizeFn(item)

        override fun onItemEvicted(key: String, item: Any?) {
            onEvictFn(key, item)
        }
    }

    private companion object {
        private const val SIZE = 10L
        private const val DOUBLE_MULTIPLIER = 2f
        private const val SMALLER_MULTIPLIER = 0.4f
        private const val EXPECTED_EVICTIONS_AFTER_SHRINK = 6
        private const val REENTRANT_CACHE_SIZE = 2L
    }
}
