package com.bumptech.glide.core.load

import com.bumptech.glide.core.util.CachedHashCodeMap

/** A set of [CoreOption] values to apply to in-memory and disk cache keys. */
public class CoreOptions : CoreKey {
    private val values: CachedHashCodeMap<CoreOption<*>, Any> = CachedHashCodeMap()

    /** Copies all option mappings from [other] into this instance. */
    public fun putAll(other: CoreOptions) {
        values.putAll(other.values)
    }

    /** Associates [value] with [option] and returns this instance for chaining. */
    public fun <T : Any> set(option: CoreOption<T>, value: T): CoreOptions {
        values[option] = value
        return this
    }

    /** Removes any explicit mapping for [option] and returns this instance for chaining. */
    public fun remove(option: CoreOption<*>): CoreOptions {
        values.remove(option)
        return this
    }

    /** Returns the value explicitly set for [option], or [CoreOption.defaultValue] if unset. */
    @Suppress("UNCHECKED_CAST")
    public fun <T : Any> get(option: CoreOption<T>): T? =
        if (values.containsKey(option)) values[option] as T else option.defaultValue

    override fun equals(other: Any?): Boolean = other is CoreOptions && values == other.values

    override fun hashCode(): Int = values.hashCode()

    override fun updateDiskCacheKey(digest: KeyDigest) {
        for (i in 0 until values.size) {
            updateOption(values.keyAt(i), values.valueAt(i), digest)
        }
    }

    override fun toString(): String = "CoreOptions{values=$values}"

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> updateOption(option: CoreOption<T>, value: Any, digest: KeyDigest) {
        option.update(value as T, digest)
    }
}
