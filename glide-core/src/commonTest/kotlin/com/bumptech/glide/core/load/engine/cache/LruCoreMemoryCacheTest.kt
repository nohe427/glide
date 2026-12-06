package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.MemoryPressure
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class LruCoreMemoryCacheTest {
    private class FakeResource(private val value: String, override val size: Int) :
        CoreResource<String> {
        var recycled: Boolean = false

        override val resourceClass: KClass<String> = String::class

        override fun get(): String = value

        override fun recycle() {
            recycled = true
        }
    }

    @Test
    fun putGetRemoveAndSizeTracking() {
        val cache = LruCoreMemoryCache(100L)
        val removed = mutableListOf<CoreResource<*>>()
        cache.setResourceRemovedListener { removed.add(it) }

        val k1 = CoreObjectKey("k1")
        val k2 = CoreObjectKey("k2")
        val r1 = FakeResource("one", 40)
        val r2 = FakeResource("two", 50)

        assertNull(cache.put(k1, r1))
        assertNull(cache.put(k2, r2))
        assertEquals(90L, cache.currentSize)
        assertEquals(100L, cache.maxSize)
        assertSame(r1, cache.get(k1))

        // Removing directly does not trigger ResourceRemovedListener.
        assertSame(r2, cache.remove(k2))
        assertEquals(40L, cache.currentSize)
        assertEquals(0, removed.size)
        assertNull(cache.remove(k2))
    }

    @Test
    fun evictsLeastRecentlyUsedAndNotifiesListener() {
        val cache = LruCoreMemoryCache(100L)
        val removed = mutableListOf<CoreResource<*>>()
        cache.setResourceRemovedListener { removed.add(it) }

        val k1 = CoreObjectKey("k1")
        val k2 = CoreObjectKey("k2")
        val k3 = CoreObjectKey("k3")
        val r1 = FakeResource("one", 40)
        val r2 = FakeResource("two", 40)
        val r3 = FakeResource("three", 40)

        cache.put(k1, r1)
        cache.put(k2, r2)
        // Touch k1 so k2 becomes least recently used.
        assertSame(r1, cache.get(k1))

        cache.put(k3, r3)

        assertEquals(listOf<CoreResource<*>>(r2), removed)
        assertEquals(80L, cache.currentSize)
        assertSame(r1, cache.get(k1))
        assertNull(cache.get(k2))
        assertSame(r3, cache.get(k3))
    }

    @Test
    fun oversizedPutEvictsImmediately() {
        val cache = LruCoreMemoryCache(50L)
        val removed = mutableListOf<CoreResource<*>>()
        cache.setResourceRemovedListener { removed.add(it) }

        val huge = FakeResource("huge", 50)
        assertNull(cache.put(CoreObjectKey("huge"), huge))
        assertEquals(0L, cache.currentSize)
        assertEquals(listOf<CoreResource<*>>(huge), removed)
    }

    @Test
    fun setSizeMultiplierAdjustsMaxSizeAndEvicts() {
        val cache = LruCoreMemoryCache(100L)
        val removed = mutableListOf<CoreResource<*>>()
        cache.setResourceRemovedListener { removed.add(it) }

        val r1 = FakeResource("one", 40)
        val r2 = FakeResource("two", 40)
        cache.put(CoreObjectKey("k1"), r1)
        cache.put(CoreObjectKey("k2"), r2)

        cache.setSizeMultiplier(0.5f)
        assertEquals(50L, cache.maxSize)
        assertEquals(40L, cache.currentSize)
        assertEquals(listOf<CoreResource<*>>(r1), removed)

        cache.setSizeMultiplier(2.0f)
        assertEquals(200L, cache.maxSize)
    }

    @Test
    fun trimMemoryBackgroundClearsEntireCache() {
        val cache = LruCoreMemoryCache(100L)
        val removed = mutableListOf<CoreResource<*>>()
        cache.setResourceRemovedListener { removed.add(it) }

        val r1 = FakeResource("one", 30)
        val r2 = FakeResource("two", 30)
        cache.put(CoreObjectKey("k1"), r1)
        cache.put(CoreObjectKey("k2"), r2)

        cache.trimMemory(MemoryPressure.BACKGROUND)

        assertEquals(0L, cache.currentSize)
        assertEquals(listOf<CoreResource<*>>(r1, r2), removed)
    }

    @Test
    fun trimMemoryUiHiddenAndRunningCriticalTrimToHalfMaxSize() {
        for (pressure in listOf(MemoryPressure.UI_HIDDEN, MemoryPressure.RUNNING_CRITICAL)) {
            val cache = LruCoreMemoryCache(100L)
            val removed = mutableListOf<CoreResource<*>>()
            cache.setResourceRemovedListener { removed.add(it) }

            val r1 = FakeResource("one", 30)
            val r2 = FakeResource("two", 30)
            val r3 = FakeResource("three", 30)
            cache.put(CoreObjectKey("k1"), r1)
            cache.put(CoreObjectKey("k2"), r2)
            cache.put(CoreObjectKey("k3"), r3)

            cache.trimMemory(pressure)

            assertEquals(30L, cache.currentSize)
            assertEquals(listOf<CoreResource<*>>(r1, r2), removed)
            assertSame(r3, cache.get(CoreObjectKey("k3")))
        }
    }

    @Test
    fun noOpCoreMemoryCacheNotifiesListenerOnNonNullPut() {
        val cache = NoOpCoreMemoryCache()
        assertEquals(0L, cache.currentSize)
        assertEquals(0L, cache.maxSize)

        val key = CoreObjectKey("k1")
        val resource = FakeResource("one", 25)
        // Safe when listener is not set.
        assertNull(cache.put(key, resource))
        assertNull(cache.remove(key))

        val removed = mutableListOf<CoreResource<*>>()
        cache.setResourceRemovedListener { removed.add(it) }

        assertNull(cache.put(key, null))
        assertEquals(0, removed.size)

        assertNull(cache.put(key, resource))
        assertEquals(listOf<CoreResource<*>>(resource), removed)

        cache.setSizeMultiplier(2.0f)
        cache.clearMemory()
        cache.trimMemory(MemoryPressure.BACKGROUND)
        assertEquals(0L, cache.currentSize)
        assertEquals(0L, cache.maxSize)
    }
}
