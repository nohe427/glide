@file:OptIn(ExperimentalAtomicApi::class)

package com.bumptech.glide.core.concurrent

import kotlin.concurrent.atomics.AtomicBoolean as StdAtomicBoolean
import kotlin.concurrent.atomics.AtomicInt as StdAtomicInt
import kotlin.concurrent.atomics.AtomicLong as StdAtomicLong
import kotlin.concurrent.atomics.AtomicReference as StdAtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.decrementAndFetch
import kotlin.concurrent.atomics.fetchAndDecrement
import kotlin.concurrent.atomics.fetchAndIncrement
import kotlin.concurrent.atomics.incrementAndFetch

/**
 * Multiplatform atomic [Int] wrapper backed by `kotlin.concurrent.atomics.AtomicInt`.
 *
 * Isolates the standard library's experimental opt-in so callers have a stable public API.
 */
public class AtomicInt(initialValue: Int = 0) {
    private val delegate = StdAtomicInt(initialValue)

    /** Atomically loads or stores the current value. */
    public var value: Int
        get() = delegate.load()
        set(newValue) {
            delegate.store(newValue)
        }

    /** Atomically sets the value to [newValue] and returns the old value. */
    public fun getAndSet(newValue: Int): Int = delegate.exchange(newValue)

    /**
     * Atomically sets the value to [newValue] if the current value equals [expected].
     *
     * @return `true` if successful.
     */
    public fun compareAndSet(expected: Int, newValue: Int): Boolean =
        delegate.compareAndSet(expected, newValue)

    /** Atomically increments by one and returns the updated value. */
    public fun incrementAndGet(): Int = delegate.incrementAndFetch()

    /** Atomically increments by one and returns the previous value. */
    public fun getAndIncrement(): Int = delegate.fetchAndIncrement()

    /** Atomically decrements by one and returns the updated value. */
    public fun decrementAndGet(): Int = delegate.decrementAndFetch()

    /** Atomically decrements by one and returns the previous value. */
    public fun getAndDecrement(): Int = delegate.fetchAndDecrement()

    /** Atomically adds [delta] and returns the updated value. */
    public fun addAndGet(delta: Int): Int = delegate.addAndFetch(delta)

    /** Atomically adds [delta] and returns the previous value. */
    public fun getAndAdd(delta: Int): Int = delegate.fetchAndAdd(delta)
}

/**
 * Multiplatform atomic [Long] wrapper backed by `kotlin.concurrent.atomics.AtomicLong`.
 *
 * Isolates the standard library's experimental opt-in so callers have a stable public API.
 */
public class AtomicLong(initialValue: Long = 0L) {
    private val delegate = StdAtomicLong(initialValue)

    /** Atomically loads or stores the current value. */
    public var value: Long
        get() = delegate.load()
        set(newValue) {
            delegate.store(newValue)
        }

    /** Atomically sets the value to [newValue] and returns the old value. */
    public fun getAndSet(newValue: Long): Long = delegate.exchange(newValue)

    /**
     * Atomically sets the value to [newValue] if the current value equals [expected].
     *
     * @return `true` if successful.
     */
    public fun compareAndSet(expected: Long, newValue: Long): Boolean =
        delegate.compareAndSet(expected, newValue)

    /** Atomically increments by one and returns the updated value. */
    public fun incrementAndGet(): Long = delegate.incrementAndFetch()

    /** Atomically increments by one and returns the previous value. */
    public fun getAndIncrement(): Long = delegate.fetchAndIncrement()

    /** Atomically decrements by one and returns the updated value. */
    public fun decrementAndGet(): Long = delegate.decrementAndFetch()

    /** Atomically decrements by one and returns the previous value. */
    public fun getAndDecrement(): Long = delegate.fetchAndDecrement()

    /** Atomically adds [delta] and returns the updated value. */
    public fun addAndGet(delta: Long): Long = delegate.addAndFetch(delta)

    /** Atomically adds [delta] and returns the previous value. */
    public fun getAndAdd(delta: Long): Long = delegate.fetchAndAdd(delta)
}

/**
 * Multiplatform atomic [Boolean] wrapper backed by `kotlin.concurrent.atomics.AtomicBoolean`.
 *
 * Isolates the standard library's experimental opt-in so callers have a stable public API.
 */
public class AtomicBoolean(initialValue: Boolean = false) {
    private val delegate = StdAtomicBoolean(initialValue)

    /** Atomically loads or stores the current value. */
    public var value: Boolean
        get() = delegate.load()
        set(newValue) {
            delegate.store(newValue)
        }

    /** Atomically sets the value to [newValue] and returns the old value. */
    public fun getAndSet(newValue: Boolean): Boolean = delegate.exchange(newValue)

    /**
     * Atomically sets the value to [newValue] if the current value equals [expected].
     *
     * @return `true` if successful.
     */
    public fun compareAndSet(expected: Boolean, newValue: Boolean): Boolean =
        delegate.compareAndSet(expected, newValue)
}

/**
 * Multiplatform atomic object reference wrapper backed by
 * `kotlin.concurrent.atomics.AtomicReference`.
 *
 * Isolates the standard library's experimental opt-in so callers have a stable public API.
 */
public class AtomicRef<T>(initialValue: T) {
    private val delegate = StdAtomicReference(initialValue)

    /** Atomically loads or stores the current reference. */
    public var value: T
        get() = delegate.load()
        set(newValue) {
            delegate.store(newValue)
        }

    /** Atomically sets the reference to [newValue] and returns the old reference. */
    public fun getAndSet(newValue: T): T = delegate.exchange(newValue)

    /**
     * Atomically sets the reference to [newValue] if the current reference is identical to
     * [expected].
     *
     * @return `true` if successful.
     */
    public fun compareAndSet(expected: T, newValue: T): Boolean =
        delegate.compareAndSet(expected, newValue)
}
