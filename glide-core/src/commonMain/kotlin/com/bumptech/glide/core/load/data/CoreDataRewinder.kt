package com.bumptech.glide.core.load.data

import kotlin.reflect.KClass

/**
 * Rewinds stream-like data back to the beginning between header inspection and decoding passes.
 *
 * @param T The type of data wrapped by this rewinder.
 */
public interface CoreDataRewinder<T : Any> {
    /**
     * Factory for creating [CoreDataRewinder] instances for a specific data type [T].
     *
     * @param T The type of data wrapped by rewinders produced by this factory.
     */
    public interface Factory<T : Any> {
        /** Creates a new [CoreDataRewinder] wrapping [data]. */
        public fun build(data: T): CoreDataRewinder<T>

        /** Returns the [KClass] of data handled by this factory. */
        public val dataClass: KClass<T>
    }

    /** Rewinds the wrapped data to the beginning and returns it. */
    public fun rewindAndGet(): T

    /**
     * Cleans up any temporary buffers owned by this rewinder without closing the underlying data.
     */
    public fun cleanup()
}
