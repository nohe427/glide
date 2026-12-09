package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.engine.cache.CoreDiskCache
import com.bumptech.glide.core.load.engine.cache.CoreMemoryCache
import com.bumptech.glide.core.load.engine.cache.NoOpDiskCache
import com.bumptech.glide.core.load.engine.cache.closeIfCloseable
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import kotlin.reflect.KClass
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive

/**
 * Hybrid synchronous-hit / structured-coroutine slow-path load coordinator for Glide's
 * multiplatform core.
 * - **Zero-allocation synchronous hot path:** [tryLoadFromMemory] (and the memory-hit path of
 *   [load]) checks [CoreActiveResources] (enforcing Glide `#5782`
 *   [CoreEngineResource.acquireIfInUse]) and [CoreMemoryCache] under [engineLock] with **zero
 *   coroutine launches** and **zero dispatcher hops**, returning after releasing [engineLock].
 * - **Structured async slow path:** On a memory miss, [load] joins an in-flight [CoreEngineJob] in
 *   [CoreJobs] or starts a new [CoreEngineJob] + [CoreDecodeJob] on the provided [CoroutineScope],
 *   returning a [JobHandle] whose [JobHandle.cancel] acquires [engineLock] atomically.
 * - **Lock-ordering invariants (`b/136032534`):** `requestLock -> engineLock -> { engineJobLock,
 *   activeResources.lock, memoryCache.lock }`; [CoreResourceCallback] methods are never invoked
 *   while holding [engineLock], and [CoreActiveResources] never holds its lock when invoking
 *   [CoreEngineResource.ResourceListener.onResourceReleased].
 * - **Eviction recycling (`b/145519760`):** [onResourceRemoved] delegates to [CoreResourceRecycler]
 *   with `forceNextFrame = true`.
 */
@Suppress("LongParameterList", "TooManyFunctions")
public class CoreEngine(
    private val memoryCache: CoreMemoryCache,
    private val diskCache: CoreDiskCache = NoOpDiskCache(),
    private val dispatchers: GlideDispatchers = GlideDispatchers.default(),
    isActiveResourceRetentionAllowed: Boolean = true,
    private val resourceRecycler: CoreResourceRecycler = CoreResourceRecycler(),
    private val decodePolicyHook: DecodePolicyHook = NoOpDecodePolicyHook,
    activeResources: CoreActiveResources? = null,
) :
    CoreEngineJobListener,
    CoreMemoryCache.ResourceRemovedListener,
    CoreEngineResource.ResourceListener {
    private val engineLock = ReentrantLock()
    private val jobs = CoreJobs()

    /** Active weakly-referenced resources currently held by consumers. */
    public val activeResources: CoreActiveResources =
        activeResources
            ?: CoreActiveResources(
                isActiveResourceRetentionAllowed = isActiveResourceRetentionAllowed,
                listener =
                    CoreEngineResource.ResourceListener { key, resource ->
                        onResourceReleased(key, resource)
                    },
            )

    init {
        memoryCache.setResourceRemovedListener(this)
    }

    /** Returns the number of currently in-flight [CoreEngineJob]s tracked by this engine. */
    public val activeJobCount: Int
        get() = engineLock.withLock { jobs.activeCount() }

    /**
     * Synchronously checks [activeResources] and [memoryCache] for [key] with zero coroutine
     * launches and zero dispatcher hops.
     *
     * When [isReleaseRaceFixEnabled] is `true`, active-resource hits acquire via
     * [CoreEngineResource.acquireIfInUse] (`#5782`) so a concurrently releasing resource whose
     * reference count has already reached zero is treated as a miss.
     *
     * @return an acquired [CoreEngineResource] on hit, or `null` on miss.
     */
    public fun tryLoadFromMemory(
        key: CoreKey,
        isMemoryCacheable: Boolean = true,
        isReleaseRaceFixEnabled: Boolean = true,
    ): CoreEngineResource<*>? =
        engineLock.withLock {
            loadFromMemoryLocked(key, isMemoryCacheable, isReleaseRaceFixEnabled)
        }

    /**
     * Loads a resource matching the given parameters:
     * 1. Attempts a zero-allocation synchronous hit from [activeResources] and [memoryCache]. On a
     *    hit, releases [engineLock], invokes [callback.onResourceReady] synchronously with
     *    [CoreDataSource.MEMORY_CACHE], and returns `null`.
     * 2. On a miss, joins an existing in-flight [CoreEngineJob] or launches a new
     *    [CoreEngineJob] + [CoreDecodeJob] on [scope], returning a [JobHandle] that can cancel this
     *    request.
     */
    @Suppress("LongMethod")
    public fun <R : Any> load(
        registry: CoreRegistry,
        model: Any,
        signature: CoreKey,
        width: Int,
        height: Int,
        resourceClass: KClass<*>,
        transcodeClass: KClass<R>,
        priority: CorePriority,
        diskCacheStrategy: CoreDiskCacheStrategy,
        transformations: Map<KClass<*>, CoreTransformation<*>>,
        isTransformationRequired: Boolean,
        isScaleOnlyOrNoTransform: Boolean,
        options: CoreOptions,
        isMemoryCacheable: Boolean,
        useUnlimitedSourcePool: Boolean,
        useAnimationPool: Boolean,
        onlyRetrieveFromCache: Boolean,
        callback: CoreResourceCallback,
        callbackExecutor: CoreCallbackExecutor,
        scope: CoroutineScope,
        isReleaseRaceFixEnabled: Boolean = true,
    ): JobHandle? {
        val engineKey =
            CoreEngineKey(
                model = model,
                signature = signature,
                width = width,
                height = height,
                resourceClass = resourceClass,
                transcodeClass = transcodeClass,
                transformations = transformations,
                options = options,
            )

        var memoryResource: CoreEngineResource<*>? = null
        var handle: JobHandle? = null
        var postUnlockDispatch: (() -> Unit)? = null
        var postUnlockStart: (() -> Unit)? = null

        engineLock.withLock {
            memoryResource =
                loadFromMemoryLocked(engineKey, isMemoryCacheable, isReleaseRaceFixEnabled)
            if (memoryResource == null) {
                val current = jobs.get(engineKey, onlyRetrieveFromCache)
                if (current != null) {
                    postUnlockDispatch = current.addCallbackDeferred(callback, callbackExecutor)
                    handle = JobHandle(callback, current)
                } else {
                    val registration =
                        createAndRegisterJobLocked(
                            engineKey,
                            registry,
                            model,
                            signature,
                            width,
                            height,
                            resourceClass,
                            transcodeClass,
                            priority,
                            diskCacheStrategy,
                            transformations,
                            isTransformationRequired,
                            isScaleOnlyOrNoTransform,
                            options,
                            isMemoryCacheable,
                            useUnlimitedSourcePool,
                            useAnimationPool,
                            onlyRetrieveFromCache,
                            callback,
                            callbackExecutor,
                            scope,
                        )
                    postUnlockDispatch = registration.postUnlockDispatch
                    postUnlockStart = registration.postUnlockStart
                    handle = JobHandle(callback, registration.engineJob)
                }
            }
        }

        // Never invoke CoreResourceCallback or start coroutines while holding engineLock
        // (b/136032534).
        val hit = memoryResource
        return if (hit != null) {
            callback.onResourceReady(
                resource = hit,
                dataSource = CoreDataSource.MEMORY_CACHE,
                isLoadedFromAlternateCacheKey = false,
            )
            null
        } else {
            postUnlockDispatch?.invoke()
            postUnlockStart?.invoke()
            handle
        }
    }

    private fun <R : Any> createAndRegisterJobLocked(
        engineKey: CoreEngineKey,
        registry: CoreRegistry,
        model: Any,
        signature: CoreKey,
        width: Int,
        height: Int,
        resourceClass: KClass<*>,
        transcodeClass: KClass<R>,
        priority: CorePriority,
        diskCacheStrategy: CoreDiskCacheStrategy,
        transformations: Map<KClass<*>, CoreTransformation<*>>,
        isTransformationRequired: Boolean,
        isScaleOnlyOrNoTransform: Boolean,
        options: CoreOptions,
        isMemoryCacheable: Boolean,
        useUnlimitedSourcePool: Boolean,
        useAnimationPool: Boolean,
        onlyRetrieveFromCache: Boolean,
        callback: CoreResourceCallback,
        callbackExecutor: CoreCallbackExecutor,
        scope: CoroutineScope,
    ): JobRegistration<R> {
        val engineJob =
            CoreEngineJob<R>(
                key = engineKey,
                isCacheable = isMemoryCacheable,
                onlyRetrieveFromCache = onlyRetrieveFromCache,
                engineJobListener = this,
                resourceListener = this,
            )
        val decodeHelper =
            CoreDecodeHelper(
                registry = registry,
                model = model,
                signature = signature,
                width = width,
                height = height,
                resourceClass = resourceClass,
                transcodeClass = transcodeClass,
                transformations = transformations,
                options = options,
                diskCacheStrategy = diskCacheStrategy,
                diskCache = diskCache,
                isTransformationRequired = isTransformationRequired,
                isScaleOnlyOrNoTransform = isScaleOnlyOrNoTransform,
                priority = priority,
            )
        val decodeJob =
            CoreDecodeJob(
                decodeHelper = decodeHelper,
                dispatchers = dispatchers,
                engineKey = engineKey,
                onlyRetrieveFromCache = onlyRetrieveFromCache,
                useUnlimitedSourcePool = useUnlimitedSourcePool,
                useAnimationPool = useAnimationPool,
                callback = engineJob,
                decodePolicyHook = decodePolicyHook,
            )
        if (scope.isActive) {
            jobs.put(engineKey, engineJob)
        }
        val postUnlockDispatch = engineJob.addCallbackDeferred(callback, callbackExecutor)
        val postUnlockStart = engineJob.startDeferred(decodeJob, scope)
        return JobRegistration(engineJob, postUnlockDispatch, postUnlockStart)
    }

    private class JobRegistration<R : Any>(
        val engineJob: CoreEngineJob<R>,
        val postUnlockDispatch: (() -> Unit)?,
        val postUnlockStart: (() -> Unit)?,
    )

    /** Releases a [CoreEngineResource] previously obtained from [load] or [tryLoadFromMemory]. */
    public fun release(resource: CoreResource<*>) {
        if (resource is CoreEngineResource<*>) {
            resource.release()
        } else {
            throw IllegalArgumentException("Cannot release anything but a CoreEngineResource")
        }
    }

    override fun onEngineJobComplete(
        engineJob: CoreEngineJob<*>,
        key: CoreKey,
        resource: CoreEngineResource<*>?,
    ) {
        engineLock.withLock {
            if (resource != null && resource.isMemoryCacheable) {
                activeResources.activate(key, resource)
            }
            jobs.removeIfCurrent(key, engineJob)
        }
    }

    override fun onEngineJobCancelled(engineJob: CoreEngineJob<*>, key: CoreKey) {
        engineLock.withLock { jobs.removeIfCurrent(key, engineJob) }
    }

    override fun onResourceRemoved(removed: CoreResource<*>) {
        // Avoid recursive RequestManager.clear() deadlocks when memory-cache eviction recycles a
        // resource (b/145519760).
        resourceRecycler.recycle(removed, forceNextFrame = true)
    }

    override fun onResourceReleased(key: CoreKey, resource: CoreEngineResource<*>) {
        var shouldRecycle = false
        engineLock.withLock {
            val outcome = activeResources.deactivateIfCurrent(key, resource)
            if (outcome == ActiveDeactivationOutcome.SUPERSEDED) {
                shouldRecycle = resource.acquiredCount <= 0
            } else if (resource.isMemoryCacheable) {
                memoryCache.put(key, resource)
            } else {
                shouldRecycle = true
            }
        }
        if (shouldRecycle) {
            resourceRecycler.recycle(resource, forceNextFrame = false)
        }
    }

    /** Clears all entries from the configured [CoreDiskCache]. */
    public suspend fun clearDiskCache() {
        diskCache.clear()
    }

    /** Shuts down [activeResources] background workers and closes [diskCache] if closeable. */
    public fun shutdown() {
        try {
            activeResources.shutdown()
        } finally {
            diskCache.closeIfCloseable()
        }
    }

    private fun loadFromMemoryLocked(
        key: CoreKey,
        isMemoryCacheable: Boolean,
        isReleaseRaceFixEnabled: Boolean,
    ): CoreEngineResource<*>? =
        if (!isMemoryCacheable) {
            null
        } else {
            loadFromActiveResourcesLocked(key, isReleaseRaceFixEnabled) ?: loadFromCacheLocked(key)
        }

    private fun loadFromActiveResourcesLocked(
        key: CoreKey,
        isReleaseRaceFixEnabled: Boolean,
    ): CoreEngineResource<*>? {
        val active = activeResources.get(key)
        return when {
            active == null -> null
            isReleaseRaceFixEnabled -> {
                // #5782: a count of zero means another thread already released the last hold and is
                // moving the resource into the memory cache. Treat as a miss.
                if (active.acquireIfInUse()) active else null
            }
            else -> {
                active.acquire()
                active
            }
        }
    }

    private fun loadFromCacheLocked(key: CoreKey): CoreEngineResource<*>? {
        val cached = getEngineResourceFromCacheLocked(key) ?: return null
        cached.acquire()
        activeResources.activate(key, cached)
        return cached
    }

    private fun getEngineResourceFromCacheLocked(key: CoreKey): CoreEngineResource<*>? {
        val cached = memoryCache.remove(key) ?: return null
        return if (cached is CoreEngineResource<*>) {
            cached
        } else {
            CoreEngineResource(
                resource = cached,
                isMemoryCacheable = true,
                isRecyclable = true,
                key = key,
                listener = this,
            )
        }
    }

    /**
     * Handle for an in-flight asynchronous load allowing the caller to detach and cancel if no
     * other callbacks remain.
     */
    public inner class JobHandle
    internal constructor(
        private val callback: CoreResourceCallback,
        private val engineJob: CoreEngineJob<*>,
    ) {
        /**
         * Detaches this request's callback under [engineLock] so no concurrent [load] can attach to
         * a cancelling [CoreEngineJob].
         */
        public fun cancel() {
            val toRelease =
                engineLock.withLock { engineJob.removeCallbackDeferringResourceRelease(callback) }
            toRelease?.release()
        }
    }
}
