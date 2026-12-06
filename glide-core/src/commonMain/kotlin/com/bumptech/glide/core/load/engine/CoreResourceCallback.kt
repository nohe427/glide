package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.load.CoreDataSource

/**
 * Callback notified by [CoreEngine] / [CoreEngineJob] when a resource load succeeds or fails.
 *
 * Implementations expose their per-request [lock] so [CoreEngineJob] can enforce Glide's strict
 * lock ordering (`callback.lock -> engineJobLock`, `b/136032534`) during delivery.
 */
public interface CoreResourceCallback {
    /**
     * Called when [resource] is ready from [dataSource].
     *
     * @param isLoadedFromAlternateCacheKey `true` if loaded using an alternate cache key rather
     *   than the primary source key.
     */
    public fun onResourceReady(
        resource: CoreResource<*>,
        dataSource: CoreDataSource,
        isLoadedFromAlternateCacheKey: Boolean,
    )

    /** Called when the load fails across all viable stages with [e]. */
    public fun onLoadFailed(e: CoreGlideException)

    /** Per-request lock acquired before [CoreEngineJob]'s lock when delivering callbacks. */
    public val lock: ReentrantLock
}

/**
 * Dispatches [CoreEngineJob] callback delivery actions (for example onto the UI/main thread or
 * directly on the completing thread).
 */
public fun interface CoreCallbackExecutor {
    /** Schedules or executes [action]. */
    public fun execute(action: () -> Unit)

    public companion object {
        /** Executes callback actions synchronously on the calling thread. */
        public val DIRECT: CoreCallbackExecutor = CoreCallbackExecutor { action -> action() }

        /** Adapts a [MainFrameScheduler] into an asynchronous [CoreCallbackExecutor]. */
        public fun fromMainFrameScheduler(scheduler: MainFrameScheduler): CoreCallbackExecutor =
            CoreCallbackExecutor { action ->
                scheduler.scheduleNextFrame(action)
            }
    }
}
