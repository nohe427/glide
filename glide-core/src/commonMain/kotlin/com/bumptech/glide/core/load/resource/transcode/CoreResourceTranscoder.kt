package com.bumptech.glide.core.load.resource.transcode

import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.engine.CoreResource

/**
 * Transcodes a decoded [CoreResource] of type [Z] into a resource of type [R].
 *
 * @param Z The source resource type.
 * @param R The target transcoded resource type.
 */
public interface CoreResourceTranscoder<Z : Any, R : Any> {
    /** Transcodes [toTranscode] using [options] and returns the resulting resource, or `null`. */
    public fun transcode(toTranscode: CoreResource<Z>, options: CoreOptions): CoreResource<R>?
}
