package com.bumptech.glide.core.load

import com.bumptech.glide.core.load.engine.CoreResource

/**
 * Performs a cacheable transformation on a [CoreResource].
 *
 * Implementations must implement [equals], [hashCode], and [updateDiskCacheKey] so transformed
 * resources are uniquely identified in memory and disk caches.
 *
 * @param T The type of resource being transformed.
 */
public interface CoreTransformation<T : Any> : CoreKey {
    /**
     * Transforms [resource] for target dimensions [outWidth] and [outHeight] and returns the
     * resulting [CoreResource].
     */
    public fun transform(resource: CoreResource<T>, outWidth: Int, outHeight: Int): CoreResource<T>
}
