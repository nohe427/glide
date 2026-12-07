package com.bumptech.glide.core.load.engine

/**
 * Platform scheduler that posts deferred cleanup work (such as [CoreResourceRecycler] eviction
 * recycles) onto a future main-loop or event-loop turn.
 *
 * **Critical invariant (`b/145519760`):** [scheduleNextFrame] MUST always post asynchronously and
 * MUST NEVER execute [action] synchronously inline on the calling stack.
 */
public fun interface MainFrameScheduler {
    /** Posts [action] to execute asynchronously on a future loop/frame turn. */
    public fun scheduleNextFrame(action: () -> Unit)
}

/**
 * Returns the platform's default asynchronous [MainFrameScheduler]:
 * - Android: `Handler(Looper.getMainLooper()).post` (with an asynchronous daemon fallback when
 *   running in unmocked JVM host unit tests).
 * - JVM: dedicated single-thread daemon executor.
 * - Apple: dedicated serial GCD queue (`dispatch_queue_create`).
 * - WasmJs: `setTimeout(action, 0)`.
 */
public expect fun createDefaultMainFrameScheduler(): MainFrameScheduler
