package com.bumptech.glide.core.request

import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.request.target.CoreTarget

/**
 * Callback for monitoring the status of a resource load into a [CoreTarget].
 *
 * @param R The type of resource being loaded.
 */
public interface CoreRequestListener<R> {
    /**
     * Called when an exception occurs during a load, immediately before [CoreTarget.onLoadFailed].
     *
     * @param e The optional [CoreGlideException] describing why the load failed.
     * @param model The model that failed to load, or `null` if a null model was requested.
     * @param target The target the resource was being loaded into.
     * @param isFirstResource `true` if no other resource has yet been set for this request.
     * @return `true` to prevent [CoreTarget.onLoadFailed] from being called on [target], or `false`
     *   to allow [CoreTarget.onLoadFailed] to run.
     */
    public fun onLoadFailed(
        e: CoreGlideException?,
        model: Any?,
        target: CoreTarget<R, *>,
        isFirstResource: Boolean,
    ): Boolean

    /**
     * Called when a load completes successfully, immediately before [CoreTarget.onResourceReady].
     *
     * @param resource The non-null loaded resource.
     * @param model The non-null model that produced [resource].
     * @param target The target the resource was loaded into.
     * @param dataSource The [CoreDataSource] from which [resource] was obtained.
     * @param isFirstResource `true` if this is the first resource delivered to [target].
     * @return `true` to prevent [CoreTarget.onResourceReady] from being called on [target], or
     *   `false` to allow [CoreTarget.onResourceReady] to run.
     */
    public fun onResourceReady(
        resource: R,
        model: Any,
        target: CoreTarget<R, *>,
        dataSource: CoreDataSource,
        isFirstResource: Boolean,
    ): Boolean
}

/**
 * Extension of [CoreRequestListener] exposing request-start notifications and alternate-cache-key
 * metadata.
 *
 * @param R The type of resource being loaded.
 */
public interface CoreExperimentalRequestListener<R> : CoreRequestListener<R> {
    /** Called when a request begins loading [model]. */
    public fun onRequestStarted(model: Any?) {}

    /**
     * Equivalent to [CoreRequestListener.onResourceReady] with an additional [isAlternateCacheKey]
     * flag indicating whether data came from disk cache via an alternate cache key.
     */
    public fun onResourceReady(
        resource: R,
        model: Any,
        target: CoreTarget<R, *>,
        dataSource: CoreDataSource,
        isFirstResource: Boolean,
        isAlternateCacheKey: Boolean,
    ): Boolean = false
}
