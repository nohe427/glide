package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import kotlin.reflect.KClass

/**
 * A [CoreResource] wrapper that defers any calls to [recycle] until [unlock] has been called.
 *
 * Used by [CoreDecodeJob] so decoded results can be delivered to callbacks immediately while
 * deferred disk-cache encoding completes safely before allowing the underlying resource to be
 * recycled.
 *
 * @param Z The type of resource wrapped by this instance.
 */
public class CoreLockedResource<Z : Any>(private val toWrap: CoreResource<Z>) :
    CoreResource<Z>, CoreInitializable {
    private val lock = ReentrantLock()
    private var isLocked: Boolean = true
    private var isRecycled: Boolean = false
    private var isWrappedRecycled: Boolean = false

    override val resourceClass: KClass<Z>
        get() = toWrap.resourceClass

    override fun get(): Z = toWrap.get()

    override val size: Int
        get() = toWrap.size

    override fun initialize() {
        (toWrap as? CoreInitializable)?.initialize()
    }

    /**
     * Releases the lock on the wrapped resource, immediately recycling it if [recycle] was called
     * while locked.
     *
     * @throws IllegalStateException if already unlocked.
     */
    public fun unlock() {
        lock.withLock {
            check(isLocked) { "Already unlocked" }
            isLocked = false
            if (isRecycled && !isWrappedRecycled) {
                isWrappedRecycled = true
                toWrap.recycle()
            }
        }
    }

    override fun recycle() {
        lock.withLock {
            check(!isWrappedRecycled) {
                "Cannot recycle a CoreLockedResource that has already been recycled"
            }
            isRecycled = true
            if (!isLocked) {
                isWrappedRecycled = true
                toWrap.recycle()
            }
        }
    }
}
