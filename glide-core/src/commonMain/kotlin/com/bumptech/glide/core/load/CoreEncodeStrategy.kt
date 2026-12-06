package com.bumptech.glide.core.load

/** Details how a resource encoder writes a resource to disk cache. */
public enum class CoreEncodeStrategy {
    /**
     * Writes the original unmodified data for the resource to disk, excluding downsampling or
     * transformations.
     */
    SOURCE,

    /** Writes the decoded, downsampled, and transformed data for the resource to disk. */
    TRANSFORMED,

    /** Writes no data. */
    NONE,
}
