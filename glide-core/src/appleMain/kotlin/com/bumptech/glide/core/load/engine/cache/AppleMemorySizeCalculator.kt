package com.bumptech.glide.core.load.engine.cache

import platform.Foundation.NSProcessInfo

/**
 * Computes bounded default [memoryCacheSize] and [arrayPoolSize] capacities for Apple targets
 * (`iosArm64`, `iosSimulatorArm64`, `macosArm64`) from [physicalMemoryBytes] (defaulting to
 * [NSProcessInfo.physicalMemory]), matching [JvmMemorySizeCalculator]'s bounded design while
 * keeping upper caps conservative for iOS Jetsam limits.
 */
@Suppress("LongParameterList")
internal class AppleMemorySizeCalculator(
    physicalMemoryBytes: Long = defaultPhysicalMemoryBytes(),
    memoryCacheFraction: Float = DEFAULT_MEMORY_CACHE_FRACTION,
    arrayPoolFraction: Float = DEFAULT_ARRAY_POOL_FRACTION,
    minMemoryCacheBytes: Long = DEFAULT_MIN_MEMORY_CACHE_BYTES,
    maxMemoryCacheBytes: Long = DEFAULT_MAX_MEMORY_CACHE_BYTES,
    minArrayPoolBytes: Int = DEFAULT_MIN_ARRAY_POOL_BYTES,
    maxArrayPoolBytes: Int = DEFAULT_MAX_ARRAY_POOL_BYTES,
) {
    val memoryCacheSize: Long
    val arrayPoolSize: Int

    init {
        require(memoryCacheFraction > 0f && memoryCacheFraction <= 1f) {
            "memoryCacheFraction must be in (0, 1], was $memoryCacheFraction"
        }
        require(arrayPoolFraction > 0f && arrayPoolFraction <= 1f) {
            "arrayPoolFraction must be in (0, 1], was $arrayPoolFraction"
        }
        require(minMemoryCacheBytes > 0L && minMemoryCacheBytes <= maxMemoryCacheBytes) {
            "minMemoryCacheBytes ($minMemoryCacheBytes) must be in 1..$maxMemoryCacheBytes"
        }
        require(minArrayPoolBytes > 0 && minArrayPoolBytes <= maxArrayPoolBytes) {
            "minArrayPoolBytes ($minArrayPoolBytes) must be in 1..$maxArrayPoolBytes"
        }

        val effectiveMemory =
            if (physicalMemoryBytes <= 0L) {
                DEFAULT_FALLBACK_PHYSICAL_MEMORY_BYTES
            } else {
                physicalMemoryBytes
            }

        val rawMemoryCache = (effectiveMemory.toDouble() * memoryCacheFraction.toDouble()).toLong()
        memoryCacheSize = rawMemoryCache.coerceIn(minMemoryCacheBytes, maxMemoryCacheBytes)

        val rawArrayPool = (effectiveMemory.toDouble() * arrayPoolFraction.toDouble()).toLong()
        arrayPoolSize =
            rawArrayPool.coerceIn(minArrayPoolBytes.toLong(), maxArrayPoolBytes.toLong()).toInt()
    }

    companion object {
        const val DEFAULT_MEMORY_CACHE_FRACTION: Float = 0.04f
        const val DEFAULT_ARRAY_POOL_FRACTION: Float = 0.005f
        const val DEFAULT_MIN_MEMORY_CACHE_BYTES: Long = 4L * 1024L * 1024L
        const val DEFAULT_MAX_MEMORY_CACHE_BYTES: Long = 128L * 1024L * 1024L
        const val DEFAULT_MIN_ARRAY_POOL_BYTES: Int = 1 * 1024 * 1024
        const val DEFAULT_MAX_ARRAY_POOL_BYTES: Int = 8 * 1024 * 1024

        private const val DEFAULT_FALLBACK_PHYSICAL_MEMORY_BYTES: Long = 1024L * 1024L * 1024L

        fun defaultPhysicalMemoryBytes(): Long =
            NSProcessInfo.processInfo.physicalMemory.coerceAtMost(Long.MAX_VALUE.toULong()).toLong()
    }
}
