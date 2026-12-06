package com.bumptech.glide.core.concurrent

import java.util.concurrent.locks.ReentrantLock as JvmReentrantLock

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
public actual class ReentrantLock actual constructor() {
    private val delegate = JvmReentrantLock()

    public actual fun lock() {
        delegate.lock()
    }

    public actual fun unlock() {
        delegate.unlock()
    }
}
