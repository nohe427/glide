package com.bumptech.glide.core.manager

import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.util.WeakSet

/**
 * Holds a weak set of active [CoreTarget]s and forwards lifecycle events ([onStart], [onStop],
 * [onDestroy]) safely over point-in-time snapshots.
 */
public class CoreTargetTracker {
    private val targets: WeakSet<CoreTarget<*, *>> = WeakSet()

    /** Begins tracking [target]. */
    public fun track(target: CoreTarget<*, *>) {
        targets.add(target)
    }

    /** Stops tracking [target]. */
    public fun untrack(target: CoreTarget<*, *>) {
        targets.remove(target)
    }

    /** Forwards [CoreTarget.onStart] to all currently live tracked targets. */
    public fun onStart() {
        for (target in targets.snapshot()) {
            target.onStart()
        }
    }

    /** Forwards [CoreTarget.onStop] to all currently live tracked targets. */
    public fun onStop() {
        for (target in targets.snapshot()) {
            target.onStop()
        }
    }

    /** Forwards [CoreTarget.onDestroy] to all currently live tracked targets. */
    public fun onDestroy() {
        for (target in targets.snapshot()) {
            target.onDestroy()
        }
    }

    /** Returns an immutable snapshot of all currently live tracked targets. */
    public val all: List<CoreTarget<*, *>>
        get() = targets.snapshot()

    /** Removes all tracked targets. */
    public fun clear() {
        targets.clear()
    }
}
