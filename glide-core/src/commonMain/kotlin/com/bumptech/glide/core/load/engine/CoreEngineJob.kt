package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.concurrent.AtomicInt
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Multiplexes one in-flight [CoreDecodeJob] across one or more [CoreResourceCallback] listeners,
 * managing reference-counted resource lifetime and callback delivery.
 *
 * **Lock-ordering invariants (`b/136032534`):**
 * - `requestLock (callback.lock) -> engineLock -> engineJobLock`
 * - Callback delivery acquires `callback.lock` BEFORE `engineJobLock` and releases `engineJobLock`
 *   before invoking `callback.onResourceReady` / `callback.onLoadFailed`.
 * - [CoreEngineJobListener] notifications (`onEngineJobComplete` / `onEngineJobCancelled`) and
 *   [CoreEngineResource.release] are ALWAYS invoked after releasing `engineJobLock`.
 *
 * @param R The transcoded resource type produced by this job.
 */
@Suppress("TooManyFunctions")
public class CoreEngineJob<R : Any>(
    public val key: CoreKey,
    public val isCacheable: Boolean,
    public val onlyRetrieveFromCache: Boolean,
    private val engineJobListener: CoreEngineJobListener,
    private val resourceListener: CoreEngineResource.ResourceListener,
) : CoreDecodeJob.Callback<R> {
    private val lock = ReentrantLock()
    private val cbs = CallbackEntries()
    private val pendingCallbacks = AtomicInt(0)

    private var decodeJob: CoreDecodeJob<R>? = null
    private var coroutineJob: Job? = null
    private var resource: CoreResource<R>? = null
    private var dataSource: CoreDataSource? = null
    private var isLoadedFromAlternateCacheKey: Boolean = false
    private var hasResource: Boolean = false
    private var exception: CoreGlideException? = null
    private var hasLoadFailed: Boolean = false
    private var engineResource: CoreEngineResource<R>? = null
    private var isCancelledState: Boolean = false
    private var isCoroutineCancelled: Boolean = false
    private var isReleased: Boolean = false

    /** Returns `true` if this job has been cancelled before completion. */
    public val isCancelled: Boolean
        get() = lock.withLock { isCancelledState || isCoroutineCancelled }

    /** Launches [decodeJob] on [scope] to execute the structured decode pipeline. */
    public fun start(decodeJob: CoreDecodeJob<R>, scope: CoroutineScope) {
        startDeferred(decodeJob, scope)?.invoke()
    }

    /**
     * Registers [decodeJob] and its lazy coroutine under this job's lock, returning an action that
     * starts the coroutine **after** outer locks (such as `engineLock`) are released.
     */
    internal fun startDeferred(decodeJob: CoreDecodeJob<R>, scope: CoroutineScope): (() -> Unit)? {
        val jobToStart: Job? =
            lock.withLock {
                this.decodeJob = decodeJob
                if (isCancelledState) {
                    null
                } else {
                    val launched = scope.launch(start = CoroutineStart.LAZY) { decodeJob.run() }
                    coroutineJob = launched
                    launched
                }
            }
        return jobToStart?.let { launched ->
            {
                launched.invokeOnCompletion { cause ->
                    if (cause is CancellationException) {
                        onCoroutineCancelled()
                    }
                }
                launched.start()
            }
        }
    }

    /** Registers [cb] to receive completion or failure notifications via [callbackExecutor]. */
    public fun addCallback(cb: CoreResourceCallback, callbackExecutor: CoreCallbackExecutor) {
        val dispatchAction = addCallbackDeferred(cb, callbackExecutor)
        dispatchAction?.invoke()
    }

    /**
     * Registers [cb] under this job's lock and returns any immediate dispatch action to invoke
     * **after** releasing outer locks (such as `engineLock`).
     */
    internal fun addCallbackDeferred(
        cb: CoreResourceCallback,
        callbackExecutor: CoreCallbackExecutor,
    ): (() -> Unit)? =
        lock.withLock {
            check(!isReleased) { "Cannot add callbacks to a released CoreEngineJob" }
            val entry = CallbackEntry(cb, callbackExecutor)
            cbs.add(entry)
            when {
                hasResource -> {
                    entry.pendingDelivery = true
                    incrementPendingCallbacksLocked(1)
                    createDispatchAction(entry, deliverResource = true)
                }
                hasLoadFailed -> {
                    entry.pendingDelivery = true
                    incrementPendingCallbacksLocked(1)
                    createDispatchAction(entry, deliverResource = false)
                }
                else -> {
                    require(!isCancelledState) {
                        "Cannot add callbacks to a cancelled CoreEngineJob"
                    }
                    null
                }
            }
        }

    /** Removes [cb] from this job, cancelling the in-flight decode if no callbacks remain. */
    public fun removeCallback(cb: CoreResourceCallback) {
        removeCallbackDeferringResourceRelease(cb)?.release()
    }

    /**
     * Removes [cb] under this job's lock (invoking [CoreEngineJobListener.onEngineJobCancelled] if
     * the job was still active), returning any [CoreEngineResource] whose pending hold dropped to
     * zero so callers can release it outside outer locks (`engineLock`).
     */
    internal fun removeCallbackDeferringResourceRelease(
        cb: CoreResourceCallback
    ): CoreEngineResource<R>? {
        var decodeJobToCancel: CoreDecodeJob<R>? = null
        var coroutineJobToCancel: Job? = null
        var notifyCancelled = false
        var toRelease: CoreEngineResource<R>? = null

        lock.withLock {
            val removed = cbs.remove(cb)
            if (removed != null && removed.pendingDelivery) {
                toRelease = consumePendingDeliveryLocked(removed)
            }
            if (cbs.isEmpty()) {
                if (!isDoneLocked()) {
                    isCancelledState = true
                    decodeJobToCancel = decodeJob
                    coroutineJobToCancel = coroutineJob
                    notifyCancelled = true
                } else if ((hasResource || hasLoadFailed) && pendingCallbacks.value == 0) {
                    clearStateLocked()
                }
            }
        }

        if (notifyCancelled) {
            decodeJobToCancel?.cancel()
            coroutineJobToCancel?.cancel()
            engineJobListener.onEngineJobCancelled(this, key)
        }
        return toRelease
    }

    /** Cancels this job if it has not yet completed or been cancelled. */
    public fun cancel() {
        var decodeJobToCancel: CoreDecodeJob<R>? = null
        var coroutineJobToCancel: Job? = null
        var notifyCancelled = false

        lock.withLock {
            if (isDoneLocked()) {
                return
            }
            isCancelledState = true
            decodeJobToCancel = decodeJob
            coroutineJobToCancel = coroutineJob
            notifyCancelled = true
        }

        if (notifyCancelled) {
            decodeJobToCancel?.cancel()
            coroutineJobToCancel?.cancel()
            engineJobListener.onEngineJobCancelled(this, key)
        }
    }

    private fun onCoroutineCancelled() {
        var singleEntry: CallbackEntry? = null
        var snapshot: List<CallbackEntry>? = null
        var decodeJobToCancel: CoreDecodeJob<R>? = null
        var notifyCancelled = false
        var shouldDispatch = false

        lock.withLock {
            if (!isDoneLocked()) {
                decodeJobToCancel = decodeJob
                if (cbs.isEmpty()) {
                    isCancelledState = true
                    clearStateLocked()
                    notifyCancelled = true
                } else {
                    isCoroutineCancelled = true
                    hasLoadFailed = true
                    exception = CoreGlideException("Load was cancelled")
                    shouldDispatch = true
                    if (cbs.size == 1) {
                        singleEntry = cbs.markSinglePendingDelivery()
                        incrementPendingCallbacksLocked(2)
                    } else {
                        val copied = cbs.markPendingDeliveryAndCopy()
                        snapshot = copied
                        incrementPendingCallbacksLocked(copied.size + 1)
                    }
                }
            }
        }

        decodeJobToCancel?.cancel()
        if (notifyCancelled) {
            engineJobListener.onEngineJobCancelled(this, key)
        } else if (shouldDispatch) {
            dispatchLoadFailed(singleEntry, snapshot, suppressFailure = true)
        }
    }

    /** Increments the pending callback hold count, acquiring [engineResource] on `0 -> >0`. */
    public fun incrementPendingCallbacks(count: Int) {
        lock.withLock { incrementPendingCallbacksLocked(count) }
    }

    /**
     * Decrements the pending callback hold count, releasing [engineResource] (outside this job's
     * lock) when the count reaches zero.
     */
    public fun decrementPendingCallbacks() {
        while (true) {
            val current = pendingCallbacks.value
            if (current <= 1) {
                break
            }
            if (pendingCallbacks.compareAndSet(current, current - 1)) {
                return
            }
        }
        val toRelease: CoreEngineResource<R>? = lock.withLock { decrementPendingCallbacksLocked(1) }
        toRelease?.release()
    }

    override fun onResourceReady(
        resource: CoreResource<R>,
        dataSource: CoreDataSource,
        isLoadedFromAlternateCacheKey: Boolean,
    ) {
        var singleEntry: CallbackEntry? = null
        var snapshot: List<CallbackEntry>? = null
        var builtResource: CoreEngineResource<R>? = null
        var recycleBecauseCancelled = false

        lock.withLock {
            if (isCancelledState) {
                this.resource = resource
                this.dataSource = dataSource
                this.isLoadedFromAlternateCacheKey = isLoadedFromAlternateCacheKey
                recycleBecauseCancelled = true
                clearStateLocked()
            } else if (isCoroutineCancelled) {
                recycleBecauseCancelled = true
            } else {
                this.resource = resource
                this.dataSource = dataSource
                this.isLoadedFromAlternateCacheKey = isLoadedFromAlternateCacheKey
                check(!cbs.isEmpty()) { "Received a resource without any callbacks to notify" }
                check(!hasResource) { "Already have resource" }
                val built =
                    CoreEngineResource(
                        resource = resource,
                        isMemoryCacheable = isCacheable,
                        isRecyclable = true,
                        key = key,
                        listener = resourceListener,
                    )
                engineResource = built
                builtResource = built
                hasResource = true
                if (cbs.size == 1) {
                    singleEntry = cbs.markSinglePendingDelivery()
                    incrementPendingCallbacksLocked(2)
                } else {
                    val copied = cbs.markPendingDeliveryAndCopy()
                    snapshot = copied
                    incrementPendingCallbacksLocked(copied.size + 1)
                }
            }
        }

        if (recycleBecauseCancelled) {
            resource.recycle()
            return
        }

        completeAndDispatch(
            builtResource = checkNotNull(builtResource),
            singleEntry = singleEntry,
            snapshot = snapshot,
        )
    }

    override fun onLoadFailed(e: CoreGlideException) {
        var singleEntry: CallbackEntry? = null
        var snapshot: List<CallbackEntry>? = null
        var cancelled = false

        lock.withLock {
            if (isCancelledState || isCoroutineCancelled) {
                if (isCancelledState) {
                    this.exception = e
                    clearStateLocked()
                }
                cancelled = true
            } else {
                this.exception = e
                check(!cbs.isEmpty()) { "Received an exception without any callbacks to notify" }
                check(!hasLoadFailed) { "Already failed once" }
                hasLoadFailed = true
                if (cbs.size == 1) {
                    singleEntry = cbs.markSinglePendingDelivery()
                    incrementPendingCallbacksLocked(2)
                } else {
                    val copied = cbs.markPendingDeliveryAndCopy()
                    snapshot = copied
                    incrementPendingCallbacksLocked(copied.size + 1)
                }
            }
        }

        if (!cancelled) {
            dispatchLoadFailed(singleEntry, snapshot, suppressFailure = false)
        }
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun dispatchLoadFailed(
        singleEntry: CallbackEntry?,
        snapshot: List<CallbackEntry>?,
        suppressFailure: Boolean,
    ) {
        try {
            completeAndDispatch(
                builtResource = null,
                singleEntry = singleEntry,
                snapshot = snapshot,
            )
        } catch (e: Exception) {
            if (!suppressFailure) {
                throw e
            }
        }
    }

    private fun completeAndDispatch(
        builtResource: CoreEngineResource<R>?,
        singleEntry: CallbackEntry?,
        snapshot: List<CallbackEntry>?,
    ) {
        val deliverResource = builtResource != null
        var completedListener = false
        try {
            engineJobListener.onEngineJobComplete(this, key, builtResource)
            completedListener = true
        } finally {
            decrementPendingCallbacks()
            if (!completedListener) {
                if (singleEntry != null) {
                    cancelPendingEntry(singleEntry)
                } else if (snapshot != null) {
                    cancelPendingEntries(snapshot, 0)
                }
            }
        }
        if (singleEntry != null) {
            executeDispatchedEntry(singleEntry, deliverResource)
        } else {
            dispatchSnapshot(checkNotNull(snapshot), deliverResource)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun callResourceReady(entry: CallbackEntry) {
        // Always acquire cb.lock (requestLock) BEFORE engineJobLock to prevent deadlocks
        // (b/136032534).
        entry.cb.lock.withLock {
            var toRelease: CoreEngineResource<R>? = null
            var deliveryResource: CoreEngineResource<R>? = null
            var deliveryDataSource: CoreDataSource? = null
            var deliveryIsAlternate = false
            lock.withLock {
                if (cbs.removeEntry(entry)) {
                    val res = checkNotNull(engineResource)
                    // Transfer ownership of this callback's consumer hold before dropping
                    // CoreEngineJob's pending hold so callers waking up inside onResourceReady
                    // can synchronously release() + clearMemory() to zero cache bytes.
                    res.acquire()
                    deliveryResource = res
                    deliveryDataSource = checkNotNull(dataSource)
                    deliveryIsAlternate = isLoadedFromAlternateCacheKey
                    toRelease = consumePendingDeliveryLocked(entry)
                }
            }
            toRelease?.release()
            val resource = deliveryResource
            if (resource != null) {
                try {
                    entry.cb.onResourceReady(
                        resource = resource,
                        dataSource = checkNotNull(deliveryDataSource),
                        isLoadedFromAlternateCacheKey = deliveryIsAlternate,
                    )
                } catch (t: Throwable) {
                    throw CoreCallbackException(t)
                }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun callLoadFailed(entry: CallbackEntry) {
        // Always acquire cb.lock (requestLock) BEFORE engineJobLock to prevent deadlocks
        // (b/136032534).
        entry.cb.lock.withLock {
            val failure: CoreGlideException? =
                lock.withLock {
                    if (cbs.removeEntry(entry)) {
                        val exc = checkNotNull(exception)
                        consumePendingDeliveryLocked(entry)
                        exc
                    } else {
                        null
                    }
                }
            if (failure != null) {
                try {
                    entry.cb.onLoadFailed(failure)
                } catch (t: Throwable) {
                    throw CoreCallbackException(t)
                }
            }
        }
    }

    private fun createDispatchAction(entry: CallbackEntry, deliverResource: Boolean): () -> Unit = {
        executeDispatchedEntry(entry, deliverResource)
    }

    private fun dispatchSnapshot(snapshot: List<CallbackEntry>, deliverResource: Boolean) {
        var index = 0
        try {
            while (index < snapshot.size) {
                val entry = snapshot[index]
                index++
                executeDispatchedEntry(entry, deliverResource)
            }
        } finally {
            if (index < snapshot.size) {
                cancelPendingEntries(snapshot, index)
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun executeDispatchedEntry(entry: CallbackEntry, deliverResource: Boolean) {
        if (entry.executor === CoreCallbackExecutor.DIRECT) {
            deliverEntry(entry, deliverResource)
            return
        }
        val entered = AtomicBoolean(false)
        try {
            entry.executor.execute {
                entered.value = true
                deliverEntry(entry, deliverResource)
            }
        } catch (t: Throwable) {
            if (!entered.value) {
                cancelPendingEntry(entry)
            }
            throw t
        }
    }

    private fun deliverEntry(entry: CallbackEntry, deliverResource: Boolean) {
        if (deliverResource) {
            callResourceReady(entry)
        } else {
            callLoadFailed(entry)
        }
    }

    private fun cancelPendingEntry(entry: CallbackEntry) {
        val toRelease =
            lock.withLock {
                if (entry.pendingDelivery) {
                    cbs.removeEntry(entry)
                    consumePendingDeliveryLocked(entry)
                } else {
                    null
                }
            }
        toRelease?.release()
    }

    private fun cancelPendingEntries(snapshot: List<CallbackEntry>, startIndex: Int) {
        var toRelease: CoreEngineResource<R>? = null
        lock.withLock {
            var removedCount = 0
            for (i in startIndex until snapshot.size) {
                val entry = snapshot[i]
                if (entry.pendingDelivery) {
                    cbs.removeEntry(entry)
                    entry.pendingDelivery = false
                    removedCount++
                }
            }
            if (removedCount > 0) {
                toRelease = decrementPendingCallbacksLocked(removedCount)
            }
        }
        toRelease?.release()
    }

    private fun consumePendingDeliveryLocked(entry: CallbackEntry): CoreEngineResource<R>? {
        if (!entry.pendingDelivery) {
            return null
        }
        entry.pendingDelivery = false
        return decrementPendingCallbacksLocked(1)
    }

    private fun decrementPendingCallbacksLocked(count: Int): CoreEngineResource<R>? {
        require(isDoneLocked()) { "Not yet complete!" }
        val decremented = pendingCallbacks.addAndGet(-count)
        require(decremented >= 0) { "Can't decrement below 0" }
        return if (decremented == 0) {
            val res = engineResource
            clearStateLocked()
            res
        } else {
            null
        }
    }

    private fun incrementPendingCallbacksLocked(count: Int) {
        require(isDoneLocked()) { "Not yet complete!" }
        if (pendingCallbacks.getAndAdd(count) == 0) {
            engineResource?.acquire()
        }
    }

    private fun isDoneLocked(): Boolean = hasLoadFailed || hasResource || isCancelledState

    private fun clearStateLocked() {
        isReleased = true
        cbs.clear()
        engineResource = null
        resource = null
        decodeJob = null
        coroutineJob = null
        exception = null
        dataSource = null
    }

    private class CallbackEntry(val cb: CoreResourceCallback, val executor: CoreCallbackExecutor) {
        var pendingDelivery: Boolean = false

        override fun equals(other: Any?): Boolean = other is CallbackEntry && cb == other.cb

        override fun hashCode(): Int = cb.hashCode()
    }

    private class CallbackEntries {
        private val entries = ArrayList<CallbackEntry>(2)

        val size: Int
            get() = entries.size

        fun add(entry: CallbackEntry) {
            entries.add(entry)
        }

        fun remove(cb: CoreResourceCallback): CallbackEntry? {
            for (i in entries.indices) {
                if (entries[i].cb == cb) {
                    return entries.removeAt(i)
                }
            }
            return null
        }

        fun removeEntry(entry: CallbackEntry): Boolean {
            for (i in entries.indices) {
                if (entries[i] === entry) {
                    entries.removeAt(i)
                    return true
                }
            }
            return false
        }

        fun isEmpty(): Boolean = entries.isEmpty()

        fun clear() {
            entries.clear()
        }

        fun markSinglePendingDelivery(): CallbackEntry {
            val entry = entries[0]
            entry.pendingDelivery = true
            return entry
        }

        fun markPendingDeliveryAndCopy(): List<CallbackEntry> {
            for (i in entries.indices) {
                entries[i].pendingDelivery = true
            }
            return ArrayList(entries)
        }
    }
}
