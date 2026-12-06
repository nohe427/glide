package com.bumptech.glide.core.util

import kotlin.reflect.KClass

/**
 * Mutable composite key of two or three [KClass] tokens for hashed cache lookups without per-lookup
 * allocations.
 */
public class CoreMultiClassKey {
    private var first: KClass<*>? = null
    private var second: KClass<*>? = null
    private var third: KClass<*>? = null

    /** Creates an empty [CoreMultiClassKey] that must be populated via [set] before hashing. */
    public constructor()

    /** Creates a [CoreMultiClassKey] for [first] and [second]. */
    public constructor(first: KClass<*>, second: KClass<*>) {
        set(first, second, null)
    }

    /** Creates a [CoreMultiClassKey] for [first], [second], and optional [third]. */
    public constructor(first: KClass<*>, second: KClass<*>, third: KClass<*>?) {
        set(first, second, third)
    }

    /** Updates this key in place with [first], [second], and optional [third]. */
    public fun set(first: KClass<*>, second: KClass<*>, third: KClass<*>? = null) {
        this.first = first
        this.second = second
        this.third = third
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CoreMultiClassKey) return false
        return first == other.first && second == other.second && third == other.third
    }

    override fun hashCode(): Int {
        var result = first?.hashCode() ?: 0
        result = HASH_MULTIPLIER * result + (second?.hashCode() ?: 0)
        result = HASH_MULTIPLIER * result + (third?.hashCode() ?: 0)
        return result
    }

    override fun toString(): String =
        "CoreMultiClassKey{first=$first, second=$second, third=$third}"

    private companion object {
        private const val HASH_MULTIPLIER = 31
    }
}
