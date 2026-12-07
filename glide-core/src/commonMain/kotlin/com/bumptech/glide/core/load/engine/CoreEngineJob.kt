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
    private var isReleased: Boolean = false

    /** Returns `true` if this job has been cancelled before completion. */
    public val isCancelled: Boolean
        get() = lock.withLock { isCancelledState }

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
                    val launched =
                        scope.launch(start = CoroutineStart.LAZY) {
                            try {
                                decodeJob.run()
                            } catch (e: CancellationException) {
                                cancel()
                                throw e
                            }
                        }
                    coroutineJob = launched
                    launched
                }
            }
        return jobToStart?.let { { it.start() } }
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
                    createDispatchAction(entry) { callResourceReady(it) }
                }
                hasLoadFailed -> {
                    entry.pendingDelivery = true
                    incrementPendingCallbacksLocked(1)
                    createDispatchAction(entry) { callLoadFailed(it) }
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

    /** Increments the pending callback hold count, acquiring [engineResource] on `0 -> >0`. */
    public fun incrementPendingCallbacks(count: Int) {
        lock.withLock { incrementPendingCallbacksLocked(count) }
    }

    /**
     * Decrements the pending callback hold count, releasing [engineResource] (outside this job's
     * lock) when the count reaches zero.
     */
    public fun decrementPendingCallbacks() {
        val toRelease: CoreEngineResource<R>? = lock.withLock { decrementPendingCallbacksLocked(1) }
        toRelease?.release()
    }

    override fun onResourceReady(
        resource: CoreResource<R>,
        dataSource: CoreDataSource,
        isLoadedFromAlternateCacheKey: Boolean,
    ) {
        var snapshot: List<CallbackEntry> = emptyList()
        var builtResource: CoreEngineResource<R>? = null
        var recycleBecauseCancelled = false

        lock.withLock {
            this.resource = resource
            this.dataSource = dataSource
            this.isLoadedFromAlternateCacheKey = isLoadedFromAlternateCacheKey
            if (isCancelledState) {
                recycleBecauseCancelled = true
                clearStateLocked()
            } else {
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
                snapshot = cbs.markPendingDeliveryAndCopy()
                incrementPendingCallbacksLocked(snapshot.size)
            }
        }

        if (recycleBecauseCancelled) {
            resource.recycle()
            return
        }

        engineJobListener.onEngineJobComplete(this, key, checkNotNull(builtResource))
        dispatchSnapshot(snapshot) { entry -> callResourceReady(entry) }
    }

    override fun onLoadFailed(e: CoreGlideException) {
        var snapshot: List<CallbackEntry> = emptyList()
        var cancelled = false

        lock.withLock {
            this.exception = e
            if (isCancelledState) {
                cancelled = true
                clearStateLocked()
            } else {
                check(!cbs.isEmpty()) { "Received an exception without any callbacks to notify" }
                check(!hasLoadFailed) { "Already failed once" }
                hasLoadFailed = true
                snapshot = cbs.markPendingDeliveryAndCopy()
                incrementPendingCallbacksLocked(snapshot.size)
            }
        }

        if (cancelled) {
            return
        }

        engineJobListener.onEngineJobComplete(this, key, resource = null)
        dispatchSnapshot(snapshot) { entry -> callLoadFailed(entry) }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun callResourceReady(entry: CallbackEntry) {
        // Always acquire cb.lock (requestLock) BEFORE engineJobLock to prevent deadlocks
        // (b/136032534).
        entry.cb.lock.withLock {
            var toRelease: CoreEngineResource<R>? = null
            val delivery: ResourceDelivery<R>? =
                lock.withLock {
                    if (cbs.removeEntry(entry)) {
                        val res = checkNotNull(engineResource)
                        // Transfer ownership of this callback's consumer hold before dropping
                        // CoreEngineJob's pending hold so callers waking up inside onResourceReady
                        // can synchronously release() + clearMemory() to zero cache bytes.
                        res.acquire()
                        val data =
                            ResourceDelivery(
                                resource = res,
                                dataSource = checkNotNull(dataSource),
                                isLoadedFromAlternateCacheKey = isLoadedFromAlternateCacheKey,
                            )
                        toRelease = consumePendingDeliveryLocked(entry)
                        data
                    } else {
                        null
                    }
                }
            toRelease?.release()
            if (delivery != null) {
                try {
                    entry.cb.onResourceReady(
                        resource = delivery.resource,
                        dataSource = delivery.dataSource,
                        isLoadedFromAlternateCacheKey = delivery.isLoadedFromAlternateCacheKey,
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

    private fun createDispatchAction(
        entry: CallbackEntry,
        deliver: (CallbackEntry) -> Unit,
    ): () -> Unit = { executeDispatchedEntry(entry, deliver) }

    private fun dispatchSnapshot(snapshot: List<CallbackEntry>, deliver: (CallbackEntry) -> Unit) {
        var index = 0
        try {
            while (index < snapshot.size) {
                val entry = snapshot[index]
                index++
                executeDispatchedEntry(entry, deliver)
            }
        } finally {
            if (index < snapshot.size) {
                cancelPendingEntries(snapshot, index)
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun executeDispatchedEntry(entry: CallbackEntry, deliver: (CallbackEntry) -> Unit) {
        val entered = AtomicBoolean(false)
        try {
            entry.executor.execute {
                entered.value = true
                deliver(entry)
            }
        } catch (t: Throwable) {
            if (!entered.value) {
                cancelPendingEntry(entry)
            }
            throw t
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

    private class ResourceDelivery<R : Any>(
        val resource: CoreEngineResource<R>,
        val dataSource: CoreDataSource,
        val isLoadedFromAlternateCacheKey: Boolean,
    )

    private class CallbackEntry(val cb: CoreResourceCallback, val executor: CoreCallbackExecutor) {
        var pendingDelivery: Boolean = false

        override fun equals(other: Any?): Boolean = other is CallbackEntry && cb == other.cb

        override fun hashCode(): Int = cb.hashCode()
    }

    private class CallbackEntries {
        private val entries = ArrayList<CallbackEntry>(2)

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

        fun markPendingDeliveryAndCopy(): List<CallbackEntry> {
            for (i in entries.indices) {
                entries[i].pendingDelivery = true
            }
            return ArrayList(entries)
        }
    }
}
