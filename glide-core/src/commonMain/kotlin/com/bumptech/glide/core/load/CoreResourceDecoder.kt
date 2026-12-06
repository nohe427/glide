package com.bumptech.glide.core.load

import com.bumptech.glide.core.load.engine.CoreResource

/**
 * Multiplatform interface for decoding a resource of type [Z] from raw data of type [T].
 *
 * @param T The type of input data to decode from.
 * @param Z The type of decoded resource.
 */
public interface CoreResourceDecoder<T : Any, Z : Any> {
    /**
     * Returns `true` if this decoder is likely capable of decoding [source] with [options].
     *
     * Implementations should inspect headers quickly and avoid fully consuming [source].
     */
    public fun handles(source: T, options: CoreOptions): Boolean

    /**
     * Decodes a [CoreResource] from [source] using target dimension hints [width] and [height] and
     * [options], or returns `null` if no resource could be decoded.
     */
    public fun decode(source: T, width: Int, height: Int, options: CoreOptions): CoreResource<Z>?
}
