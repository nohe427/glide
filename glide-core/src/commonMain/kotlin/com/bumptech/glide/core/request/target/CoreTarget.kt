package com.bumptech.glide.core.request.target

import com.bumptech.glide.core.request.CoreRequest
import com.bumptech.glide.core.request.transition.CoreTransition

/**
 * Platform-neutral target interface that receives resource loads and lifecycle events without
 * depending on Android's `Drawable` or `View`.
 *
 * @param R The type of resource the target can display.
 * @param P The platform-specific placeholder/error/fallback type (for example `Drawable`,
 *   `UIImage`, Compose `Painter`, or `Any`/`Unit` for headless consumers).
 */
public interface CoreTarget<R, P> {
    /**
     * Optional lifecycle callback invoked when the owning scope/screen starts (forwarded by
     * [com.bumptech.glide.core.manager.CoreTargetTracker]).
     */
    public fun onStart() {}

    /**
     * Optional lifecycle callback invoked when the owning scope/screen stops (forwarded by
     * [com.bumptech.glide.core.manager.CoreTargetTracker]).
     */
    public fun onStop() {}

    /**
     * Optional lifecycle callback invoked when the owning scope/screen is destroyed (forwarded by
     * [com.bumptech.glide.core.manager.CoreTargetTracker]).
     */
    public fun onDestroy() {}

    /**
     * Called when a load begins.
     *
     * @param placeholder Optional placeholder to display while loading, or `null`.
     */
    public fun onLoadStarted(placeholder: P?)

    /**
     * Mandatory lifecycle callback invoked when a load fails.
     *
     * Implementations must stop referencing any resource previously delivered to [onResourceReady]
     * before redrawing or modifying visibility.
     *
     * @param errorPlaceholder Optional error/fallback placeholder to display, or `null`.
     */
    public fun onLoadFailed(errorPlaceholder: P?)

    /**
     * Called when the resource load completes successfully.
     *
     * @param resource The loaded resource.
     * @param transition Optional [CoreTransition] to animate or apply [resource], or `null`.
     */
    public fun onResourceReady(resource: R, transition: CoreTransition<in R, *>?)

    /**
     * Mandatory lifecycle callback invoked when a load is cancelled and its resources are released.
     *
     * Implementations must drop references to any resource previously received in [onResourceReady]
     * before this method returns so recycled resources are never accessed.
     *
     * @param placeholder Optional placeholder to restore after clearing, or `null`.
     */
    public fun onLoadCleared(placeholder: P?)

    /**
     * Retrieves the size of this target and delivers the dimensions to [cb].
     *
     * @param cb Callback to notify once dimensions are available.
     */
    public fun getSize(cb: CoreSizeReadyCallback)

    /**
     * Removes [cb] from any pending size callbacks retained by this target.
     *
     * @param cb The callback to remove.
     */
    public fun removeCallback(cb: CoreSizeReadyCallback)

    /** The [CoreRequest] currently retained by this target, or `null` if none is associated. */
    public var request: CoreRequest?

    public companion object {
        /** Indicates that the resource should be loaded in its original unmodified dimensions. */
        public const val SIZE_ORIGINAL: Int = Int.MIN_VALUE

        /** Returns `true` if [dimension] is strictly positive or [SIZE_ORIGINAL]. */
        public fun isValidDimension(dimension: Int): Boolean =
            dimension > 0 || dimension == SIZE_ORIGINAL

        /** Returns `true` if both [width] and [height] are valid target dimensions. */
        public fun isValidDimensions(width: Int, height: Int): Boolean =
            isValidDimension(width) && isValidDimension(height)
    }
}
