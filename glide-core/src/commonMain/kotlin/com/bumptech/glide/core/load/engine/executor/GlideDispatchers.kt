package com.bumptech.glide.core.load.engine.executor

import com.bumptech.glide.core.CorePriority
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal expect fun defaultIoDispatcher(): CoroutineDispatcher

/**
 * Multiplatform coroutine dispatchers and [PriorityGate] concurrency limiters mirroring Glide's
 * disk cache, source, unlimited source, and animation executor pools.
 *
 * @param diskDispatcher Dispatcher used for disk cache read/write and disk decode jobs.
 * @param sourceDispatcher Dispatcher used for bounded source fetch and decode jobs.
 * @param sourceUnlimitedDispatcher Dispatcher used for unbounded source jobs.
 * @param animationDispatcher Dispatcher used for animation frame decoding.
 * @param diskConcurrency Maximum concurrent disk jobs allowed through [diskGate].
 * @param sourceConcurrency Maximum concurrent source jobs allowed through [sourceGate].
 * @param animationConcurrency Maximum concurrent animation jobs allowed through [animationGate].
 */
public class GlideDispatchers(
    public val diskDispatcher: CoroutineDispatcher,
    public val sourceDispatcher: CoroutineDispatcher,
    public val sourceUnlimitedDispatcher: CoroutineDispatcher,
    public val animationDispatcher: CoroutineDispatcher,
    diskConcurrency: Int = DEFAULT_DISK_CONCURRENCY,
    sourceConcurrency: Int = DEFAULT_SOURCE_CONCURRENCY,
    animationConcurrency: Int = DEFAULT_ANIMATION_CONCURRENCY,
) {
    /** Priority concurrency gate for disk cache jobs. */
    public val diskGate: PriorityGate = PriorityGate(diskConcurrency)

    /** Priority concurrency gate for bounded source jobs. */
    public val sourceGate: PriorityGate = PriorityGate(sourceConcurrency)

    /** Priority concurrency gate for animation jobs. */
    public val animationGate: PriorityGate = PriorityGate(animationConcurrency)

    /** Executes [block] on [diskDispatcher] under [diskGate] ordered by [priority]. */
    public suspend fun <T> withDisk(
        priority: CorePriority = CorePriority.NORMAL,
        block: suspend () -> T,
    ): T = diskGate.withPermit(priority) { withContext(diskDispatcher) { block() } }

    /** Executes [block] on [sourceDispatcher] under [sourceGate] ordered by [priority]. */
    public suspend fun <T> withSource(
        priority: CorePriority = CorePriority.NORMAL,
        block: suspend () -> T,
    ): T = sourceGate.withPermit(priority) { withContext(sourceDispatcher) { block() } }

    /** Executes [block] on [sourceUnlimitedDispatcher] without a concurrency gate. */
    public suspend fun <T> withUnlimitedSource(block: suspend () -> T): T =
        withContext(sourceUnlimitedDispatcher) { block() }

    /** Executes [block] on [animationDispatcher] under [animationGate] ordered by [priority]. */
    public suspend fun <T> withAnimation(
        priority: CorePriority = CorePriority.NORMAL,
        block: suspend () -> T,
    ): T = animationGate.withPermit(priority) { withContext(animationDispatcher) { block() } }

    public companion object {
        /**
         * Default disk concurrency matching `GlideExecutor.DEFAULT_DISK_CACHE_EXECUTOR_THREADS`.
         */
        public const val DEFAULT_DISK_CONCURRENCY: Int = 1

        /** Default source concurrency matching `GlideExecutor.MAXIMUM_AUTOMATIC_THREAD_COUNT`. */
        public const val DEFAULT_SOURCE_CONCURRENCY: Int = 4

        /** Default animation concurrency matching `GlideExecutor` on 4+ core devices. */
        public const val DEFAULT_ANIMATION_CONCURRENCY: Int = 2

        /** Creates a [GlideDispatchers] backed by the platform's default dispatchers. */
        public fun default(
            diskConcurrency: Int = DEFAULT_DISK_CONCURRENCY,
            sourceConcurrency: Int = DEFAULT_SOURCE_CONCURRENCY,
            animationConcurrency: Int = DEFAULT_ANIMATION_CONCURRENCY,
        ): GlideDispatchers {
            val io = defaultIoDispatcher()
            return GlideDispatchers(
                diskDispatcher = io,
                sourceDispatcher = io,
                sourceUnlimitedDispatcher = io,
                animationDispatcher = Dispatchers.Default,
                diskConcurrency = diskConcurrency,
                sourceConcurrency = sourceConcurrency,
                animationConcurrency = animationConcurrency,
            )
        }
    }
}
