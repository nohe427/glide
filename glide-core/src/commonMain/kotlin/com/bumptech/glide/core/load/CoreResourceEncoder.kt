package com.bumptech.glide.core.load

import com.bumptech.glide.core.load.engine.CoreResource

/**
 * Multiplatform interface for writing a decoded [CoreResource] to a persistent sink (such as a disk
 * cache entry).
 *
 * @param T The type of data wrapped by the resource.
 */
public interface CoreResourceEncoder<T : Any> : CoreEncoder<CoreResource<T>> {
    /** Returns the [CoreEncodeStrategy] describing how this encoder writes resources to disk. */
    public fun getEncodeStrategy(options: CoreOptions): CoreEncodeStrategy
}
