package com.bumptech.glide.core.concurrent

/**
 * Re-entrant mutual exclusion lock safe across all Kotlin Multiplatform targets.
 *
 * On JVM and Android this delegates to `java.util.concurrent.locks.ReentrantLock`; on Apple
 * platforms it delegates to `platform.Foundation.NSRecursiveLock`; on single-threaded WasmJs it is
 * a zero-overhead no-op.
 */
@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
public expect class ReentrantLock() {
    /** Acquires the lock, incrementing the hold count if already held by the current thread. */
    public fun lock()

    /** Releases the lock, decrementing the hold count. */
    public fun unlock()
}

/** Executes [block] while holding this [ReentrantLock], releasing the lock in a `finally` block. */
public inline fun <T> ReentrantLock.withLock(block: () -> T): T {
    lock()
    try {
        return block()
    } finally {
        unlock()
    }
}
