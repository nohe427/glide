package com.bumptech.glide.core.load.engine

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
            cbs.add(cb, callbackExecutor)
            when {
                hasResource -> {
                    incrementPendingCallbacksLocked(1)
                    val action: () -> Unit = { callbackExecutor.execute { callResourceReady(cb) } }
                    action
                }
                hasLoadFailed -> {
                    incrementPendingCallbacksLocked(1)
                    val action: () -> Unit = { callbackExecutor.execute { callLoadFailed(cb) } }
                    action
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
        var decodeJobToCancel: CoreDecodeJob<R>? = null
        var coroutineJobToCancel: Job? = null
        var notifyCancelled = false

        lock.withLock {
            cbs.remove(cb)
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
        val toRelease: CoreEngineResource<R>? =
            lock.withLock {
                require(isDoneLocked()) { "Not yet complete!" }
                val decremented = pendingCallbacks.decrementAndGet()
                require(decremented >= 0) { "Can't decrement below 0" }
                if (decremented == 0) {
                    val res = engineResource
                    clearStateLocked()
                    res
                } else {
                    null
                }
            }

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
                snapshot = cbs.copy()
                incrementPendingCallbacksLocked(snapshot.size + 1)
            }
        }

        if (recycleBecauseCancelled) {
            resource.recycle()
            return
        }

        engineJobListener.onEngineJobComplete(this, key, checkNotNull(builtResource))
        for (i in snapshot.indices) {
            val entry = snapshot[i]
            entry.executor.execute { callResourceReady(entry.cb) }
        }
        decrementPendingCallbacks()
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
                snapshot = cbs.copy()
                incrementPendingCallbacksLocked(snapshot.size + 1)
            }
        }

        if (cancelled) {
            return
        }

        engineJobListener.onEngineJobComplete(this, key, resource = null)
        for (i in snapshot.indices) {
            val entry = snapshot[i]
            entry.executor.execute { callLoadFailed(entry.cb) }
        }
        decrementPendingCallbacks()
    }

    @Suppress("TooGenericExceptionCaught")
    private fun callResourceReady(cb: CoreResourceCallback) {
        // Always acquire cb.lock (requestLock) BEFORE engineJobLock to prevent deadlocks
        // (b/136032534).
        cb.lock.withLock {
            val delivery: ResourceDelivery<R>? =
                lock.withLock {
                    if (cbs.contains(cb)) {
                        val res = checkNotNull(engineResource)
                        res.acquire()
                        ResourceDelivery(
                            resource = res,
                            dataSource = checkNotNull(dataSource),
                            isLoadedFromAlternateCacheKey = isLoadedFromAlternateCacheKey,
                        )
                    } else {
                        null
                    }
                }
            try {
                if (delivery != null) {
                    try {
                        cb.onResourceReady(
                            resource = delivery.resource,
                            dataSource = delivery.dataSource,
                            isLoadedFromAlternateCacheKey = delivery.isLoadedFromAlternateCacheKey,
                        )
                    } catch (t: Throwable) {
                        throw CoreCallbackException(t)
                    } finally {
                        removeCallback(cb)
                    }
                }
            } finally {
                decrementPendingCallbacks()
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun callLoadFailed(cb: CoreResourceCallback) {
        // Always acquire cb.lock (requestLock) BEFORE engineJobLock to prevent deadlocks
        // (b/136032534).
        cb.lock.withLock {
            val failure: CoreGlideException? =
                lock.withLock {
                    if (cbs.contains(cb)) {
                        checkNotNull(exception)
                    } else {
                        null
                    }
                }
            try {
                if (failure != null) {
                    try {
                        cb.onLoadFailed(failure)
                    } catch (t: Throwable) {
                        throw CoreCallbackException(t)
                    }
                }
            } finally {
                decrementPendingCallbacks()
            }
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
        override fun equals(other: Any?): Boolean = other is CallbackEntry && cb == other.cb

        override fun hashCode(): Int = cb.hashCode()
    }

    private class CallbackEntries {
        private val entries = ArrayList<CallbackEntry>(2)

        fun add(cb: CoreResourceCallback, executor: CoreCallbackExecutor) {
            entries.add(CallbackEntry(cb, executor))
        }

        fun remove(cb: CoreResourceCallback) {
            for (i in entries.indices) {
                if (entries[i].cb == cb) {
                    entries.removeAt(i)
                    return
                }
            }
        }

        fun contains(cb: CoreResourceCallback): Boolean {
            for (i in entries.indices) {
                if (entries[i].cb == cb) {
                    return true
                }
            }
            return false
        }

        fun isEmpty(): Boolean = entries.isEmpty()

        fun clear() {
            entries.clear()
        }

        fun copy(): List<CallbackEntry> = ArrayList(entries)
    }
}
