package com.bumptech.glide.core.load.engine.cache

/**
 * Computes bounded default [memoryCacheSize] and [arrayPoolSize] capacities for JVM desktop and
 * server processes based on [maxHeapBytes] (defaulting to [Runtime.maxMemory]).
 *
 * Large server heaps (e.g. 64 GiB or unbounded [Long.MAX_VALUE]) are safely capped at
 * [maxMemoryCacheBytes] and [maxArrayPoolBytes] so default Glide instances never over-allocate
 * gigabytes of heap, while small heaps still receive positive bounded capacities.
 */
@Suppress("LongParameterList")
public class JvmMemorySizeCalculator(
    maxHeapBytes: Long = Runtime.getRuntime().maxMemory(),
    memoryCacheFraction: Float = DEFAULT_MEMORY_CACHE_FRACTION,
    arrayPoolFraction: Float = DEFAULT_ARRAY_POOL_FRACTION,
    minMemoryCacheBytes: Long = DEFAULT_MIN_MEMORY_CACHE_BYTES,
    maxMemoryCacheBytes: Long = DEFAULT_MAX_MEMORY_CACHE_BYTES,
    minArrayPoolBytes: Int = DEFAULT_MIN_ARRAY_POOL_BYTES,
    maxArrayPoolBytes: Int = DEFAULT_MAX_ARRAY_POOL_BYTES,
) {
    /** Recommended initial maximum capacity in bytes for [LruCoreMemoryCache]. */
    public val memoryCacheSize: Long

    /**
     * Recommended maximum capacity in bytes for
     * [com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool].
     */
    public val arrayPoolSize: Int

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

        val effectiveHeap = if (maxHeapBytes <= 0L) DEFAULT_FALLBACK_HEAP_BYTES else maxHeapBytes

        val rawMemoryCache = (effectiveHeap.toDouble() * memoryCacheFraction.toDouble()).toLong()
        memoryCacheSize = rawMemoryCache.coerceIn(minMemoryCacheBytes, maxMemoryCacheBytes)

        val rawArrayPool = (effectiveHeap.toDouble() * arrayPoolFraction.toDouble()).toLong()
        arrayPoolSize =
            rawArrayPool.coerceIn(minArrayPoolBytes.toLong(), maxArrayPoolBytes.toLong()).toInt()
    }

    public companion object {
        /** Default fraction of max heap allocated to [LruCoreMemoryCache] (15%). */
        public const val DEFAULT_MEMORY_CACHE_FRACTION: Float = 0.15f

        /** Default fraction of max heap allocated to `CoreLruArrayPool` (2%). */
        public const val DEFAULT_ARRAY_POOL_FRACTION: Float = 0.02f

        /** Default minimum [memoryCacheSize] (4 MiB). */
        public const val DEFAULT_MIN_MEMORY_CACHE_BYTES: Long = 4L * 1024L * 1024L

        /** Default maximum [memoryCacheSize] cap (256 MiB) for large-heap server JVMs. */
        public const val DEFAULT_MAX_MEMORY_CACHE_BYTES: Long = 256L * 1024L * 1024L

        /** Default minimum [arrayPoolSize] (1 MiB). */
        public const val DEFAULT_MIN_ARRAY_POOL_BYTES: Int = 1 * 1024 * 1024

        /** Default maximum [arrayPoolSize] cap (16 MiB) for large-heap server JVMs. */
        public const val DEFAULT_MAX_ARRAY_POOL_BYTES: Int = 16 * 1024 * 1024

        private const val DEFAULT_FALLBACK_HEAP_BYTES: Long = 256L * 1024L * 1024L
    }
}
