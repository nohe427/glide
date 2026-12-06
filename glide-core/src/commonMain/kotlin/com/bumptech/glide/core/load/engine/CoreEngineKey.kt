package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.KeyDigest
import kotlin.reflect.KClass

/**
 * An in-memory-only cache key used to multiplex in-flight loads and index active/memory cache
 * entries.
 *
 * Matches Glide's `EngineKey` equality, hash-code computation, and disk-cache key prohibition.
 */
@Suppress("LongParameterList")
public class CoreEngineKey(
    public val model: Any,
    public val signature: CoreKey,
    public val width: Int,
    public val height: Int,
    public val resourceClass: KClass<*>,
    public val transcodeClass: KClass<*>,
    public val transformations: Map<KClass<*>, CoreTransformation<*>>,
    public val options: CoreOptions,
) : CoreKey {
    private var cachedHashCode: Int = 0

    override fun equals(other: Any?): Boolean {
        if (other !is CoreEngineKey) return false
        return model == other.model &&
            signature == other.signature &&
            height == other.height &&
            width == other.width &&
            transformations == other.transformations &&
            resourceClass == other.resourceClass &&
            transcodeClass == other.transcodeClass &&
            options == other.options
    }

    override fun hashCode(): Int {
        var result = cachedHashCode
        if (result == 0) {
            result = model.hashCode()
            result = HASH_MULTIPLIER * result + signature.hashCode()
            result = HASH_MULTIPLIER * result + width
            result = HASH_MULTIPLIER * result + height
            result = HASH_MULTIPLIER * result + transformations.hashCode()
            result = HASH_MULTIPLIER * result + resourceClass.hashCode()
            result = HASH_MULTIPLIER * result + transcodeClass.hashCode()
            result = HASH_MULTIPLIER * result + options.hashCode()
            cachedHashCode = result
        }
        return result
    }

    override fun updateDiskCacheKey(digest: KeyDigest) {
        throw UnsupportedOperationException("CoreEngineKey cannot be used as a disk cache key")
    }

    override fun toString(): String =
        "CoreEngineKey{" +
            "model=$model, " +
            "width=$width, " +
            "height=$height, " +
            "resourceClass=$resourceClass, " +
            "transcodeClass=$transcodeClass, " +
            "signature=$signature, " +
            "hashCode=$cachedHashCode, " +
            "transformations=$transformations, " +
            "options=$options}"

    private companion object {
        private const val HASH_MULTIPLIER = 31
    }
}
