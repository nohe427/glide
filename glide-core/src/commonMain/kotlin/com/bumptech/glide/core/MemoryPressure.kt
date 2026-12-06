package com.bumptech.glide.core

/**
 * Platform-independent memory pressure signal used to trim Glide's memory caches and array pools
 * without depending on Android's `ComponentCallbacks2` constants.
 */
public enum class MemoryPressure {
    /** Application is in the background or critically low on memory; evict all cached entries. */
    BACKGROUND,

    /** Application UI is no longer visible; evict cached entries down to half maximum capacity. */
    UI_HIDDEN,

    /**
     * Application is running under critical memory pressure; evict cached entries down to half
     * maximum capacity.
     */
    RUNNING_CRITICAL,
}
