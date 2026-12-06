package com.bumptech.glide.core.request.target

/** A callback that must be invoked when a [CoreTarget] has determined its dimensions. */
public fun interface CoreSizeReadyCallback {
    /**
     * Called when the target's dimensions are known.
     *
     * @param width The target width in pixels, or [CoreTarget.SIZE_ORIGINAL].
     * @param height The target height in pixels, or [CoreTarget.SIZE_ORIGINAL].
     */
    public fun onSizeReady(width: Int, height: Int)
}
