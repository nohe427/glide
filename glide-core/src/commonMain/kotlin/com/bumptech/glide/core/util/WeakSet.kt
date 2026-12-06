package com.bumptech.glide.core.util

/**
 * Multiplatform set holding weak references to elements of type [T] so tracked objects (such as
 * active requests or targets) can be reclaimed by the platform garbage collector without leaking.
 *
 * Platform implementations:
 * - `jvmCommonMain` (JVM & Android): `WeakHashMap`-backed set guarded by `ReentrantLock`.
 * - `appleMain` (iOS & macOS): `kotlin.native.ref.WeakReference` list guarded by `ReentrantLock`
 *   with dead-reference compaction on operations.
 * - `wasmJsMain` (WasmJs): JS `WeakRef` list with dead-reference compaction on operations.
 */
@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
public expect class WeakSet<T : Any>() {
    /** Adds [element] to this set; returns `true` if [element] was not already present. */
    public fun add(element: T): Boolean

    /** Removes [element] from this set; returns `true` if [element] was present. */
    public fun remove(element: T): Boolean

    /** Returns `true` if [element] is currently live in this set. */
    public fun contains(element: T): Boolean

    /** Removes all elements from this set. */
    public fun clear()

    /**
     * Returns an immutable point-in-time snapshot of all live elements currently in this set, safe
     * to iterate while mutating the set (`#303`, `#322`, `#2262`).
     */
    public fun snapshot(): List<T>

    /** Returns the number of currently live elements in this set. */
    public val size: Int

    /** Returns `true` if this set contains no live elements. */
    public fun isEmpty(): Boolean
}
