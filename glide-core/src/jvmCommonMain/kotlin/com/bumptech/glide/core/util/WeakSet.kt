package com.bumptech.glide.core.util

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import java.util.WeakHashMap

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
public actual class WeakSet<T : Any> actual constructor() {
    private val lock = ReentrantLock()
    private val map = WeakHashMap<T, Boolean>()

    public actual fun add(element: T): Boolean = lock.withLock { map.put(element, true) == null }

    public actual fun remove(element: T): Boolean = lock.withLock { map.remove(element) != null }

    public actual fun contains(element: T): Boolean = lock.withLock { map.containsKey(element) }

    public actual fun clear() {
        lock.withLock { map.clear() }
    }

    public actual fun snapshot(): List<T> =
        lock.withLock {
            val result = ArrayList<T>(map.size)
            for (item in map.keys) {
                result.add(item)
            }
            result
        }

    public actual val size: Int
        get() = lock.withLock { map.size }

    public actual fun isEmpty(): Boolean = lock.withLock { map.isEmpty() }
}
