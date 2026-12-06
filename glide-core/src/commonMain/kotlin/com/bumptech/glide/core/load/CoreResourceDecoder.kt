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

/**
 * Suspending [CoreResourceDecoder] specialization for asynchronous platform decoders (such as
 * browser WebAssembly `createImageBitmap`) that cannot block the event loop synchronously.
 *
 * [com.bumptech.glide.core.load.engine.CoreDecodeJob] invokes [decodeSuspending] directly inside
 * its structured coroutine pipeline while preserving full cancellation propagation.
 *
 * @param T The type of input data to decode from.
 * @param Z The type of decoded resource.
 */
public interface CoreSuspendResourceDecoder<T : Any, Z : Any> : CoreResourceDecoder<T, Z> {
    override fun decode(
        source: T,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<Z>? {
        throw UnsupportedOperationException(
            "Asynchronous decoder ${this::class.simpleName ?: "CoreSuspendResourceDecoder"} " +
                "requires suspend decoding via decodeSuspending()."
        )
    }

    /**
     * Suspends while decoding a [CoreResource] from [source] using target dimension hints [width]
     * and [height] and [options], or returns `null` if no resource could be decoded.
     */
    public suspend fun decodeSuspending(
        source: T,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<Z>?
}
