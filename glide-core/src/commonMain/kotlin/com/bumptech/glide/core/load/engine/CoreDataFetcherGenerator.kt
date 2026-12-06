package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.data.CoreDataFetcher
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Suspending generator that iterates over candidate [CoreDataFetcher]s for a decode stage (resource
 * cache, data cache, or original source).
 */
public interface CoreDataFetcherGenerator {
    /**
     * Advances to the next candidate [CoreDataFetcher] and returns its [FetchOutcome], or `null` if
     * all candidates in this generator have been exhausted.
     */
    public suspend fun fetchNext(): FetchOutcome?

    /** Signals cancellation to any currently active [CoreDataFetcher]. */
    public fun cancel()

    /** Releases any open cache snapshots or temporary resources held by this generator. */
    public fun close() {}

    /** Result of a single candidate fetch produced by a [CoreDataFetcherGenerator]. */
    public sealed interface FetchOutcome {
        /** Data was retrieved by [fetcher] (possibly `null`). */
        public class DataReady(
            public val sourceKey: CoreKey,
            public val data: Any?,
            public val fetcher: CoreDataFetcher<*>,
            public val dataSource: CoreDataSource,
            public val attemptedKey: CoreKey,
        ) : FetchOutcome

        /** Fetching failed with [exception] from [fetcher]. */
        public class Failed(
            public val attemptedKey: CoreKey,
            public val exception: Exception,
            public val fetcher: CoreDataFetcher<*>,
            public val dataSource: CoreDataSource,
        ) : FetchOutcome
    }
}

/**
 * Suspends until [fetcher] delivers data or fails via [CoreDataFetcher.DataCallback], automatically
 * cancelling [fetcher] on coroutine cancellation and cleaning up if cancellation races with data
 * delivery.
 */
@Suppress("TooGenericExceptionCaught")
internal suspend fun <T : Any> awaitCoreDataFetcher(
    fetcher: CoreDataFetcher<T>,
    priority: CorePriority,
    sourceKey: CoreKey,
    dataSource: CoreDataSource,
    attemptedKey: CoreKey,
): CoreDataFetcherGenerator.FetchOutcome = suspendCancellableCoroutine { continuation ->
    val completed = AtomicBoolean(false)

    continuation.invokeOnCancellation { fetcher.cancel() }

    val callback =
        object : CoreDataFetcher.DataCallback<T> {
            override fun onDataReady(data: T?) {
                if (!completed.compareAndSet(false, true)) {
                    return
                }
                if (continuation.isActive) {
                    continuation.resume(
                        CoreDataFetcherGenerator.FetchOutcome.DataReady(
                            sourceKey = sourceKey,
                            data = data,
                            fetcher = fetcher,
                            dataSource = dataSource,
                            attemptedKey = attemptedKey,
                        )
                    ) { _, _, _ ->
                        fetcher.cleanup()
                    }
                } else {
                    fetcher.cleanup()
                }
            }

            override fun onLoadFailed(e: Exception) {
                if (!completed.compareAndSet(false, true)) {
                    return
                }
                if (continuation.isActive) {
                    continuation.resume(
                        CoreDataFetcherGenerator.FetchOutcome.Failed(
                            attemptedKey = attemptedKey,
                            exception = e,
                            fetcher = fetcher,
                            dataSource = dataSource,
                        )
                    ) { _, _, _ ->
                        fetcher.cleanup()
                    }
                } else {
                    fetcher.cleanup()
                }
            }
        }

    try {
        fetcher.loadData(priority, callback)
    } catch (e: CancellationException) {
        fetcher.cancel()
        fetcher.cleanup()
        throw e
    } catch (e: Exception) {
        if (completed.compareAndSet(false, true)) {
            if (continuation.isActive) {
                continuation.resume(
                    CoreDataFetcherGenerator.FetchOutcome.Failed(
                        attemptedKey = attemptedKey,
                        exception = e,
                        fetcher = fetcher,
                        dataSource = dataSource,
                    )
                ) { _, _, _ ->
                    fetcher.cleanup()
                }
            } else {
                fetcher.cleanup()
            }
        }
    }
}
