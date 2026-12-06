package com.bumptech.glide.core.load.engine

/**
 * Optional interface implemented by [CoreResource]s that can perform eager background
 * initialization before being delivered to callbacks.
 */
public interface CoreInitializable {
    /** Called on a background dispatcher before delivering the resource to consumers. */
    public fun initialize()
}
