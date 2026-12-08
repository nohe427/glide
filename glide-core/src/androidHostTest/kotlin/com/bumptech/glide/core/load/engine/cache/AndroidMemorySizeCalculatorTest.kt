package com.bumptech.glide.core.load.engine.cache

import android.app.ActivityManager
import android.content.Context
import android.util.DisplayMetrics
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.withAndroidDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class AndroidMemorySizeCalculatorTest {
    @Test
    fun scalesTwoScreensOnTypicalDeviceAndRespectsLowRam() {
        val typical =
            AndroidMemorySizeCalculator(
                memoryClassMb = TYPICAL_MEMORY_CLASS_MB,
                isLowRamDevice = false,
                screenWidthPixels = PHONE_WIDTH_PX,
                screenHeightPixels = PHONE_HEIGHT_PX,
            )
        val expectedTypicalCache =
            PHONE_WIDTH_PX.toLong() *
                PHONE_HEIGHT_PX.toLong() *
                AndroidMemorySizeCalculator.BYTES_PER_ARGB_8888_PIXEL *
                2L
        assertEquals(expectedTypicalCache, typical.memoryCacheSize)
        assertEquals(
            AndroidMemorySizeCalculator.DEFAULT_ARRAY_POOL_SIZE_BYTES,
            typical.arrayPoolSize,
        )

        val lowRam =
            AndroidMemorySizeCalculator(
                memoryClassMb = CONSTRAINED_MEMORY_CLASS_MB,
                isLowRamDevice = true,
                screenWidthPixels = PHONE_WIDTH_PX,
                screenHeightPixels = PHONE_HEIGHT_PX,
            )
        assertEquals(
            AndroidMemorySizeCalculator.DEFAULT_ARRAY_POOL_SIZE_BYTES / 2,
            lowRam.arrayPoolSize,
        )
        val expectedLowRamMax =
            (CONSTRAINED_MEMORY_CLASS_MB.toLong() *
                    BYTES_PER_MIB *
                    AndroidMemorySizeCalculator.DEFAULT_LOW_MEMORY_MAX_SIZE_MULTIPLIER.toDouble())
                .toLong() - lowRam.arrayPoolSize
        assertTrue(lowRam.memoryCacheSize <= expectedLowRamMax + 1L)
        assertTrue(lowRam.memoryCacheSize < typical.memoryCacheSize)
    }

    @Test
    fun avoidsOverflowOnLargeMemoryClassAndHandlesZeroScreenFallback() {
        val tablet =
            AndroidMemorySizeCalculator(
                memoryClassMb = LARGE_MEMORY_CLASS_MB,
                isLowRamDevice = false,
                screenWidthPixels = TABLET_WIDTH_PX,
                screenHeightPixels = TABLET_HEIGHT_PX,
            )
        val expectedTabletCache =
            TABLET_WIDTH_PX.toLong() *
                TABLET_HEIGHT_PX.toLong() *
                AndroidMemorySizeCalculator.BYTES_PER_ARGB_8888_PIXEL *
                2L
        assertEquals(expectedTabletCache, tablet.memoryCacheSize)

        val headlessFallback =
            AndroidMemorySizeCalculator(
                memoryClassMb = 0,
                isLowRamDevice = false,
                screenWidthPixels = 0,
                screenHeightPixels = 0,
            )
        assertTrue(
            headlessFallback.memoryCacheSize >=
                AndroidMemorySizeCalculator.DEFAULT_MIN_MEMORY_CACHE_BYTES
        )
        assertEquals(
            AndroidMemorySizeCalculator.DEFAULT_ARRAY_POOL_SIZE_BYTES,
            headlessFallback.arrayPoolSize,
        )
    }

    @Test
    @Config(qualifiers = "w1080dp-h1920dp-mdpi")
    fun withAndroidDefaultsWiresCalculatorBudgetsAndAllowsChainedOverrides() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        Shadows.shadowOf(activityManager).setMemoryClass(TYPICAL_MEMORY_CLASS_MB)
        val metrics: DisplayMetrics = context.resources.displayMetrics
        val expected = AndroidMemorySizeCalculator.fromContext(context)
        val expectedScreenCache =
            metrics.widthPixels.toLong() *
                metrics.heightPixels.toLong() *
                AndroidMemorySizeCalculator.BYTES_PER_ARGB_8888_PIXEL *
                2L
        assertEquals(expectedScreenCache, expected.memoryCacheSize)

        val core = GlideCore.Builder().withAndroidDefaults(context).build()
        try {
            assertEquals(expected.memoryCacheSize, core.memoryCache.maxSize)
        } finally {
            core.shutdown()
        }

        val customCache = LruCoreMemoryCache(CUSTOM_CACHE_BYTES)
        val customPool = CoreLruArrayPool(CUSTOM_POOL_BYTES)
        val overridden =
            GlideCore.Builder()
                .withAndroidDefaults(context)
                .memoryCache(customCache)
                .arrayPool(customPool)
                .build()
        try {
            assertSame(customCache, overridden.memoryCache)
            assertSame(customPool, overridden.arrayPool)
        } finally {
            overridden.shutdown()
        }
    }

    private companion object {
        private const val TYPICAL_MEMORY_CLASS_MB = 256
        private const val CONSTRAINED_MEMORY_CLASS_MB = 32
        private const val LARGE_MEMORY_CLASS_MB = 4096
        private const val PHONE_WIDTH_PX = 1080
        private const val PHONE_HEIGHT_PX = 2400
        private const val TABLET_WIDTH_PX = 2560
        private const val TABLET_HEIGHT_PX = 1600
        private const val BYTES_PER_MIB = 1024L * 1024L
        private const val CUSTOM_CACHE_BYTES = 2L * 1024L * 1024L
        private const val CUSTOM_POOL_BYTES = 512 * 1024
    }
}
