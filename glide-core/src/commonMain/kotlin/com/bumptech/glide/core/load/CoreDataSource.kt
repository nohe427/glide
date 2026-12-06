package com.bumptech.glide.core.load

/** Indicates the origin of some retrieved data. */
public enum class CoreDataSource {
    /** Indicates data was retrieved locally from the device. */
    LOCAL,

    /** Indicates data was retrieved from a remote source other than the device. */
    REMOTE,

    /** Indicates data was retrieved unmodified from the on-device disk cache. */
    DATA_DISK_CACHE,

    /** Indicates data was retrieved from modified content in the on-device disk cache. */
    RESOURCE_DISK_CACHE,

    /** Indicates data was retrieved from the in-memory cache. */
    MEMORY_CACHE,
}
