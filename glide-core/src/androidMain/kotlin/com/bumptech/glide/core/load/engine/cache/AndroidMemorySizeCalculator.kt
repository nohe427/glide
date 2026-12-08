package com.bumptech.glide.core.load.engine.cache

import android.app.ActivityManager
import android.content.Context
import kotlin.math.roundToLong

/**
 * Computes bounded default [memoryCacheSize] and [arrayPoolSize] capacities for Android processes
 * from [ActivityManager.getMemoryClass], [ActivityManager.isLowRamDevice], and display dimensions,
 * matching Glide's `MemorySizeCalculator` sizing formulas.
 */
@Suppress("LongParameterList")
internal class AndroidMemorySizeCalculator(
    memoryClassMb: Int,
    isLowRamDevice: Boolean,
    screenWidthPixels: Int,
    screenHeightPixels: Int,
    memoryCacheScreens: Float = DEFAULT_MEMORY_CACHE_SCREENS,
    maxSizeMultiplier: Float = DEFAULT_MAX_SIZE_MULTIPLIER,
    lowMemoryMaxSizeMultiplier: Float = DEFAULT_LOW_MEMORY_MAX_SIZE_MULTIPLIER,
    baseArrayPoolBytes: Int = DEFAULT_ARRAY_POOL_SIZE_BYTES,
) {
    val memoryCacheSize: Long
    val arrayPoolSize: Int

    init {
        require(memoryCacheScreens > 0f) {
            "memoryCacheScreens must be > 0, was $memoryCacheScreens"
        }
        require(maxSizeMultiplier in 0f..1f) {
            "maxSizeMultiplier must be in [0, 1], was $maxSizeMultiplier"
        }
        require(lowMemoryMaxSizeMultiplier in 0f..1f) {
            "lowMemoryMaxSizeMultiplier must be in [0, 1], was $lowMemoryMaxSizeMultiplier"
        }
        require(baseArrayPoolBytes > 0) {
            "baseArrayPoolBytes must be > 0, was $baseArrayPoolBytes"
        }

        val effectiveMemoryClassMb =
            if (memoryClassMb > 0) memoryClassMb else DEFAULT_FALLBACK_MEMORY_CLASS_MB
        val memoryClassBytes = effectiveMemoryClassMb.toLong() * BYTES_PER_MIB
        val multiplier = if (isLowRamDevice) lowMemoryMaxSizeMultiplier else maxSizeMultiplier
        val maxTotalSize = (memoryClassBytes.toDouble() * multiplier.toDouble()).roundToLong()

        val rawArrayPool =
            if (isLowRamDevice) {
                baseArrayPoolBytes / LOW_MEMORY_ARRAY_POOL_DIVISOR
            } else {
                baseArrayPoolBytes
            }
        arrayPoolSize =
            if (maxTotalSize <= rawArrayPool.toLong()) {
                (maxTotalSize / HALF_DIVISOR)
                    .coerceAtLeast(DEFAULT_MIN_ARRAY_POOL_BYTES.toLong())
                    .toInt()
            } else {
                rawArrayPool
            }

        val availableMemoryCacheSize =
            (maxTotalSize - arrayPoolSize.toLong()).coerceIn(
                DEFAULT_MIN_MEMORY_CACHE_BYTES,
                DEFAULT_MAX_MEMORY_CACHE_BYTES,
            )
        val targetMemoryCacheSize =
            if (screenWidthPixels > 0 && screenHeightPixels > 0) {
                val screenBytes =
                    screenWidthPixels.toLong() *
                        screenHeightPixels.toLong() *
                        BYTES_PER_ARGB_8888_PIXEL
                (screenBytes.toDouble() * memoryCacheScreens.toDouble()).roundToLong()
            } else {
                DEFAULT_FALLBACK_MEMORY_CACHE_BYTES
            }
        memoryCacheSize =
            targetMemoryCacheSize.coerceIn(DEFAULT_MIN_MEMORY_CACHE_BYTES, availableMemoryCacheSize)
    }

    companion object {
        const val BYTES_PER_ARGB_8888_PIXEL: Int = 4
        const val DEFAULT_MEMORY_CACHE_SCREENS: Float = 2f
        const val DEFAULT_MAX_SIZE_MULTIPLIER: Float = 0.4f
        const val DEFAULT_LOW_MEMORY_MAX_SIZE_MULTIPLIER: Float = 0.33f
        const val DEFAULT_ARRAY_POOL_SIZE_BYTES: Int = 4 * 1024 * 1024
        const val DEFAULT_MIN_MEMORY_CACHE_BYTES: Long = 1L * 1024L * 1024L
        const val DEFAULT_MAX_MEMORY_CACHE_BYTES: Long = 256L * 1024L * 1024L
        const val DEFAULT_MIN_ARRAY_POOL_BYTES: Int = 512 * 1024

        private const val BYTES_PER_MIB: Long = 1024L * 1024L
        private const val LOW_MEMORY_ARRAY_POOL_DIVISOR: Int = 2
        private const val HALF_DIVISOR: Long = 2L
        private const val DEFAULT_FALLBACK_MEMORY_CLASS_MB: Int = 64
        private const val DEFAULT_FALLBACK_MEMORY_CACHE_BYTES: Long = 16L * 1024L * 1024L

        fun fromContext(context: Context): AndroidMemorySizeCalculator {
            val activityManager =
                context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val displayMetrics = context.resources?.displayMetrics
            return AndroidMemorySizeCalculator(
                memoryClassMb = activityManager?.memoryClass ?: DEFAULT_FALLBACK_MEMORY_CLASS_MB,
                isLowRamDevice = activityManager?.isLowRamDevice ?: false,
                screenWidthPixels = displayMetrics?.widthPixels ?: 0,
                screenHeightPixels = displayMetrics?.heightPixels ?: 0,
            )
        }
    }
}
