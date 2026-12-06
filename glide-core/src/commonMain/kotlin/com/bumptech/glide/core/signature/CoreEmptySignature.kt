package com.bumptech.glide.core.signature

import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.KeyDigest

/** An empty signature key that contributes no bytes to disk cache keys. */
public object CoreEmptySignature : CoreKey {
    /** Returns the singleton [CoreEmptySignature] instance. */
    public fun obtain(): CoreEmptySignature = this

    override fun updateDiskCacheKey(digest: KeyDigest) {
        // Empty signature contributes no bytes.
    }

    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = 0

    override fun toString(): String = "CoreEmptySignature"
}
