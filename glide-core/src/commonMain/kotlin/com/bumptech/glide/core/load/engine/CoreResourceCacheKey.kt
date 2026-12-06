package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.KeyDigest
import com.bumptech.glide.core.util.CoreLruCache
import com.bumptech.glide.core.util.stableTypeCacheKey
import kotlin.reflect.KClass

/**
 * Disk and memory cache key for a decoded, downsampled, and optionally transformed resource.
 *
 * [updateDiskCacheKey] writes fields in the exact byte order of Glide's `ResourceCacheKey`
 * (`signature`, `sourceKey`, big-endian `width` + `height`, optional `transformation`, `options`,
 * and UTF-8 bytes of [decodedResourceClass] via [stableTypeCacheKey]) so Android/JVM upgrades
 * maintain 100% disk-cache key compatibility with Glide 5.0.10.
 */
public class CoreResourceCacheKey(
    public val sourceKey: CoreKey,
    public val signature: CoreKey,
    public val width: Int,
    public val height: Int,
    public val transformation: CoreTransformation<*>?,
    public val decodedResourceClass: KClass<*>,
    public val options: CoreOptions,
) : CoreKey {
    override fun equals(other: Any?): Boolean {
        if (other !is CoreResourceCacheKey) return false
        return height == other.height &&
            width == other.width &&
            transformation == other.transformation &&
            decodedResourceClass == other.decodedResourceClass &&
            sourceKey == other.sourceKey &&
            signature == other.signature &&
            options == other.options
    }

    override fun hashCode(): Int {
        var result = sourceKey.hashCode()
        result = HASH_MULTIPLIER * result + signature.hashCode()
        result = HASH_MULTIPLIER * result + width
        result = HASH_MULTIPLIER * result + height
        if (transformation != null) {
            result = HASH_MULTIPLIER * result + transformation.hashCode()
        }
        result = HASH_MULTIPLIER * result + decodedResourceClass.hashCode()
        result = HASH_MULTIPLIER * result + options.hashCode()
        return result
    }

    override fun updateDiskCacheKey(digest: KeyDigest) {
        signature.updateDiskCacheKey(digest)
        sourceKey.updateDiskCacheKey(digest)
        digest.updateInt(width)
        digest.updateInt(height)
        transformation?.updateDiskCacheKey(digest)
        options.updateDiskCacheKey(digest)
        digest.update(getResourceClassBytes())
    }

    private fun getResourceClassBytes(): ByteArray {
        var result = RESOURCE_CLASS_BYTES.get(decodedResourceClass)
        if (result == null) {
            result = decodedResourceClass.stableTypeCacheKey().encodeToByteArray()
            RESOURCE_CLASS_BYTES.put(decodedResourceClass, result)
        }
        return result
    }

    override fun toString(): String =
        "CoreResourceCacheKey{" +
            "sourceKey=$sourceKey, " +
            "signature=$signature, " +
            "width=$width, " +
            "height=$height, " +
            "decodedResourceClass=$decodedResourceClass, " +
            "transformation='$transformation', " +
            "options=$options}"

    private companion object {
        private const val HASH_MULTIPLIER = 31
        private const val RESOURCE_CLASS_CACHE_MAX_SIZE = 50L
        private val RESOURCE_CLASS_BYTES =
            CoreLruCache<KClass<*>, ByteArray>(RESOURCE_CLASS_CACHE_MAX_SIZE)
    }
}
