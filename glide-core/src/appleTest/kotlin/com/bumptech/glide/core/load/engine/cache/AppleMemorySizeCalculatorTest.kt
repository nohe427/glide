package com.bumptech.glide.core.load.engine.cache

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AppleMemorySizeCalculatorTest {
    @Test
    fun boundsSmallTypicalAndLargePhysicalMemoryWithoutOverflow() {
        assertTrue(AppleMemorySizeCalculator.defaultPhysicalMemoryBytes() > 0L)

        val small = AppleMemorySizeCalculator(physicalMemoryBytes = SMALL_RAM_BYTES)
        assertEquals(
            AppleMemorySizeCalculator.DEFAULT_MIN_MEMORY_CACHE_BYTES,
            small.memoryCacheSize,
        )
        assertEquals(AppleMemorySizeCalculator.DEFAULT_MIN_ARRAY_POOL_BYTES, small.arrayPoolSize)

        val typical = AppleMemorySizeCalculator(physicalMemoryBytes = TYPICAL_RAM_BYTES)
        assertTrue(
            typical.memoryCacheSize in
                (AppleMemorySizeCalculator.DEFAULT_MIN_MEMORY_CACHE_BYTES + 1) until
                    AppleMemorySizeCalculator.DEFAULT_MAX_MEMORY_CACHE_BYTES
        )
        assertTrue(
            typical.arrayPoolSize in
                (AppleMemorySizeCalculator.DEFAULT_MIN_ARRAY_POOL_BYTES +
                    1)..AppleMemorySizeCalculator.DEFAULT_MAX_ARRAY_POOL_BYTES
        )

        val largeMac = AppleMemorySizeCalculator(physicalMemoryBytes = LARGE_MAC_RAM_BYTES)
        assertEquals(
            AppleMemorySizeCalculator.DEFAULT_MAX_MEMORY_CACHE_BYTES,
            largeMac.memoryCacheSize,
        )
        assertEquals(AppleMemorySizeCalculator.DEFAULT_MAX_ARRAY_POOL_BYTES, largeMac.arrayPoolSize)

        val unbounded = AppleMemorySizeCalculator(physicalMemoryBytes = Long.MAX_VALUE)
        assertEquals(
            AppleMemorySizeCalculator.DEFAULT_MAX_MEMORY_CACHE_BYTES,
            unbounded.memoryCacheSize,
        )
        assertEquals(
            AppleMemorySizeCalculator.DEFAULT_MAX_ARRAY_POOL_BYTES,
            unbounded.arrayPoolSize,
        )

        val fallback = AppleMemorySizeCalculator(physicalMemoryBytes = 0L)
        assertTrue(
            fallback.memoryCacheSize >= AppleMemorySizeCalculator.DEFAULT_MIN_MEMORY_CACHE_BYTES
        )
        assertTrue(fallback.arrayPoolSize >= AppleMemorySizeCalculator.DEFAULT_MIN_ARRAY_POOL_BYTES)
    }

    @Test
    fun validatesCalculatorBounds() {
        assertFailsWith<IllegalArgumentException> {
            AppleMemorySizeCalculator(memoryCacheFraction = 0f)
        }
        assertFailsWith<IllegalArgumentException> {
            AppleMemorySizeCalculator(arrayPoolFraction = 1.5f)
        }
        assertFailsWith<IllegalArgumentException> {
            AppleMemorySizeCalculator(
                minMemoryCacheBytes = AppleMemorySizeCalculator.DEFAULT_MAX_MEMORY_CACHE_BYTES + 1,
                maxMemoryCacheBytes = AppleMemorySizeCalculator.DEFAULT_MAX_MEMORY_CACHE_BYTES,
            )
        }
    }

    private companion object {
        private const val SMALL_RAM_BYTES = 16L * 1024L * 1024L
        private const val TYPICAL_RAM_BYTES = 1024L * 1024L * 1024L
        private const val LARGE_MAC_RAM_BYTES = 64L * 1024L * 1024L * 1024L
    }
}
