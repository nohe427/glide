package com.bumptech.glide.core.request

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.request.CoreRequestCoordinator.RequestState
import kotlin.concurrent.Volatile

/**
 * Coordinates two concurrent [CoreRequest]s that load a thumbnail and a full-size resource into the
 * same target.
 *
 * When [clearAndPauseFullBeforeThumb] is `true` (the default), [clear] clears `full` before `thumb`
 * so `target.onLoadCleared()` executes before the thumbnail releases/recycles its resource, and
 * [pause] mirrors the same order for symmetry.
 */
@Suppress("TooManyFunctions")
public open class CoreThumbnailRequestCoordinator(
    private val requestLock: ReentrantLock,
    private val parent: CoreRequestCoordinator? = null,
    /**
     * When `true`, clears and pauses [full] before [thumb] so `onLoadCleared()` runs before the
     * thumbnail resource is released.
     */
    public val clearAndPauseFullBeforeThumb: Boolean = true,
) : CoreRequestCoordinator, CoreRequest {
    @Volatile private var full: CoreRequest? = null
    @Volatile private var thumb: CoreRequest? = null

    private var fullState: RequestState = RequestState.CLEARED
    private var thumbState: RequestState = RequestState.CLEARED
    private var isRunningDuringBegin: Boolean = false

    /** Internal anchor used by WasmJs `WeakSet` to bind a `JsReference` to this coordinator. */
    internal var platformWeakRefAnchor: Any? = null

    /** Binds the [full] and [thumb] requests managed by this coordinator. */
    public fun setRequests(full: CoreRequest, thumb: CoreRequest) {
        this.full = full
        this.thumb = thumb
    }

    override fun canSetImage(request: CoreRequest): Boolean =
        requestLock.withLock {
            parentCanSetImageLocked() && (request == full || fullState != RequestState.SUCCESS)
        }

    override fun canNotifyStatusChanged(request: CoreRequest): Boolean =
        requestLock.withLock {
            parentCanNotifyStatusChangedLocked() && request == full && !isAnyResourceSet
        }

    override fun canNotifyCleared(request: CoreRequest): Boolean =
        requestLock.withLock {
            parentCanNotifyClearedLocked() && request == full && fullState != RequestState.PAUSED
        }

    override val isAnyResourceSet: Boolean
        get() =
            requestLock.withLock {
                (thumb?.isAnyResourceSet == true) || (full?.isAnyResourceSet == true)
            }

    override fun onRequestSuccess(request: CoreRequest) {
        requestLock.withLock {
            if (request == thumb) {
                thumbState = RequestState.SUCCESS
                return
            }
            fullState = RequestState.SUCCESS
            parent?.onRequestSuccess(this)
            // Only clear the thumb if it has not yet completed; a completed thumb may still be
            // displayed as a cross-fade layer on the target.
            if (!thumbState.isComplete) {
                requireThumb().clear()
            }
        }
    }

    override fun onRequestFailed(request: CoreRequest) {
        requestLock.withLock {
            if (request != full) {
                thumbState = RequestState.FAILED
                return
            }
            fullState = RequestState.FAILED
            parent?.onRequestFailed(this)
        }
    }

    override val root: CoreRequestCoordinator
        get() = requestLock.withLock { parent?.root ?: this }

    override fun begin() {
        requestLock.withLock {
            isRunningDuringBegin = true
            try {
                // If full has already completed, avoid restarting thumb unnecessarily.
                if (fullState != RequestState.SUCCESS && thumbState != RequestState.RUNNING) {
                    thumbState = RequestState.RUNNING
                    requireThumb().begin()
                }
                if (isRunningDuringBegin && fullState != RequestState.RUNNING) {
                    fullState = RequestState.RUNNING
                    requireFull().begin()
                }
            } finally {
                isRunningDuringBegin = false
            }
        }
    }

    override fun clear() {
        requestLock.withLock {
            isRunningDuringBegin = false
            fullState = RequestState.CLEARED
            thumbState = RequestState.CLEARED
            if (clearAndPauseFullBeforeThumb) {
                // Clear full before thumb so target.onLoadCleared() runs before thumb releases its
                // resource (matching CoreErrorRequestCoordinator.clear()).
                requireFull().clear()
                requireThumb().clear()
            } else {
                requireThumb().clear()
                requireFull().clear()
            }
        }
    }

    override fun pause() {
        requestLock.withLock {
            if (clearAndPauseFullBeforeThumb) {
                pauseFullLocked()
                pauseThumbLocked()
            } else {
                pauseThumbLocked()
                pauseFullLocked()
            }
        }
    }

    override val isRunning: Boolean
        get() = requestLock.withLock { fullState == RequestState.RUNNING }

    override val isComplete: Boolean
        get() = requestLock.withLock { fullState == RequestState.SUCCESS }

    override val isCleared: Boolean
        get() = requestLock.withLock { fullState == RequestState.CLEARED }

    override fun isEquivalentTo(other: CoreRequest?): Boolean {
        if (other !is CoreThumbnailRequestCoordinator) {
            return false
        }
        val localFull = full
        val localThumb = thumb
        val otherFull = other.full
        val otherThumb = other.thumb
        val fullMatches =
            if (localFull == null) otherFull == null else localFull.isEquivalentTo(otherFull)
        val thumbMatches =
            if (localThumb == null) otherThumb == null else localThumb.isEquivalentTo(otherThumb)
        return fullMatches && thumbMatches
    }

    private fun pauseThumbLocked() {
        if (!thumbState.isComplete) {
            thumbState = RequestState.PAUSED
            requireThumb().pause()
        }
    }

    private fun pauseFullLocked() {
        if (!fullState.isComplete) {
            fullState = RequestState.PAUSED
            requireFull().pause()
        }
    }

    private fun parentCanSetImageLocked(): Boolean = parent == null || parent.canSetImage(this)

    private fun parentCanNotifyClearedLocked(): Boolean =
        parent == null || parent.canNotifyCleared(this)

    private fun parentCanNotifyStatusChangedLocked(): Boolean =
        parent == null || parent.canNotifyStatusChanged(this)

    private fun requireFull(): CoreRequest =
        checkNotNull(full) { "Full request not set; call setRequests() first" }

    private fun requireThumb(): CoreRequest =
        checkNotNull(thumb) { "Thumb request not set; call setRequests() first" }
}
