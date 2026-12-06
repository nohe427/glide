package com.bumptech.glide.core.request

/** A request that loads a resource for a target. */
public interface CoreRequest {
    /** Starts a synchronous memory-hit or asynchronous resource load. */
    public fun begin()

    /**
     * Cancels any in-progress load, releases resources held by this request, notifies the target to
     * clear its displayed resource when permitted, and marks the request as cleared.
     *
     * Cleared requests may be restarted with a subsequent call to [begin].
     */
    public fun clear()

    /**
     * Pauses an in-progress request without clearing already-completed resources (such as a
     * completed thumbnail).
     */
    public fun pause()

    /** Returns `true` if this request is currently running and has not completed or failed. */
    public val isRunning: Boolean

    /** Returns `true` if this request has completed successfully. */
    public val isComplete: Boolean

    /** Returns `true` if this request has been cleared. */
    public val isCleared: Boolean

    /**
     * Returns `true` if any resource (such as a thumbnail or full resource) is currently set on the
     * target for this request.
     */
    public val isAnyResourceSet: Boolean

    /**
     * Returns `true` if this request is equivalent to [other] (same model, dimensions, transcode
     * class, options, priority, and listener count without comparing listener identity, `#2663`).
     */
    public fun isEquivalentTo(other: CoreRequest?): Boolean
}
