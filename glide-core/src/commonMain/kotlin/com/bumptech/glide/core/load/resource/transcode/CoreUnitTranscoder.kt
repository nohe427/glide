package com.bumptech.glide.core.load.resource.transcode

import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.engine.CoreResource

/**
 * Identity [CoreResourceTranscoder] that returns the input resource unchanged.
 *
 * @param Z The resource type passed through unchanged.
 */
public class CoreUnitTranscoder<Z : Any> : CoreResourceTranscoder<Z, Z> {
    override fun transcode(toTranscode: CoreResource<Z>, options: CoreOptions): CoreResource<Z> =
        toTranscode

    public companion object {
        private val INSTANCE: CoreUnitTranscoder<Any> = CoreUnitTranscoder()

        /** Returns the singleton [CoreUnitTranscoder] typed for [Z]. */
        @Suppress("UNCHECKED_CAST")
        public fun <Z : Any> get(): CoreResourceTranscoder<Z, Z> =
            INSTANCE as CoreResourceTranscoder<Z, Z>
    }
}
