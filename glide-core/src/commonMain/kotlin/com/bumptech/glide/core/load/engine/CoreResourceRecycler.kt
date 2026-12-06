package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock

/**
 * Safely recycles [CoreResource]s while preventing re-entrant recycle loops and synchronous
 * eviction deadlocks (`b/145519760`).
 *
 * When [forceNextFrame] is `true` or another recycle is already in progress, recycling is deferred
 * asynchronously through [mainFrameScheduler].
 */
public class CoreResourceRecycler(
    private val mainFrameScheduler: MainFrameScheduler = createDefaultMainFrameScheduler()
) {
    private val lock = ReentrantLock()
    private var isRecycling: Boolean = false

    /**
     * Recycles [resource], deferring asynchronously via [mainFrameScheduler] if [forceNextFrame] is
     * `true` or if a recycle operation is already active.
     */
    public fun recycle(resource: CoreResource<*>, forceNextFrame: Boolean = false) {
        val deferToNextFrame =
            lock.withLock {
                if (isRecycling || forceNextFrame) {
                    true
                } else {
                    isRecycling = true
                    false
                }
            }
        if (deferToNextFrame) {
            // If a resource has sub-resources or was evicted from cache under a lock (b/145519760),
            // posting to the next frame breaks re-entrant recycle / clear() deadlocks.
            mainFrameScheduler.scheduleNextFrame { resource.recycle() }
        } else {
            try {
                resource.recycle()
            } finally {
                lock.withLock { isRecycling = false }
            }
        }
    }
}
