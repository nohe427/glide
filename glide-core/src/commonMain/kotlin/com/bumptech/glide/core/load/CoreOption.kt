package com.bumptech.glide.core.load

import kotlin.concurrent.Volatile

/**
 * Defines a component option with an optional default value and optional contribution to resource
 * disk cache keys.
 *
 * @param T The non-null value type for this option.
 */
public class CoreOption<T : Any>
private constructor(
    private val key: String,
    /** Returns the default value used if no explicit value is set, or `null`. */
    public val defaultValue: T?,
    private val cacheKeyUpdater: CacheKeyUpdater<T>,
) {
    @Volatile private var keyBytes: ByteArray? = null

    init {
        require(key.isNotBlank()) { "Option key must not be blank" }
    }

    /** Updates [digest] with [value] using this option's [CacheKeyUpdater]. */
    public fun update(value: T, digest: KeyDigest) {
        cacheKeyUpdater.update(getKeyBytes(), value, digest)
    }

    private fun getKeyBytes(): ByteArray {
        var bytes = keyBytes
        if (bytes == null) {
            bytes = key.encodeToByteArray()
            keyBytes = bytes
        }
        return bytes
    }

    override fun equals(other: Any?): Boolean = other is CoreOption<*> && key == other.key

    override fun hashCode(): Int = key.hashCode()

    override fun toString(): String = "CoreOption{key='$key'}"

    /** Updates a [KeyDigest] with the option key bytes and value for disk cache key generation. */
    public fun interface CacheKeyUpdater<T : Any> {
        /**
         * Updates [digest] with [keyBytes] and [value].
         *
         * @param keyBytes UTF-8 bytes of the option's key string.
         * @param value The option's configured value.
         * @param digest The target digest.
         */
        public fun update(keyBytes: ByteArray, value: T, digest: KeyDigest)
    }

    public companion object {
        private val EMPTY_UPDATER: CacheKeyUpdater<Any> = CacheKeyUpdater { _, _, _ ->
            // Memory-only option does not contribute to disk cache keys.
        }

        @Suppress("UNCHECKED_CAST")
        private fun <T : Any> emptyUpdater(): CacheKeyUpdater<T> =
            EMPTY_UPDATER as CacheKeyUpdater<T>

        /** Creates an option that affects memory cache keys only, with a `null` default value. */
        public fun <T : Any> memory(key: String): CoreOption<T> =
            CoreOption(key, null, emptyUpdater())

        /** Creates an option that affects memory cache keys only, with [defaultValue]. */
        public fun <T : Any> memory(key: String, defaultValue: T): CoreOption<T> =
            CoreOption(key, defaultValue, emptyUpdater())

        /**
         * Creates an option that contributes to disk cache keys via [cacheKeyUpdater], with a
         * `null` default value.
         */
        public fun <T : Any> disk(key: String, cacheKeyUpdater: CacheKeyUpdater<T>): CoreOption<T> =
            CoreOption(key, null, cacheKeyUpdater)

        /**
         * Creates an option that contributes to disk cache keys via [cacheKeyUpdater], with
         * [defaultValue].
         */
        public fun <T : Any> disk(
            key: String,
            defaultValue: T?,
            cacheKeyUpdater: CacheKeyUpdater<T>,
        ): CoreOption<T> = CoreOption(key, defaultValue, cacheKeyUpdater)
    }
}
