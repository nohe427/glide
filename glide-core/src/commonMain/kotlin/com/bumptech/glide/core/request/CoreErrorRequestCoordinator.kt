package com.bumptech.glide.core.request

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.request.CoreRequestCoordinator.RequestState
import kotlin.concurrent.Volatile

/**
 * Runs a single primary [CoreRequest] until it completes and starts a fallback error [CoreRequest]
 * only if the primary request fails.
 *
 * Multiplatform port of Glide's `ErrorRequestCoordinator` synchronized via [ReentrantLock].
 */
@Suppress("TooManyFunctions")
public class CoreErrorRequestCoordinator(
    private val requestLock: ReentrantLock,
    private val parent: CoreRequestCoordinator? = null,
) : CoreRequestCoordinator, CoreRequest {
    @Volatile private var primary: CoreRequest? = null
    @Volatile private var error: CoreRequest? = null

    private var primaryState: RequestState = RequestState.CLEARED
    private var errorState: RequestState = RequestState.CLEARED

    /** Internal anchor used by WasmJs `WeakSet` to bind a `JsReference` to this coordinator. */
    internal var platformWeakRefAnchor: Any? = null

    /** Binds the [primary] and fallback [error] requests managed by this coordinator. */
    public fun setRequests(primary: CoreRequest, error: CoreRequest) {
        this.primary = primary
        this.error = error
    }

    override fun begin() {
        requestLock.withLock {
            if (primaryState != RequestState.RUNNING) {
                primaryState = RequestState.RUNNING
                requirePrimary().begin()
            }
        }
    }

    override fun clear() {
        requestLock.withLock {
            primaryState = RequestState.CLEARED
            requirePrimary().clear()
            // Do not check primary's failed state because clear() above resets primaryState.
            if (errorState != RequestState.CLEARED) {
                errorState = RequestState.CLEARED
                requireError().clear()
            }
        }
    }

    override fun pause() {
        requestLock.withLock {
            if (primaryState == RequestState.RUNNING) {
                primaryState = RequestState.PAUSED
                requirePrimary().pause()
            }
            if (errorState == RequestState.RUNNING) {
                errorState = RequestState.PAUSED
                requireError().pause()
            }
        }
    }

    override val isRunning: Boolean
        get() =
            requestLock.withLock {
                primaryState == RequestState.RUNNING || errorState == RequestState.RUNNING
            }

    override val isComplete: Boolean
        get() =
            requestLock.withLock {
                primaryState == RequestState.SUCCESS || errorState == RequestState.SUCCESS
            }

    override val isCleared: Boolean
        get() =
            requestLock.withLock {
                primaryState == RequestState.CLEARED && errorState == RequestState.CLEARED
            }

    override fun isEquivalentTo(other: CoreRequest?): Boolean {
        if (other !is CoreErrorRequestCoordinator) {
            return false
        }
        val localPrimary = primary
        val localError = error
        val otherPrimary = other.primary
        val otherError = other.error
        val primaryMatches =
            if (localPrimary == null) otherPrimary == null
            else localPrimary.isEquivalentTo(otherPrimary)
        val errorMatches =
            if (localError == null) otherError == null else localError.isEquivalentTo(otherError)
        return primaryMatches && errorMatches
    }

    override fun canSetImage(request: CoreRequest): Boolean =
        requestLock.withLock { parentCanSetImageLocked() }

    override fun canNotifyStatusChanged(request: CoreRequest): Boolean =
        requestLock.withLock {
            parentCanNotifyStatusChangedLocked() && isValidRequestForStatusChangedLocked(request)
        }

    override fun canNotifyCleared(request: CoreRequest): Boolean =
        requestLock.withLock { parentCanNotifyClearedLocked() && request == primary }

    override val isAnyResourceSet: Boolean
        get() =
            requestLock.withLock {
                (primary?.isAnyResourceSet == true) || (error?.isAnyResourceSet == true)
            }

    override fun onRequestSuccess(request: CoreRequest) {
        requestLock.withLock {
            if (request == primary) {
                primaryState = RequestState.SUCCESS
            } else if (request == error) {
                errorState = RequestState.SUCCESS
            }
            parent?.onRequestSuccess(this)
        }
    }

    override fun onRequestFailed(request: CoreRequest) {
        requestLock.withLock {
            if (request != error) {
                primaryState = RequestState.FAILED
                if (errorState != RequestState.RUNNING) {
                    errorState = RequestState.RUNNING
                    requireError().begin()
                }
                return
            }

            errorState = RequestState.FAILED
            parent?.onRequestFailed(this)
        }
    }

    override val root: CoreRequestCoordinator
        get() = requestLock.withLock { parent?.root ?: this }

    private fun parentCanSetImageLocked(): Boolean = parent == null || parent.canSetImage(this)

    private fun parentCanNotifyClearedLocked(): Boolean =
        parent == null || parent.canNotifyCleared(this)

    private fun parentCanNotifyStatusChangedLocked(): Boolean =
        parent == null || parent.canNotifyStatusChanged(this)

    private fun isValidRequestForStatusChangedLocked(request: CoreRequest): Boolean =
        if (primaryState != RequestState.FAILED) {
            request == primary
        } else {
            // Avoid calling onLoadStarted twice when transitioning from failed primary to error.
            request == error &&
                (errorState == RequestState.SUCCESS || errorState == RequestState.FAILED)
        }

    private fun requirePrimary(): CoreRequest =
        checkNotNull(primary) { "Primary request not set; call setRequests() first" }

    private fun requireError(): CoreRequest =
        checkNotNull(error) { "Error request not set; call setRequests() first" }
}
