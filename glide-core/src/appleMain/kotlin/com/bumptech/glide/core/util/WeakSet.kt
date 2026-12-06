package com.bumptech.glide.core.util

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.WeakReference

@OptIn(ExperimentalNativeApi::class)
@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
public actual class WeakSet<T : Any> actual constructor() {
    private val lock = ReentrantLock()
    private val entries = ArrayList<WeakReference<T>>()

    public actual fun add(element: T): Boolean =
        lock.withLock {
            var alreadyPresent = false
            val iterator = entries.iterator()
            while (iterator.hasNext()) {
                val value = iterator.next().get()
                if (value == null) {
                    iterator.remove()
                } else if (value == element) {
                    alreadyPresent = true
                }
            }
            if (alreadyPresent) {
                false
            } else {
                entries.add(WeakReference(element))
                true
            }
        }

    public actual fun remove(element: T): Boolean =
        lock.withLock {
            var removed = false
            val iterator = entries.iterator()
            while (iterator.hasNext()) {
                val ref = iterator.next()
                val value = ref.get()
                if (value == null) {
                    iterator.remove()
                } else if (value == element) {
                    ref.clear()
                    iterator.remove()
                    removed = true
                }
            }
            removed
        }

    public actual fun contains(element: T): Boolean =
        lock.withLock {
            var found = false
            val iterator = entries.iterator()
            while (iterator.hasNext()) {
                val value = iterator.next().get()
                if (value == null) {
                    iterator.remove()
                } else if (value == element) {
                    found = true
                }
            }
            found
        }

    public actual fun clear() {
        lock.withLock {
            for (ref in entries) {
                ref.clear()
            }
            entries.clear()
        }
    }

    public actual fun snapshot(): List<T> =
        lock.withLock {
            val result = ArrayList<T>(entries.size)
            val iterator = entries.iterator()
            while (iterator.hasNext()) {
                val value = iterator.next().get()
                if (value == null) {
                    iterator.remove()
                } else {
                    result.add(value)
                }
            }
            result
        }

    public actual val size: Int
        get() =
            lock.withLock {
                compactLocked()
                entries.size
            }

    public actual fun isEmpty(): Boolean =
        lock.withLock {
            compactLocked()
            entries.isEmpty()
        }

    private fun compactLocked() {
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().get() == null) {
                iterator.remove()
            }
        }
    }
}
