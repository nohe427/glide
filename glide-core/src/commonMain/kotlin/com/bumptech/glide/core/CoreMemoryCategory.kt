package com.bumptech.glide.core

private const val LOW_MULTIPLIER = 0.5f
private const val HIGH_MULTIPLIER = 1.5f

/** An enum for dynamically modifying the amount of memory Glide is able to use. */
public enum class CoreMemoryCategory(
    /**
     * Multiplier applied to the initial maximum size of Glide's memory cache and bitmap/array
     * pools.
     */
    public val multiplier: Float
) {
    /** Tells Glide's memory cache and pools to use no memory. */
    ZERO(0f),

    /** Tells Glide's memory cache and pools to use at most half of their initial maximum size. */
    LOW(LOW_MULTIPLIER),

    /** Tells Glide's memory cache and pools to use at most their initial maximum size. */
    NORMAL(1f),

    /**
     * Tells Glide's memory cache and pools to use at most one and a half times their initial
     * maximum size.
     */
    HIGH(HIGH_MULTIPLIER),
}
