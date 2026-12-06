package com.bumptech.glide.core.request

/**
 * Coordinates multiple [CoreRequest]s targeting the same
 * [com.bumptech.glide.core.request.target.CoreTarget].
 *
 * To avoid lock-ordering deadlocks, implementations track sub-request states via [RequestState]
 * instead of querying sub-request status getters (`isCleared`, `isRunning`, etc.) under locks.
 */
public interface CoreRequestCoordinator {
    /** Returns `true` if [request] is allowed to display its loaded resource on the target. */
    public fun canSetImage(request: CoreRequest): Boolean

    /** Returns `true` if [request] is allowed to notify target status changes (started/failed). */
    public fun canNotifyStatusChanged(request: CoreRequest): Boolean

    /** Returns `true` if [request] is allowed to notify target clear callbacks. */
    public fun canNotifyCleared(request: CoreRequest): Boolean

    /** Returns `true` if any coordinated [CoreRequest] has successfully set a resource. */
    public val isAnyResourceSet: Boolean

    /** Must be called when a coordinated [request] completes successfully. */
    public fun onRequestSuccess(request: CoreRequest)

    /** Must be called when a coordinated [request] fails. */
    public fun onRequestFailed(request: CoreRequest)

    /** Returns the topmost parent [CoreRequestCoordinator] in this hierarchy. */
    public val root: CoreRequestCoordinator

    /** Tracks the lifecycle state of an individual coordinated sub-request. */
    public enum class RequestState(
        /** `true` if this state is a terminal outcome ([SUCCESS] or [FAILED]). */
        public val isComplete: Boolean
    ) {
        RUNNING(false),
        PAUSED(false),
        CLEARED(false),
        SUCCESS(true),
        FAILED(true),
    }
}
