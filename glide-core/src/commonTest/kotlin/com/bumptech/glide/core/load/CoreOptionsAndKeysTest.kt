package com.bumptech.glide.core.load

import com.bumptech.glide.core.load.engine.cache.Sha256Digest
import com.bumptech.glide.core.signature.CoreEmptySignature
import com.bumptech.glide.core.signature.CoreObjectKey
import com.bumptech.glide.core.util.CachedHashCodeMap
import com.bumptech.glide.core.util.sha256BytesToHex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

public class CoreOptionsAndKeysTest {
    private val intUpdater =
        CoreOption.CacheKeyUpdater<Int> { keyBytes, value, digest ->
            digest.update(keyBytes)
            digest.updateInt(value)
        }

    @Test
    public fun optionRejectsEmptyOrBlankKeys() {
        assertFailsWith<IllegalArgumentException> { CoreOption.memory<String>("") }
        assertFailsWith<IllegalArgumentException> { CoreOption.memory<String>("   ") }
        assertFailsWith<IllegalArgumentException> { CoreOption.disk("", intUpdater) }
    }

    @Test
    public fun optionDefaultsEqualityAndHashCode() {
        val noDefault = CoreOption.memory<Int>("key.a")
        val withDefault = CoreOption.memory("key.a", DEFAULT_INT)
        val otherKey = CoreOption.memory("key.b", DEFAULT_INT)
        val diskWithDefault = CoreOption.disk("key.disk", DEFAULT_INT, intUpdater)

        assertNull(noDefault.defaultValue)
        assertEquals(DEFAULT_INT, withDefault.defaultValue)
        assertEquals(DEFAULT_INT, diskWithDefault.defaultValue)
        assertEquals(noDefault, withDefault)
        assertEquals(noDefault.hashCode(), withDefault.hashCode())
        assertNotEquals(noDefault, otherKey)
        assertTrue(noDefault.toString().contains("key.a"))
    }

    @Test
    public fun optionsMatchesGlideRegressionDigestsAndOrderIndependence() {
        val firstMemory = CoreOption.memory<Any>("firstKey")
        val secondMemory = CoreOption.memory<Any>("secondKey")
        val firstDisk = CoreOption.disk("firstDisk", intUpdater)
        val secondDisk = CoreOption.disk("secondDisk", intUpdater)

        val memOnly = CoreOptions().set(firstMemory, "v1").set(secondMemory, "v2")
        assertEquals(EMPTY_SHA256, digestHex(memOnly))

        val singleDisk = CoreOptions().set(firstDisk, REGRESSION_VALUE)
        assertEquals(FIRST_DISK_123_SHA256, digestHex(singleDisk))

        val bothForward =
            CoreOptions().set(firstDisk, REGRESSION_VALUE).set(secondDisk, REGRESSION_VALUE)
        val bothReverse =
            CoreOptions().set(secondDisk, REGRESSION_VALUE).set(firstDisk, REGRESSION_VALUE)
        assertEquals(bothForward, bothReverse)
        assertEquals(bothForward.hashCode(), bothReverse.hashCode())
        assertEquals(BOTH_DISK_123_SHA256, digestHex(bothForward))
        assertEquals(BOTH_DISK_123_SHA256, digestHex(bothReverse))
    }

    @Test
    public fun optionsPutAllGetAndRemove() {
        val optA = CoreOption.memory("opt.a", "defaultA")
        val optB = CoreOption.memory<String>("opt.b")

        val options = CoreOptions()
        assertEquals("defaultA", options.get(optA))
        assertNull(options.get(optB))

        options.set(optA, "overrideA")
        assertEquals("overrideA", options.get(optA))

        val other = CoreOptions().set(optB, "valueB")
        options.putAll(other)
        assertEquals("valueB", options.get(optB))

        options.remove(optA)
        assertEquals("defaultA", options.get(optA))
    }

    @Test
    public fun cachedHashCodeMapInvalidatesHashOnEveryMutator() {
        val map = CachedHashCodeMap<String, Int>()
        assertEquals(0, map.hashCode())

        map["a"] = 1
        val afterPutA = map.hashCode()
        assertEquals(mapOf("a" to 1).hashCode(), afterPutA)
        assertEquals(afterPutA, map.hashCode())

        map.putAll(mapOf("b" to 2, "c" to THIRD_VALUE))
        assertEquals(mapOf("a" to 1, "b" to 2, "c" to THIRD_VALUE).hashCode(), map.hashCode())

        map.setValueAt(0, UPDATED_VALUE)
        val expectedAfterSet = map.entries.associate { it.key to it.value }
        assertEquals(expectedAfterSet.hashCode(), map.hashCode())

        map.remove("b")
        assertEquals(map.entries.associate { it.key to it.value }.hashCode(), map.hashCode())

        val entryIter = map.entries.iterator()
        val firstEntry = entryIter.next()
        firstEntry.setValue(REPLACED_VALUE)
        assertEquals(map.entries.associate { it.key to it.value }.hashCode(), map.hashCode())

        entryIter.remove()
        assertEquals(map.entries.associate { it.key to it.value }.hashCode(), map.hashCode())

        map.keys.remove(map.keys.first())
        assertEquals(0, map.hashCode())
        assertTrue(map.isEmpty())

        map["x"] = 1
        map["y"] = 2
        map.clear()
        assertEquals(0, map.hashCode())
        assertTrue(map.isEmpty())
    }

    @Test
    public fun cachedHashCodeMapHandlesHashCollisionsAndNulls() {
        val map = CachedHashCodeMap<CollidingKey?, String?>()
        val k1 = CollidingKey("one")
        val k2 = CollidingKey("two")
        val k3 = CollidingKey("three")

        map[k1] = "v1"
        map[k2] = "v2"
        map[k3] = "v3"
        map[null] = null

        assertEquals(FOUR_ENTRIES, map.size)
        assertEquals("v1", map[k1])
        assertEquals("v2", map[k2])
        assertEquals("v3", map[k3])
        assertTrue(map.containsKey(null))
        assertNull(map[null])
        assertTrue(map.containsValue("v2"))
        assertTrue(map.containsValue(null))

        val standard: Map<CollidingKey?, String?> =
            hashMapOf(k1 to "v1", k2 to "v2", k3 to "v3", null to null)
        assertEquals(standard, map as Map<CollidingKey?, String?>)
        assertEquals(map as Map<CollidingKey?, String?>, standard)
        assertEquals(standard.hashCode(), map.hashCode())

        assertEquals("v2", map.remove(k2))
        assertFalse(map.containsKey(k2))
        assertEquals("v1", map[k1])
        assertEquals("v3", map[k3])
    }

    @Test
    public fun objectKeyAndEmptySignatureSemantics() {
        val key1 = CoreObjectKey("hello")
        val key2 = CoreObjectKey("hello")
        val key3 = CoreObjectKey("world")

        assertEquals(key1, key2)
        assertEquals(key1.hashCode(), key2.hashCode())
        assertNotEquals(key1, key3)
        assertEquals(digestHex(key1), digestHex(key2))
        assertNotEquals(digestHex(key1), digestHex(key3))
        assertTrue(key1.toString().contains("hello"))

        assertSame(CoreEmptySignature, CoreEmptySignature.obtain())
        assertEquals(CoreEmptySignature, CoreEmptySignature.obtain())
        assertEquals(EMPTY_SHA256, digestHex(CoreEmptySignature))
        assertEquals("CoreEmptySignature", CoreEmptySignature.toString())
    }

    private fun digestHex(key: CoreKey): String {
        val digest = Sha256Digest()
        key.updateDiskCacheKey(digest)
        return sha256BytesToHex(digest.digest())
    }

    private class CollidingKey(private val id: String) {
        override fun equals(other: Any?): Boolean = other is CollidingKey && id == other.id

        override fun hashCode(): Int = COLLISION_HASH

        override fun toString(): String = id
    }

    private companion object {
        private const val DEFAULT_INT = 7
        private const val REGRESSION_VALUE = 123
        private const val THIRD_VALUE = 3
        private const val UPDATED_VALUE = 99
        private const val REPLACED_VALUE = 55
        private const val FOUR_ENTRIES = 4
        private const val COLLISION_HASH = 42
        private const val EMPTY_SHA256 =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        private const val FIRST_DISK_123_SHA256 =
            "3c87124d1a765dc3d566f947d536ef140a4aca645c0947f702356714855b4a8e"
        private const val BOTH_DISK_123_SHA256 =
            "6697f654686c9a925905db3840e9c99944642c2b91d6200360d77639c1754d51"
    }
}
