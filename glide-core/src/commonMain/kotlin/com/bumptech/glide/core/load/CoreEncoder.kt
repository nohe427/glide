package com.bumptech.glide.core.load

import okio.BufferedSink

/**
 * Multiplatform interface for writing source data to a persistent sink (such as a disk cache
 * entry).
 *
 * @param T The type of data to encode.
 */
public interface CoreEncoder<T : Any> {
    /**
     * Writes [data] to [sink] using [options] and returns `true` if the write succeeded and should
     * be committed.
     */
    public fun encode(data: T, sink: BufferedSink, options: CoreOptions): Boolean
}
