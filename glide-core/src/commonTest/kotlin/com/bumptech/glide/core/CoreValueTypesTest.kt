package com.bumptech.glide.core

import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreDecodeFormat
import com.bumptech.glide.core.load.CoreEncodeStrategy
import com.bumptech.glide.core.load.CorePreferredColorSpace
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

public class CoreValueTypesTest {
    @Test
    public fun priorityOrderingMatchesGlide() {
        assertEquals(
            listOf(
                CorePriority.IMMEDIATE,
                CorePriority.HIGH,
                CorePriority.NORMAL,
                CorePriority.LOW,
            ),
            CorePriority.entries,
        )
    }

    @Test
    public fun memoryCategoryMultipliersMatchGlide() {
        assertEquals(0f, CoreMemoryCategory.ZERO.multiplier)
        assertEquals(LOW_MULTIPLIER, CoreMemoryCategory.LOW.multiplier)
        assertEquals(1f, CoreMemoryCategory.NORMAL.multiplier)
        assertEquals(HIGH_MULTIPLIER, CoreMemoryCategory.HIGH.multiplier)
    }

    @Test
    public fun enumsContainAllExpectedEntries() {
        assertEquals(
            listOf(
                MemoryPressure.BACKGROUND,
                MemoryPressure.UI_HIDDEN,
                MemoryPressure.RUNNING_CRITICAL,
            ),
            MemoryPressure.entries,
        )
        assertEquals(
            listOf(
                CoreDataSource.LOCAL,
                CoreDataSource.REMOTE,
                CoreDataSource.DATA_DISK_CACHE,
                CoreDataSource.RESOURCE_DISK_CACHE,
                CoreDataSource.MEMORY_CACHE,
            ),
            CoreDataSource.entries,
        )
        assertEquals(CoreDecodeFormat.PREFER_ARGB_8888, CoreDecodeFormat.DEFAULT)
        assertEquals(
            listOf(CoreDecodeFormat.PREFER_ARGB_8888, CoreDecodeFormat.PREFER_RGB_565),
            CoreDecodeFormat.entries,
        )
        assertEquals(
            listOf(
                CoreEncodeStrategy.SOURCE,
                CoreEncodeStrategy.TRANSFORMED,
                CoreEncodeStrategy.NONE,
            ),
            CoreEncodeStrategy.entries,
        )
        assertEquals(
            listOf(CorePreferredColorSpace.SRGB, CorePreferredColorSpace.DISPLAY_P3),
            CorePreferredColorSpace.entries,
        )
    }

    @Test
    public fun diskCacheStrategyAllMatchesGlideMatrix() {
        val strategy = CoreDiskCacheStrategy.ALL
        assertTrue(strategy.decodeCachedResource())
        assertTrue(strategy.decodeCachedData())
        for (source in CoreDataSource.entries) {
            assertEquals(source == CoreDataSource.REMOTE, strategy.isDataCacheable(source))
            val expectedResource =
                source != CoreDataSource.RESOURCE_DISK_CACHE &&
                    source != CoreDataSource.MEMORY_CACHE
            for (alt in listOf(false, true)) {
                for (encode in CoreEncodeStrategy.entries) {
                    assertEquals(
                        expectedResource,
                        strategy.isResourceCacheable(alt, source, encode),
                    )
                }
            }
        }
    }

    @Test
    public fun diskCacheStrategyNoneMatchesGlideMatrix() {
        val strategy = CoreDiskCacheStrategy.NONE
        assertFalse(strategy.decodeCachedResource())
        assertFalse(strategy.decodeCachedData())
        for (source in CoreDataSource.entries) {
            assertFalse(strategy.isDataCacheable(source))
            for (alt in listOf(false, true)) {
                for (encode in CoreEncodeStrategy.entries) {
                    assertFalse(strategy.isResourceCacheable(alt, source, encode))
                }
            }
        }
    }

    @Test
    public fun diskCacheStrategyDataMatchesGlideMatrix() {
        val strategy = CoreDiskCacheStrategy.DATA
        assertFalse(strategy.decodeCachedResource())
        assertTrue(strategy.decodeCachedData())
        for (source in CoreDataSource.entries) {
            val expectedData =
                source != CoreDataSource.DATA_DISK_CACHE && source != CoreDataSource.MEMORY_CACHE
            assertEquals(expectedData, strategy.isDataCacheable(source))
            for (alt in listOf(false, true)) {
                for (encode in CoreEncodeStrategy.entries) {
                    assertFalse(strategy.isResourceCacheable(alt, source, encode))
                }
            }
        }
    }

    @Test
    public fun diskCacheStrategyResourceMatchesGlideMatrix() {
        val strategy = CoreDiskCacheStrategy.RESOURCE
        assertTrue(strategy.decodeCachedResource())
        assertFalse(strategy.decodeCachedData())
        for (source in CoreDataSource.entries) {
            assertFalse(strategy.isDataCacheable(source))
            val expectedResource =
                source != CoreDataSource.RESOURCE_DISK_CACHE &&
                    source != CoreDataSource.MEMORY_CACHE
            for (alt in listOf(false, true)) {
                for (encode in CoreEncodeStrategy.entries) {
                    assertEquals(
                        expectedResource,
                        strategy.isResourceCacheable(alt, source, encode),
                    )
                }
            }
        }
    }

    @Test
    public fun diskCacheStrategyAutomaticMatchesGlideMatrix() {
        val strategy = CoreDiskCacheStrategy.AUTOMATIC
        assertTrue(strategy.decodeCachedResource())
        assertTrue(strategy.decodeCachedData())
        for (source in CoreDataSource.entries) {
            assertEquals(source == CoreDataSource.REMOTE, strategy.isDataCacheable(source))
            for (alt in listOf(false, true)) {
                for (encode in CoreEncodeStrategy.entries) {
                    val expectedResource =
                        ((alt && source == CoreDataSource.DATA_DISK_CACHE) ||
                            source == CoreDataSource.LOCAL) &&
                            encode == CoreEncodeStrategy.TRANSFORMED
                    assertEquals(
                        expectedResource,
                        strategy.isResourceCacheable(alt, source, encode),
                        "Mismatch for alt=$alt source=$source encode=$encode",
                    )
                }
            }
        }
    }

    private companion object {
        private const val LOW_MULTIPLIER = 0.5f
        private const val HIGH_MULTIPLIER = 1.5f
    }
}
