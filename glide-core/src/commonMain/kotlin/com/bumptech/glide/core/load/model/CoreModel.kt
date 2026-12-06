package com.bumptech.glide.core.load.model

/**
 * Optional interface that model types can implement to control request equivalence independently of
 * [equals] and [hashCode].
 *
 * If [isEquivalentTo] returns `true` for [other], [equals] must also return `true` and both objects
 * must share the same [hashCode]. However, two equal models may still return `false` from
 * [isEquivalentTo] when they load the same image through different mechanisms.
 */
public interface CoreModel {
    /** Returns `true` if this model produces the same image using the same mechanism as [other]. */
    public fun isEquivalentTo(other: Any?): Boolean
}
