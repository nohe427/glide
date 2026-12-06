package com.bumptech.glide.ktor

import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.concurrent.AtomicInt
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import okio.Buffer
import okio.BufferedSource

/**
 * Deduplicates concurrent in-flight HTTP fetches keyed by canonical request identity ([RequestKey]:
 * normalized URL + deterministically sorted lowercase request headers).
 *
 * Uses reference-counted waiter tracking backed by `:glide-core`'s multiplatform [ReentrantLock]
 * and [AtomicInt]:
 * - Multiple concurrent callers requesting the same [RequestKey] share a single underlying fetch
 *   and each receives an independent byte copy / [BufferedSource].
 * - Cancelling 1 of `N` concurrent waiters decrements the active waiter count without aborting the
 *   shared in-flight fetch for the remaining callers.
 * - Cancelling the **last** active waiter immediately removes the entry and cancels the underlying
 *   fetch so the Ktor HTTP request is aborted promptly.
 * - On completion (success or failure), the entry is removed from the active map so subsequent
 *   requests execute fresh.
 */
public class RequestCoalescer(coroutineContext: CoroutineContext = EmptyCoroutineContext) {
    /**
     * Canonical coalescing identity combining a normalized URL string and deterministically sorted
     * lowercase request headers.
     */
    public data class RequestKey(
        /**
         * Canonical URL with lowercase scheme/host and default ports (`http:80`/`https:443`)
         * stripped.
         */
        public val normalizedUrl: String,
        /** Sorted `(lowercaseHeaderName, headerValue)` pairs representing effective headers. */
        public val canonicalHeaders: List<Pair<String, String>>,
    ) {
        public companion object {
            /**
             * Builds a canonical [RequestKey] from [url] and effective [headers].
             *
             * Header names are trimmed and lowercased and pairs are sorted so map insertion order
             * does not defeat coalescing while distinct headers never coalesce together.
             */
            public fun from(url: String, headers: Map<String, String> = emptyMap()): RequestKey {
                val normalizedUrl = KtorUrlUtils.normalizeUrl(url)
                val canonicalHeaders =
                    if (headers.isEmpty()) {
                        emptyList()
                    } else {
                        headers.entries
                            .map { (name, value) -> name.trim().lowercase() to value }
                            .sortedWith(
                                compareBy<Pair<String, String>>({ it.first }, { it.second })
                            )
                    }
                return RequestKey(
                    normalizedUrl = normalizedUrl,
                    canonicalHeaders = canonicalHeaders,
                )
            }
        }
    }

    private class InFlightEntry(val key: RequestKey, val deferred: Deferred<ByteArray>) {
        val activeWaiters = AtomicInt(0)
        var finished: Boolean = false
    }

    private val lock = ReentrantLock()
    private val entries = HashMap<RequestKey, InFlightEntry>()
    private val scope: CoroutineScope =
        CoroutineScope(SupervisorJob() + coroutineContext.minusKey(Job))
    private val closed = AtomicBoolean(false)

    /** Returns the number of currently active in-flight coalesced requests. */
    public val inFlightCount: Int
        get() = lock.withLock { entries.size }

    /**
     * Executes or joins an in-flight fetch for [key] and returns an independent [ByteArray] copy of
     * the fetched bytes.
     */
    public suspend fun coalesce(key: RequestKey, fetch: suspend () -> ByteArray): ByteArray =
        awaitSharedBytes(key, fetch).copyOf()

    /**
     * Executes or joins an in-flight fetch for [key] and returns an independent [BufferedSource]
     * backed by its own [Buffer] copy so coalesced consumers never contend on a shared cursor.
     */
    public suspend fun coalesceSource(
        key: RequestKey,
        fetch: suspend () -> ByteArray,
    ): BufferedSource {
        val bytes = awaitSharedBytes(key, fetch)
        return Buffer().write(bytes)
    }

    /**
     * Cancels all currently in-flight fetches and closes this coalescer's internal supervisor
     * scope. Idempotent.
     */
    public fun close() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        val toCancel =
            lock.withLock {
                val snapshot = entries.values.toList()
                for (entry in snapshot) {
                    entry.finished = true
                }
                entries.clear()
                snapshot
            }
        for (entry in toCancel) {
            entry.deferred.cancel()
        }
        scope.cancel()
    }

    private suspend fun awaitSharedBytes(
        key: RequestKey,
        fetch: suspend () -> ByteArray,
    ): ByteArray {
        if (closed.value) {
            throw CancellationException("RequestCoalescer is closed")
        }

        val (entry, shouldStart) =
            lock.withLock {
                if (closed.value) {
                    throw CancellationException("RequestCoalescer is closed")
                }
                val existing = entries[key]
                if (existing != null && !existing.finished && existing.activeWaiters.value > 0) {
                    existing.activeWaiters.incrementAndGet()
                    existing to false
                } else {
                    val deferred = scope.async(start = CoroutineStart.LAZY) { fetch() }
                    val created = InFlightEntry(key = key, deferred = deferred)
                    created.activeWaiters.value = 1
                    entries[key] = created
                    created to true
                }
            }

        var released = false
        try {
            if (shouldStart) {
                entry.deferred.invokeOnCompletion {
                    lock.withLock {
                        entry.finished = true
                        if (entries[key] === entry) {
                            entries.remove(key)
                        }
                    }
                }
                entry.deferred.start()
            }
            return entry.deferred.await()
        } finally {
            if (!released) {
                released = true
                releaseWaiter(entry)
            }
        }
    }

    private fun releaseWaiter(entry: InFlightEntry) {
        var deferredToCancel: Deferred<ByteArray>? = null
        lock.withLock {
            val remaining = entry.activeWaiters.decrementAndGet()
            if (remaining <= 0) {
                entry.finished = true
                if (entries[entry.key] === entry) {
                    entries.remove(entry.key)
                }
                if (entry.deferred.isActive) {
                    deferredToCancel = entry.deferred
                }
            }
        }
        deferredToCancel?.cancel()
    }
}
