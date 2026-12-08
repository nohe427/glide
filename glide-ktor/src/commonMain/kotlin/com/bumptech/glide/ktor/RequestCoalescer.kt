package com.bumptech.glide.ktor

import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreHttpException
import com.bumptech.glide.core.load.data.HttpRedirectPolicy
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import okio.Buffer
import okio.BufferedSource

/**
 * Deduplicates concurrent in-flight HTTP fetches keyed by canonical request identity ([RequestKey]:
 * normalized URL + deterministically sorted lowercase request headers, and internally scoped by
 * redirect policy via [ScopedRequestKey]).
 *
 * Uses reference-counted waiter tracking backed by `:glide-core`'s multiplatform [ReentrantLock]:
 * - Multiple concurrent callers requesting the same key and redirect policy share a single
 *   underlying fetch and each receives an independent byte copy / [BufferedSource] with its own
 *   per-caller timeout budget.
 * - Cancelling or timing out 1 of `N` concurrent waiters decrements the active waiter count without
 *   aborting the shared in-flight fetch for the remaining callers.
 * - Cancelling or timing out the **last** active waiter immediately removes the entry and cancels
 *   the underlying fetch so the Ktor HTTP request is aborted promptly.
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
            public fun from(url: String, headers: Map<String, String> = emptyMap()): RequestKey =
                RequestKey(
                    normalizedUrl = KtorUrlUtils.normalizeUrl(url),
                    canonicalHeaders = canonicalizeHeaders(headers),
                )
        }
    }

    /**
     * Policy-scoped coalescing identity extending [RequestKey] semantics with redirect limit and
     * cross-origin credential-stripping policy so callers with differing policies never share an
     * incompatible fetch.
     */
    internal data class ScopedRequestKey(
        val normalizedUrl: String,
        val canonicalHeaders: List<Pair<String, String>>,
        val maxRedirects: Int = HttpRedirectPolicy.MAX_REDIRECTS,
        val stripSensitiveHeadersOnCrossOriginRedirects: Boolean = true,
    ) {
        internal companion object {
            fun from(
                url: String,
                headers: Map<String, String> = emptyMap(),
                maxRedirects: Int = HttpRedirectPolicy.MAX_REDIRECTS,
                stripSensitiveHeadersOnCrossOriginRedirects: Boolean = true,
            ): ScopedRequestKey =
                ScopedRequestKey(
                    normalizedUrl = KtorUrlUtils.normalizeUrl(url),
                    canonicalHeaders = canonicalizeHeaders(headers),
                    maxRedirects = maxRedirects,
                    stripSensitiveHeadersOnCrossOriginRedirects =
                        stripSensitiveHeadersOnCrossOriginRedirects,
                )

            fun from(
                key: RequestKey,
                maxRedirects: Int = HttpRedirectPolicy.MAX_REDIRECTS,
                stripSensitiveHeadersOnCrossOriginRedirects: Boolean = true,
            ): ScopedRequestKey =
                ScopedRequestKey(
                    normalizedUrl = key.normalizedUrl,
                    canonicalHeaders = key.canonicalHeaders,
                    maxRedirects = maxRedirects,
                    stripSensitiveHeadersOnCrossOriginRedirects =
                        stripSensitiveHeadersOnCrossOriginRedirects,
                )
        }
    }

    private class InFlightEntry(val key: ScopedRequestKey, val deferred: Deferred<ByteArray>) {
        var activeWaiters: Int = 1
        var finished: Boolean = false

        fun isJoinable(): Boolean = !finished && !deferred.isCompleted && activeWaiters > 0
    }

    private val lock = ReentrantLock()
    private val entries = HashMap<ScopedRequestKey, InFlightEntry>()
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
        coalesce(key = ScopedRequestKey.from(key), timeoutMillis = null, fetch = fetch)

    /**
     * Executes or joins an in-flight fetch for [key] and returns an independent [BufferedSource]
     * backed by its own [Buffer] copy so coalesced consumers never contend on a shared cursor.
     */
    public suspend fun coalesceSource(
        key: RequestKey,
        fetch: suspend () -> ByteArray,
    ): BufferedSource =
        coalesceSource(key = ScopedRequestKey.from(key), timeoutMillis = null, fetch = fetch)

    internal suspend fun coalesce(
        key: ScopedRequestKey,
        timeoutMillis: Long? = null,
        fetch: suspend () -> ByteArray,
    ): ByteArray = awaitSharedBytes(key, timeoutMillis, fetch).copyOf()

    internal suspend fun coalesceSource(
        key: ScopedRequestKey,
        timeoutMillis: Long? = null,
        fetch: suspend () -> ByteArray,
    ): BufferedSource {
        val bytes = awaitSharedBytes(key, timeoutMillis, fetch)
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
        key: ScopedRequestKey,
        timeoutMillis: Long?,
        fetch: suspend () -> ByteArray,
    ): ByteArray {
        currentCoroutineContext().ensureActive()
        ensureOpen()
        if (timeoutMillis != null && timeoutMillis <= 0L) {
            throw timedOutException(timeoutMillis)
        }

        var shouldStart = false
        val entry =
            lock.withLock {
                ensureOpen()
                val existing = entries[key]
                if (existing != null && existing.isJoinable()) {
                    existing.activeWaiters++
                    existing
                } else {
                    shouldStart = true
                    createInFlightEntry(key, fetch)
                }
            }

        try {
            if (shouldStart) {
                entry.deferred.start()
            }
            return awaitEntryBytes(entry, timeoutMillis)
        } finally {
            releaseWaiter(entry)
        }
    }

    private fun ensureOpen() {
        if (closed.value) {
            throw CancellationException("RequestCoalescer is closed")
        }
    }

    private fun createInFlightEntry(
        key: ScopedRequestKey,
        fetch: suspend () -> ByteArray,
    ): InFlightEntry {
        val deferred = scope.async(start = CoroutineStart.LAZY) { fetch() }
        val created = InFlightEntry(key = key, deferred = deferred)
        deferred.invokeOnCompletion {
            lock.withLock {
                created.finished = true
                if (entries[key] === created) {
                    entries.remove(key)
                }
            }
        }
        entries[key] = created
        return created
    }

    @Suppress("ReturnCount")
    private suspend fun awaitEntryBytes(entry: InFlightEntry, timeoutMillis: Long?): ByteArray {
        if (timeoutMillis == null) {
            return entry.deferred.await()
        }
        val bytes = withTimeoutOrNull(timeoutMillis) { entry.deferred.await() }
        if (bytes != null) {
            return bytes
        }
        ensureOpen()
        currentCoroutineContext().ensureActive()
        throw timedOutException(timeoutMillis)
    }

    private fun releaseWaiter(entry: InFlightEntry) {
        var deferredToCancel: Deferred<ByteArray>? = null
        lock.withLock {
            val remaining = --entry.activeWaiters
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

private fun timedOutException(timeoutMillis: Long): CoreHttpException =
    CoreHttpException("HTTP request timed out after $timeoutMillis ms", CoreHttpException.UNKNOWN)

private val CANONICAL_HEADER_COMPARATOR: Comparator<Pair<String, String>> =
    compareBy({ it.first }, { it.second })

private fun compareCanonicalPairs(a: Pair<String, String>, b: Pair<String, String>): Int {
    val keyCmp = a.first.compareTo(b.first)
    return if (keyCmp != 0) keyCmp else a.second.compareTo(b.second)
}

@Suppress("ReturnCount")
private fun canonicalizeHeaders(headers: Map<String, String>): List<Pair<String, String>> {
    return when (headers.size) {
        0 -> emptyList()
        1 -> {
            val entry = headers.entries.first()
            listOf(KtorUrlUtils.normalizeHeaderName(entry.key) to entry.value)
        }
        2 -> {
            val iterator = headers.entries.iterator()
            val e0 = iterator.next()
            val e1 = iterator.next()
            val p0 = KtorUrlUtils.normalizeHeaderName(e0.key) to e0.value
            val p1 = KtorUrlUtils.normalizeHeaderName(e1.key) to e1.value
            if (compareCanonicalPairs(p0, p1) <= 0) listOf(p0, p1) else listOf(p1, p0)
        }
        else -> {
            ArrayList<Pair<String, String>>(headers.size).apply {
                for ((name, value) in headers) {
                    add(KtorUrlUtils.normalizeHeaderName(name) to value)
                }
                sortWith(CANONICAL_HEADER_COMPARATOR)
            }
        }
    }
}
