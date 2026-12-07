package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreKey
import kotlin.concurrent.Volatile
import kotlin.reflect.KClass

/**
 * Reference-counted wrapper around a [CoreResource] managed by [CoreEngine].
 *
 * Tracks active consumers via [acquire], [acquireIfInUse], and [release]. When the reference count
 * drops to zero, [ResourceListener.onResourceReleased] is invoked **after** releasing this
 * resource's internal lock to avoid lock-order inversions.
 *
 * @param Z The type of data returned by the wrapped [CoreResource].
 */
public class CoreEngineResource<Z : Any>(
    public val resource: CoreResource<Z>,
    public val isMemoryCacheable: Boolean,
    public val isRecyclable: Boolean,
    public val key: CoreKey,
    private val listener: ResourceListener,
) : CoreResource<Z> {
    /** Listener notified once all active consumers have released a [CoreEngineResource]. */
    public fun interface ResourceListener {
        /** Called after the reference count for [resource] under [key] reaches zero. */
        public fun onResourceReleased(key: CoreKey, resource: CoreEngineResource<*>)
    }

    private val lock = ReentrantLock()
    private var acquired: Int = 0
    private var isRecycled: Boolean = false

    /**
     * Internal anchor used by WasmJs [CoreActiveResources] to bind a `JsReference` to this
     * resource's lifetime. Remains `null` on JVM, Android, and Apple.
     */
    internal var platformWeakRefAnchor: Any? = null

    /**
     * Internal tracking token managed by [CoreActiveResources] under its lock to verify entry
     * identity and detect superseded activations across release or GC reaper races (`#104`).
     */
    @Volatile internal var activeResourceToken: Any? = null

    /** Returns the current active reference count. */
    public val acquiredCount: Int
        get() = lock.withLock { acquired }

    override val resourceClass: KClass<Z>
        get() = resource.resourceClass

    override fun get(): Z = resource.get()

    override val size: Int
        get() = resource.size

    override fun recycle() {
        lock.withLock {
            check(acquired <= 0) { "Cannot recycle a resource while it is still acquired" }
            check(!isRecycled) { "Cannot recycle a resource that has already been recycled" }
            isRecycled = true
            if (isRecyclable) {
                resource.recycle()
            }
        }
    }

    /**
     * Increments the active consumer reference count.
     *
     * @throws IllegalStateException if this resource has already been recycled.
     */
    public fun acquire() {
        lock.withLock {
            check(!isRecycled) { "Cannot acquire a recycled resource" }
            ++acquired
        }
    }

    /**
     * Acquires this resource only if at least one other consumer currently holds it.
     *
     * Preserves Glide `#5782`: once the count drops to zero, the releasing thread passes the
     * resource to [ResourceListener.onResourceReleased] (moving it into the memory cache).
     * Acquiring in that window would place an acquired resource into the memory cache, causing a
     * later eviction to throw from [recycle].
     *
     * @return `true` if acquired, `false` if no consumer currently holds this resource.
     */
    public fun acquireIfInUse(): Boolean =
        lock.withLock {
            if (acquired == 0) {
                return false
            }
            check(!isRecycled) { "Cannot acquire a recycled resource" }
            ++acquired
            true
        }

    /**
     * Decrements the active consumer reference count, notifying [listener] after releasing the
     * internal lock when the count reaches zero.
     *
     * @throws IllegalStateException if the resource is not currently acquired.
     */
    public fun release() {
        val shouldRelease =
            lock.withLock {
                check(acquired > 0) { "Cannot release a recycled or not yet acquired resource" }
                --acquired == 0
            }
        if (shouldRelease) {
            listener.onResourceReleased(key, this)
        }
    }

    override fun toString(): String =
        lock.withLock {
            "CoreEngineResource{" +
                "isMemoryCacheable=$isMemoryCacheable, " +
                "listener=$listener, " +
                "key=$key, " +
                "acquired=$acquired, " +
                "isRecycled=$isRecycled, " +
                "resource=$resource}"
        }
}
