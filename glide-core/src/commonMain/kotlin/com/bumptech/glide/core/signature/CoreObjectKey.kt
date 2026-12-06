package com.bumptech.glide.core.signature

import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.KeyDigest

/**
 * Wraps an arbitrary object, delegating [equals] and [hashCode] to it and writing the UTF-8 bytes
 * of its [toString] representation into the disk cache key digest.
 */
public class CoreObjectKey(private val obj: Any) : CoreKey {
    override fun updateDiskCacheKey(digest: KeyDigest) {
        digest.updateUtf8(obj.toString())
    }

    override fun equals(other: Any?): Boolean = other is CoreObjectKey && obj == other.obj

    override fun hashCode(): Int = obj.hashCode()

    override fun toString(): String = "CoreObjectKey{object=$obj}"
}
