package com.bumptech.glide.core.concurrent

import platform.Foundation.NSRecursiveLock

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
public actual class ReentrantLock actual constructor() {
    private val delegate = NSRecursiveLock()

    public actual fun lock() {
        delegate.lock()
    }

    public actual fun unlock() {
        delegate.unlock()
    }
}
