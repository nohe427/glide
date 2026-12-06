package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreEncodeStrategy

/** Set of available disk caching strategies for media. */
public abstract class CoreDiskCacheStrategy {
    /**
     * Returns `true` if this request should cache the original unmodified data.
     *
     * @param dataSource Indicates where the data was originally retrieved.
     */
    public abstract fun isDataCacheable(dataSource: CoreDataSource): Boolean

    /**
     * Returns `true` if this request should cache the final transformed resource.
     *
     * @param isFromAlternateCacheKey `true` if the resource was loaded using an alternative cache
     *   key rather than the primary key.
     * @param dataSource Indicates where the data used to decode the resource was originally
     *   retrieved.
     * @param encodeStrategy The [CoreEncodeStrategy] used to encode the resource.
     */
    public abstract fun isResourceCacheable(
        isFromAlternateCacheKey: Boolean,
        dataSource: CoreDataSource,
        encodeStrategy: CoreEncodeStrategy,
    ): Boolean

    /** Returns `true` if this request should attempt to decode cached resource data. */
    public abstract fun decodeCachedResource(): Boolean

    /** Returns `true` if this request should attempt to decode cached source data. */
    public abstract fun decodeCachedData(): Boolean

    public companion object {
        /**
         * Caches remote data with both [DATA] and [RESOURCE], and local data with [RESOURCE] only.
         */
        public val ALL: CoreDiskCacheStrategy =
            object : CoreDiskCacheStrategy() {
                override fun isDataCacheable(dataSource: CoreDataSource): Boolean =
                    dataSource == CoreDataSource.REMOTE

                override fun isResourceCacheable(
                    isFromAlternateCacheKey: Boolean,
                    dataSource: CoreDataSource,
                    encodeStrategy: CoreEncodeStrategy,
                ): Boolean =
                    dataSource != CoreDataSource.RESOURCE_DISK_CACHE &&
                        dataSource != CoreDataSource.MEMORY_CACHE

                override fun decodeCachedResource(): Boolean = true

                override fun decodeCachedData(): Boolean = true

                override fun toString(): String = "CoreDiskCacheStrategy.ALL"
            }

        /** Saves no data to cache. */
        public val NONE: CoreDiskCacheStrategy =
            object : CoreDiskCacheStrategy() {
                override fun isDataCacheable(dataSource: CoreDataSource): Boolean = false

                override fun isResourceCacheable(
                    isFromAlternateCacheKey: Boolean,
                    dataSource: CoreDataSource,
                    encodeStrategy: CoreEncodeStrategy,
                ): Boolean = false

                override fun decodeCachedResource(): Boolean = false

                override fun decodeCachedData(): Boolean = false

                override fun toString(): String = "CoreDiskCacheStrategy.NONE"
            }

        /** Writes retrieved data directly to the disk cache before it is decoded. */
        public val DATA: CoreDiskCacheStrategy =
            object : CoreDiskCacheStrategy() {
                override fun isDataCacheable(dataSource: CoreDataSource): Boolean =
                    dataSource != CoreDataSource.DATA_DISK_CACHE &&
                        dataSource != CoreDataSource.MEMORY_CACHE

                override fun isResourceCacheable(
                    isFromAlternateCacheKey: Boolean,
                    dataSource: CoreDataSource,
                    encodeStrategy: CoreEncodeStrategy,
                ): Boolean = false

                override fun decodeCachedResource(): Boolean = false

                override fun decodeCachedData(): Boolean = true

                override fun toString(): String = "CoreDiskCacheStrategy.DATA"
            }

        /** Writes resources to disk after they have been decoded. */
        public val RESOURCE: CoreDiskCacheStrategy =
            object : CoreDiskCacheStrategy() {
                override fun isDataCacheable(dataSource: CoreDataSource): Boolean = false

                override fun isResourceCacheable(
                    isFromAlternateCacheKey: Boolean,
                    dataSource: CoreDataSource,
                    encodeStrategy: CoreEncodeStrategy,
                ): Boolean =
                    dataSource != CoreDataSource.RESOURCE_DISK_CACHE &&
                        dataSource != CoreDataSource.MEMORY_CACHE

                override fun decodeCachedResource(): Boolean = true

                override fun decodeCachedData(): Boolean = false

                override fun toString(): String = "CoreDiskCacheStrategy.RESOURCE"
            }

        /**
         * Intelligently selects a caching strategy based on the [CoreDataSource] and
         * [CoreEncodeStrategy].
         */
        public val AUTOMATIC: CoreDiskCacheStrategy =
            object : CoreDiskCacheStrategy() {
                override fun isDataCacheable(dataSource: CoreDataSource): Boolean =
                    dataSource == CoreDataSource.REMOTE

                override fun isResourceCacheable(
                    isFromAlternateCacheKey: Boolean,
                    dataSource: CoreDataSource,
                    encodeStrategy: CoreEncodeStrategy,
                ): Boolean =
                    ((isFromAlternateCacheKey && dataSource == CoreDataSource.DATA_DISK_CACHE) ||
                        dataSource == CoreDataSource.LOCAL) &&
                        encodeStrategy == CoreEncodeStrategy.TRANSFORMED

                override fun decodeCachedResource(): Boolean = true

                override fun decodeCachedData(): Boolean = true

                override fun toString(): String = "CoreDiskCacheStrategy.AUTOMATIC"
            }
    }
}
