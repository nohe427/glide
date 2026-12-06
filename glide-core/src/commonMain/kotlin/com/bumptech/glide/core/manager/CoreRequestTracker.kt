package com.bumptech.glide.core.manager

import com.bumptech.glide.core.request.CoreRequest
import com.bumptech.glide.core.util.CoreLogger
import com.bumptech.glide.core.util.WeakSet

/**
 * Tracks, cancels, pauses, resumes, and restarts active [CoreRequest]s.
 *
 * Uses a [WeakSet] for general tracking so unreferenced targets/requests can be reclaimed without
 * leaking, while maintaining a strong [pendingRequests] set for paused or delayed requests so they
 * are never garbage collected before being resumed (preserving Glide `#346`).
 *
 * This class is not thread safe and should be driven from a single UI/coordinator thread.
 */
public class CoreRequestTracker {
    private val requests: WeakSet<CoreRequest> = WeakSet()

    // Strong references to requests that have not completed and are queued to run again while
    // paused so they are not garbage collected before resumeRequests() (Glide #346).
    private val pendingRequests: MutableSet<CoreRequest> = LinkedHashSet()

    /** Returns `true` if requests are currently paused. */
    public var isPaused: Boolean = false
        private set

    /** Returns the number of strongly retained pending requests waiting to be resumed. */
    public val pendingRequestCount: Int
        get() = pendingRequests.size

    /** Starts tracking [request] and begins it immediately unless this tracker is paused. */
    public fun runRequest(request: CoreRequest) {
        requests.add(request)
        if (!isPaused) {
            request.begin()
        } else {
            request.clear()
            if (CoreLogger.isLoggable(TAG, CoreLogger.VERBOSE)) {
                CoreLogger.v(TAG, "Paused, delaying request")
            }
            pendingRequests.add(request)
        }
    }

    internal fun addRequest(request: CoreRequest) {
        requests.add(request)
    }

    /**
     * Stops tracking [request] and clears it if it was owned by this tracker.
     *
     * @return `true` if [request] was `null` or was tracked by this tracker, `false` otherwise.
     */
    public fun clearAndRemove(request: CoreRequest?): Boolean {
        if (request == null) {
            return true
        }
        var isOwnedByUs = requests.remove(request)
        // Avoid short-circuiting so pendingRequests is always cleaned up.
        isOwnedByUs = pendingRequests.remove(request) || isOwnedByUs
        if (isOwnedByUs) {
            request.clear()
        }
        return isOwnedByUs
    }

    /** Pauses all currently running requests while preserving already-completed thumbnails. */
    public fun pauseRequests() {
        isPaused = true
        for (request in requests.snapshot()) {
            if (request.isRunning) {
                request.pause()
                pendingRequests.add(request)
            }
        }
    }

    /** Clears both running and completed requests and retains them strongly until resumed. */
    public fun pauseAllRequests() {
        isPaused = true
        for (request in requests.snapshot()) {
            if (request.isRunning || request.isComplete) {
                request.clear()
                pendingRequests.add(request)
            }
        }
    }

    /** Resumes all tracked requests that are neither complete nor already running. */
    public fun resumeRequests() {
        isPaused = false
        for (request in requests.snapshot()) {
            if (!request.isComplete && !request.isRunning) {
                request.begin()
            }
        }
        pendingRequests.clear()
    }

    /** Clears and removes all tracked and pending requests. */
    public fun clearRequests() {
        for (request in requests.snapshot()) {
            clearAndRemove(request)
        }
        pendingRequests.clear()
    }

    /** Restarts failed requests and clears/restarts in-progress requests. */
    public fun restartRequests() {
        for (request in requests.snapshot()) {
            if (!request.isComplete && !request.isCleared) {
                request.clear()
                if (!isPaused) {
                    request.begin()
                } else {
                    pendingRequests.add(request)
                }
            }
        }
    }

    override fun toString(): String =
        "CoreRequestTracker{numRequests=${requests.size}, isPaused=$isPaused}"

    private companion object {
        private const val TAG = "CoreRequestTracker"
    }
}
