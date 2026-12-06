package com.bumptech.glide.core.concurrent

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
public actual class ReentrantLock actual constructor() {
    public actual fun lock() {
        // WasmJs is single-threaded; no-op lock.
    }

    public actual fun unlock() {
        // WasmJs is single-threaded; no-op lock.
    }
}
