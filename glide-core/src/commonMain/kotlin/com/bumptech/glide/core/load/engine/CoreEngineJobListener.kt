package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.load.CoreKey

/**
 * Listener notified by [CoreEngineJob] when an in-flight load completes (with a resource or
 * failure) or is cancelled.
 */
public interface CoreEngineJobListener {
    /**
     * Called when [engineJob] completes for [key]; [resource] is `null` if the load failed with an
     * exception.
     */
    public fun onEngineJobComplete(
        engineJob: CoreEngineJob<*>,
        key: CoreKey,
        resource: CoreEngineResource<*>?,
    )

    /** Called when [engineJob] is cancelled for [key] before completion. */
    public fun onEngineJobCancelled(engineJob: CoreEngineJob<*>, key: CoreKey)
}
