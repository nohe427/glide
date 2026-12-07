package com.bumptech.glide.core.load.engine

import platform.darwin.dispatch_async
import platform.darwin.dispatch_queue_create

/**
 * Headless-safe Apple [MainFrameScheduler] backed by a dedicated serial GCD queue.
 *
 * Mirrors `JvmMainFrameScheduler`'s single-thread daemon executor: preserves strict FIFO ordering
 * and guarantees strictly asynchronous off-stack execution (`b/145519760`) without depending on
 * `NSRunLoop.mainRunLoop` being pumped (which blocks indefinitely inside Kotlin/Native test runners
 * and CLI/background processes). All default callers (`CoreResourceRecycler` / `CGImageRelease`,
 * `PreloadCoreTarget`) are thread-safe; UI integrations needing main-queue execution can supply a
 * custom `MainFrameScheduler` via `GlideCore.Builder.mainFrameScheduler`.
 */
private object AppleMainFrameScheduler : MainFrameScheduler {
    private val serialQueue =
        dispatch_queue_create("com.bumptech.glide.core.main-frame-scheduler", null)

    override fun scheduleNextFrame(action: () -> Unit) {
        dispatch_async(serialQueue) { action() }
    }
}

public actual fun createDefaultMainFrameScheduler(): MainFrameScheduler = AppleMainFrameScheduler
