package com.bumptech.glide.core.load.resource

import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.KeyDigest
import com.bumptech.glide.core.load.engine.CoreResource

/**
 * A no-op [CoreTransformation] that always returns the input resource unmodified.
 *
 * @param T The type of resource passed through unchanged.
 */
public class CoreUnitTransformation<T : Any> private constructor() : CoreTransformation<T> {
    override fun transform(
        resource: CoreResource<T>,
        outWidth: Int,
        outHeight: Int,
    ): CoreResource<T> = resource

    override fun updateDiskCacheKey(digest: KeyDigest) {
        // No-op: identity transformation adds no bytes to the disk cache key.
    }

    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = HASH_CODE

    public companion object {
        private const val HASH_CODE = 1
        private val INSTANCE: CoreUnitTransformation<Any> = CoreUnitTransformation()

        /** Returns the singleton [CoreUnitTransformation] for type [T]. */
        @Suppress("UNCHECKED_CAST")
        public fun <T : Any> get(): CoreUnitTransformation<T> =
            INSTANCE as CoreUnitTransformation<T>
    }
}
