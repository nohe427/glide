package com.bumptech.glide.core.load.engine.executor

import java.util.concurrent.ExecutorService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher

internal actual fun defaultIoDispatcher(): CoroutineDispatcher = Dispatchers.IO

/**
 * Creates a [GlideDispatchers] instance wrapping JVM [ExecutorService] instances (such as Glide's
 * Android `GlideExecutor` pools) via [asCoroutineDispatcher].
 */
public fun GlideDispatchers.Companion.fromExecutors(
    disk: ExecutorService,
    source: ExecutorService,
    sourceUnlimited: ExecutorService,
    animation: ExecutorService,
    diskConcurrency: Int = GlideDispatchers.DEFAULT_DISK_CONCURRENCY,
    sourceConcurrency: Int = GlideDispatchers.DEFAULT_SOURCE_CONCURRENCY,
    animationConcurrency: Int = GlideDispatchers.DEFAULT_ANIMATION_CONCURRENCY,
): GlideDispatchers =
    GlideDispatchers(
        diskDispatcher = disk.asCoroutineDispatcher(),
        sourceDispatcher = source.asCoroutineDispatcher(),
        sourceUnlimitedDispatcher = sourceUnlimited.asCoroutineDispatcher(),
        animationDispatcher = animation.asCoroutineDispatcher(),
        diskConcurrency = diskConcurrency,
        sourceConcurrency = sourceConcurrency,
        animationConcurrency = animationConcurrency,
    )
