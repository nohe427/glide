package com.bumptech.glide.core

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreCallbackExecutor
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreEngine
import com.bumptech.glide.core.load.engine.CoreEngineKey
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.CoreResourceCallback
import com.bumptech.glide.core.load.engine.CoreResourceRecycler
import com.bumptech.glide.core.load.engine.DecodePolicyHook
import com.bumptech.glide.core.load.engine.MainFrameScheduler
import com.bumptech.glide.core.load.engine.NoOpDecodePolicyHook
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.engine.cache.CoreDiskCache
import com.bumptech.glide.core.load.engine.cache.CoreMemoryCache
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.engine.cache.NoOpDiskCache
import com.bumptech.glide.core.load.engine.createDefaultMainFrameScheduler
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.request.CoreExperimentalRequestListener
import com.bumptech.glide.core.request.CoreRequest
import com.bumptech.glide.core.request.CoreRequestListener
import com.bumptech.glide.core.request.CoreSingleRequest
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.request.target.CoreSizeReadyCallback
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.request.transition.CoreTransition
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Callback SPI for external platform memory pools (such as platform bitmap pools) registered with
 * [GlideCore.Builder.registerPoolCleaner] so [GlideCore.clearMemory], [GlideCore.trimMemory], and
 * [GlideCore.setMemoryCategory] clean them in strict `#687` order (after [GlideCore.memoryCache]).
 */
public interface CoreMemoryPoolCleaner {
    /** Evicts all pooled resources from this pool. */
    public fun clearMemory()

    /** Trims this pool in response to [pressure]. */
    public fun trimMemory(pressure: MemoryPressure)

    /** Adjusts this pool's maximum size by [multiplier]. */
    public fun setSizeMultiplier(multiplier: Float) {}
}

/**
 * Reflection-free module SPI for configuring [GlideCore.Builder] and registering components on
 * [CoreRegistry] across all KMP targets (replacing legacy manifest and reflection discovery).
 */
public interface GlideCoreModule {
    /** Applies builder-level options before [GlideCore] is constructed. */
    public fun applyOptions(builder: GlideCore.Builder) {}

    /** Registers custom loaders, decoders, encoders, transcoders, or parsers on [registry]. */
    public fun registerComponents(core: GlideCore, registry: CoreRegistry) {}
}

/**
 * Reflection-free multiplatform entry point for Glide's shared core pipeline, providing
 * coroutines-first [execute], [loadFlow], [preload], and [enqueuePreload] APIs alongside strict
 * `#687` memory-cache-before-pools cleanup ordering.
 */
@Suppress("LongParameterList", "TooManyFunctions")
public class GlideCore
internal constructor(
    /** Component registry for model loaders, decoders, encoders, transcoders, and parsers. */
    public val registry: CoreRegistry,
    /** Hybrid synchronous-hit / structured-coroutine load engine. */
    public val engine: CoreEngine,
    /** In-memory cache storing inactive decoded resources. */
    public val memoryCache: CoreMemoryCache,
    /** Persistent disk cache storing encoded source data and/or transformed resources. */
    public val diskCache: CoreDiskCache,
    /** Primitive `ByteArray`/`IntArray` LRU pool. */
    public val arrayPool: CoreLruArrayPool,
    /** Multiplatform coroutine dispatchers and priority concurrency gates. */
    public val dispatchers: GlideDispatchers,
    /** Strictly asynchronous next-frame scheduler for deferred resource recycling and cleanup. */
    public val mainFrameScheduler: MainFrameScheduler,
    /** Default [RequestConfig] used when an [ImageRequest] uses [RequestConfig.DEFAULT]. */
    public val defaultRequestConfig: RequestConfig,
    private val poolCleaners: List<CoreMemoryPoolCleaner>,
) {
    private val memoryCategoryLock = ReentrantLock()
    private var currentMemoryCategory: CoreMemoryCategory = CoreMemoryCategory.NORMAL
    private val shutdownHooksLock = ReentrantLock()
    private val shutdownHooks = ArrayList<() -> Unit>()
    private val engineScope: CoroutineScope =
        CoroutineScope(SupervisorJob() + dispatchers.sourceDispatcher)

    /** Returns the currently active [CoreMemoryCategory]. */
    public val memoryCategory: CoreMemoryCategory
        get() = memoryCategoryLock.withLock { currentMemoryCategory }

    /**
     * Executes [request] and returns a [GlideResult]:
     * - **Zero-suspension synchronous fast path:** Checks [CoreEngine.tryLoadFromMemory] directly
     *   before entering `suspendCancellableCoroutine`. On a memory hit, returns immediately with
     *   zero coroutine allocations and zero dispatcher hops.
     * - **Cancellation-safe async slow path:** On a miss, suspends cleanly and guarantees that
     *   `CancellationException` cancels the active `CoreEngine.JobHandle` and releases any
     *   concurrently delivered `CoreEngineResource` so cancelled loads never leak resources.
     *
     * Callers receiving [GlideResult.Success] should call [GlideResult.Success.release] (or
     * [GlideResult.Success.close] via `use { ... }`) once done using [GlideResult.Success.value].
     */
    @Throws(CoreGlideException::class, CancellationException::class)
    @Suppress("LongMethod")
    public suspend fun <R : Any> execute(request: ImageRequest<R>): GlideResult<R> {
        currentCoroutineContext().ensureActive()
        val model = request.model
        val config = resolveConfig(request.config, model)
        if (model == null) {
            val exception = CoreGlideException("Received null model")
            notifyListenersLoadFailed<R>(config, exception, null)
            return GlideResult.Failure(exception)
        }

        val effectiveWidth = maybeApplySizeMultiplier(config.overrideWidth, config.sizeMultiplier)
        val effectiveHeight = maybeApplySizeMultiplier(config.overrideHeight, config.sizeMultiplier)

        val engineKey =
            CoreEngineKey(
                model = model,
                signature = config.signature,
                width = effectiveWidth,
                height = effectiveHeight,
                resourceClass = request.resourceClass,
                transcodeClass = request.transcodeClass,
                transformations = config.internalTransformations,
                options = config.internalOptions,
            )

        notifyListenersRequestStarted(config, model)

        // Zero-suspension synchronous memory hit fast path.
        val memoryHit = engine.tryLoadFromMemory(engineKey, config.isMemoryCacheable)
        return if (memoryHit != null) {
            handleSynchronousHit(request, config, model, memoryHit)
        } else {
            executeAsync(request, config, model, effectiveWidth, effectiveHeight)
        }
    }

    @Suppress("LongMethod", "TooGenericExceptionCaught")
    private suspend fun <R : Any> executeAsync(
        request: ImageRequest<R>,
        config: RequestConfig,
        model: Any,
        effectiveWidth: Int,
        effectiveHeight: Int,
    ): GlideResult<R> {
        val requestJob = request.scope?.coroutineContext?.get(Job)
        requestJob?.ensureActive()

        return suspendCancellableCoroutine { cont ->
            val stateLock = ReentrantLock()
            var cancelled = false
            var completed = false
            var jobHandle: CoreEngine.JobHandle? = null
            var scopeRegistration: DisposableHandle? = null

            val callback =
                object : CoreResourceCallback {
                    override val lock: ReentrantLock = stateLock

                    override fun onResourceReady(
                        resource: CoreResource<*>,
                        dataSource: CoreDataSource,
                        isLoadedFromAlternateCacheKey: Boolean,
                    ) {
                        var toReleaseImmediately: CoreResource<*>? = null
                        var successResult: GlideResult.Success<R>? = null
                        var failureResult: GlideResult.Failure? = null
                        var registrationToDispose: DisposableHandle? = null

                        stateLock.withLock {
                            if (cancelled || completed) {
                                toReleaseImmediately = resource
                            } else {
                                completed = true
                                registrationToDispose = scopeRegistration
                                scopeRegistration = null
                                val received = resource.get()
                                if (!request.transcodeClass.isInstance(received)) {
                                    toReleaseImmediately = resource
                                    failureResult =
                                        GlideResult.Failure(
                                            CoreGlideException(
                                                "Expected to receive an object of " +
                                                    "${request.transcodeClass} but instead got " +
                                                    "${received::class}{$received} inside " +
                                                    "Resource{$resource}."
                                            )
                                        )
                                } else {
                                    @Suppress("UNCHECKED_CAST") val typed = received as R
                                    val releaseHandle = ResourceReleaseHandle {
                                        engine.release(resource)
                                    }
                                    successResult =
                                        GlideResult.Success(
                                            value = typed,
                                            dataSource = dataSource,
                                            isFirstResource = true,
                                            releaseHandle = releaseHandle,
                                        )
                                }
                            }
                        }

                        registrationToDispose?.dispose()
                        if (toReleaseImmediately != null) {
                            engine.release(toReleaseImmediately)
                        }

                        val success = successResult
                        val failure = failureResult
                        if (success != null) {
                            var listenerFailed = false
                            try {
                                notifyListenersResourceReady(
                                    config = config,
                                    resource = success.value,
                                    model = model,
                                    dataSource = success.dataSource,
                                    isAlternateCacheKey = isLoadedFromAlternateCacheKey,
                                )
                            } catch (t: Throwable) {
                                listenerFailed = true
                                success.release()
                                cont.resumeWith(Result.failure(t))
                            }
                            if (!listenerFailed) {
                                // If cont was cancelled concurrently or before resuming, release
                                // the acquired engine resource so cancelled loads never leak.
                                cont.resume(success) { _, value, _ -> value.release() }
                            }
                        } else if (failure != null) {
                            var listenerFailed = false
                            try {
                                notifyListenersLoadFailed<R>(config, failure.exception, model)
                            } catch (t: Throwable) {
                                listenerFailed = true
                                cont.resumeWith(Result.failure(t))
                            }
                            if (!listenerFailed) {
                                cont.resume(failure) { _, _, _ -> }
                            }
                        }
                    }

                    override fun onLoadFailed(e: CoreGlideException) {
                        var registrationToDispose: DisposableHandle? = null
                        val shouldResume =
                            stateLock.withLock {
                                if (cancelled || completed) {
                                    false
                                } else {
                                    completed = true
                                    registrationToDispose = scopeRegistration
                                    scopeRegistration = null
                                    true
                                }
                            }
                        registrationToDispose?.dispose()
                        if (shouldResume) {
                            try {
                                notifyListenersLoadFailed<R>(config, e, model)
                            } catch (t: Throwable) {
                                cont.resumeWith(Result.failure(t))
                                return
                            }
                            cont.resume(GlideResult.Failure(e)) { _, _, _ -> }
                        }
                    }
                }

            cont.invokeOnCancellation {
                var registrationToDispose: DisposableHandle? = null
                val handleToCancel =
                    stateLock.withLock {
                        cancelled = true
                        registrationToDispose = scopeRegistration
                        scopeRegistration = null
                        val current = jobHandle
                        jobHandle = null
                        current
                    }
                registrationToDispose?.dispose()
                handleToCancel?.cancel()
            }

            val registration =
                requestJob?.invokeOnCompletion { cause ->
                    if (cause != null) {
                        cont.cancel(toCancellationException(cause))
                    }
                }
            if (registration != null) {
                val disposeNow =
                    stateLock.withLock {
                        if (cancelled || completed) {
                            true
                        } else {
                            scopeRegistration = registration
                            false
                        }
                    }
                if (disposeNow) {
                    registration.dispose()
                }
            }

            if (stateLock.withLock { cancelled }) {
                return@suspendCancellableCoroutine
            }

            val handle =
                engine.load(
                    registry = registry,
                    model = model,
                    signature = config.signature,
                    width = effectiveWidth,
                    height = effectiveHeight,
                    resourceClass = request.resourceClass,
                    transcodeClass = request.transcodeClass,
                    priority = config.priority,
                    diskCacheStrategy = config.diskCacheStrategy,
                    transformations = config.internalTransformations,
                    isTransformationRequired = config.isTransformationRequired,
                    isScaleOnlyOrNoTransform = config.isScaleOnlyOrNoTransform,
                    options = config.internalOptions,
                    isMemoryCacheable = config.isMemoryCacheable,
                    useUnlimitedSourcePool = config.useUnlimitedSourceExecutorPool,
                    useAnimationPool = config.useAnimationPool,
                    onlyRetrieveFromCache = config.onlyRetrieveFromCache,
                    callback = callback,
                    callbackExecutor = CoreCallbackExecutor.DIRECT,
                    scope = engineScope,
                )

            if (handle != null) {
                val cancelImmediately =
                    stateLock.withLock {
                        if (cancelled || completed) {
                            true
                        } else {
                            jobHandle = handle
                            false
                        }
                    }
                if (cancelImmediately) {
                    handle.cancel()
                }
            }
        }
    }

    /**
     * Returns a cold [Flow] emitting [LoadState.Loading] (with the configured placeholder token),
     * followed by [LoadState.Success] or [LoadState.Failure].
     *
     * While a [LoadState.Success] value is active, the underlying `CoreEngineResource` remains
     * acquired to protect it from recycling. When the collector cancels (for example when a list
     * row scrolls off-screen or `first {}` / `collectLatest {}` terminates), `awaitClose` cancels
     * any in-flight load and releases any held resource cleanly.
     */
    public fun <R : Any> loadFlow(request: ImageRequest<R>): Flow<LoadState<R>> = callbackFlow {
        val config = resolveConfig(request.config, request.model)
        val requestJob = request.scope?.coroutineContext?.get(Job)
        if (requestJob != null && !requestJob.isActive) {
            cancel(CancellationException("Request scope was cancelled"))
            return@callbackFlow
        }

        trySend(LoadState.Loading(config.placeholderToken))

        val flowTarget =
            FixedSizeCoreTarget<R>(width = config.overrideWidth, height = config.overrideHeight)

        val targetListener =
            object : CoreRequestListener<R> {
                override fun onLoadFailed(
                    e: CoreGlideException?,
                    model: Any?,
                    target: CoreTarget<R, *>,
                    isFirstResource: Boolean,
                ): Boolean {
                    val errorToken = resolveErrorToken(model, config)
                    val exception = e ?: CoreGlideException("Load failed for [$model]")
                    trySend(LoadState.Failure(exception = exception, errorToken = errorToken))
                    close()
                    return true
                }

                override fun onResourceReady(
                    resource: R,
                    model: Any,
                    target: CoreTarget<R, *>,
                    dataSource: CoreDataSource,
                    isFirstResource: Boolean,
                ): Boolean {
                    trySend(
                        LoadState.Success(
                            value = resource,
                            dataSource = dataSource,
                            isFirstResource = isFirstResource,
                        )
                    )
                    return true
                }
            }

        val singleRequest =
            CoreSingleRequest(
                registry = registry,
                engine = engine,
                model = request.model,
                transcodeClass = request.transcodeClass,
                resourceClass = request.resourceClass,
                requestConfig = config,
                target = flowTarget,
                scope = engineScope,
                targetListener = targetListener,
                callbackExecutor = CoreCallbackExecutor.DIRECT,
            )
        flowTarget.request = singleRequest
        val scopeRegistration =
            requestJob?.invokeOnCompletion { cause ->
                if (cause != null) {
                    cancel(toCancellationException(cause))
                }
            }
        singleRequest.begin()

        awaitClose {
            scopeRegistration?.dispose()
            singleRequest.clear()
        }
    }

    /**
     * Suspends until [request] completes and releases the loaded resource back into [memoryCache]
     * so subsequent loads hit memory synchronously.
     *
     * If cancelled via `CancellationException`, cancels the in-flight load and releases any
     * acquired resource cleanly.
     */
    @Throws(CoreGlideException::class, CancellationException::class)
    public suspend fun preload(request: ImageRequest<*>) {
        preloadTyped(request)
    }

    /**
     * Starts [request] asynchronously without suspending and returns the active [CoreRequest] so
     * callers can track or cancel it. Once the resource finishes loading, it is cleared on the next
     * frame via [mainFrameScheduler] so the entry moves into [memoryCache].
     */
    public fun enqueuePreload(request: ImageRequest<*>): CoreRequest = enqueuePreloadTyped(request)

    /**
     * Evicts all cached memory entries.
     *
     * **Strict `#687` ordering:** Clears [memoryCache] BEFORE registered [CoreMemoryPoolCleaner]s
     * and [arrayPool] so resources evicted from [memoryCache] return cleanly to pools before pools
     * are flushed.
     */
    public fun clearMemory() {
        memoryCache.clearMemory()
        for (cleaner in poolCleaners) {
            cleaner.clearMemory()
        }
        arrayPool.clearMemory()
    }

    /**
     * Trims memory usage in response to [pressure].
     *
     * **Strict `#687` ordering:** Trims [memoryCache] BEFORE registered [CoreMemoryPoolCleaner]s
     * and [arrayPool] so evicted resources returned to pools are trimmed too.
     */
    public fun trimMemory(pressure: MemoryPressure) {
        memoryCache.trimMemory(pressure)
        for (cleaner in poolCleaners) {
            cleaner.trimMemory(pressure)
        }
        arrayPool.trimMemory(pressure)
    }

    /**
     * Adjusts memory cache and registered pool capacities according to [category] and returns the
     * previous [CoreMemoryCategory].
     *
     * **Strict `#687` ordering:** Resizes [memoryCache] BEFORE registered [CoreMemoryPoolCleaner]s.
     */
    public fun setMemoryCategory(category: CoreMemoryCategory): CoreMemoryCategory {
        memoryCache.setSizeMultiplier(category.multiplier)
        for (cleaner in poolCleaners) {
            cleaner.setSizeMultiplier(category.multiplier)
        }
        return memoryCategoryLock.withLock {
            val previous = currentMemoryCategory
            currentMemoryCategory = category
            previous
        }
    }

    /** Clears all entries from [diskCache]. */
    @Throws(CoreGlideException::class, CancellationException::class)
    public suspend fun clearDiskCache() {
        engine.clearDiskCache()
    }

    /** Cancels internal background jobs and shuts down [engine] active-resource workers. */
    public fun shutdown() {
        val hooks =
            shutdownHooksLock.withLock {
                val snapshot = ArrayList(shutdownHooks)
                shutdownHooks.clear()
                snapshot
            }
        for (hook in hooks) {
            hook()
        }
        engineScope.cancel()
        engine.shutdown()
    }

    /**
     * Registers a cleanup [hook] to be invoked once when [shutdown] is called.
     *
     * Integration modules (such as `:glide-ktor`) can use this to release internal coroutine
     * scopes, request coalescers, or caller-opted-in HTTP clients cleanly on teardown.
     */
    public fun registerShutdownHook(hook: () -> Unit) {
        shutdownHooksLock.withLock { shutdownHooks.add(hook) }
    }

    private suspend fun <R : Any> preloadTyped(request: ImageRequest<R>) {
        val result = execute(request)
        if (result is GlideResult.Success<R>) {
            result.release()
        }
    }

    private fun <R : Any> enqueuePreloadTyped(request: ImageRequest<R>): CoreRequest {
        val config = resolveConfig(request.config, request.model)
        val target =
            PreloadCoreTarget<R>(
                width = config.overrideWidth,
                height = config.overrideHeight,
                mainFrameScheduler = mainFrameScheduler,
            )
        val singleRequest =
            CoreSingleRequest(
                registry = registry,
                engine = engine,
                model = request.model,
                transcodeClass = request.transcodeClass,
                resourceClass = request.resourceClass,
                requestConfig = config,
                target = target,
                scope = engineScope,
                callbackExecutor = CoreCallbackExecutor.DIRECT,
            )
        target.request = singleRequest
        val requestJob = request.scope?.coroutineContext?.get(Job)
        if (requestJob != null) {
            val registration =
                requestJob.invokeOnCompletion { cause ->
                    if (cause != null) {
                        singleRequest.clear()
                    }
                }
            target.onTerminal = { registration.dispose() }
            if (!requestJob.isActive) {
                target.disposeScopeRegistration()
                singleRequest.clear()
            } else {
                singleRequest.begin()
                if (!singleRequest.isRunning) {
                    target.disposeScopeRegistration()
                }
            }
        } else {
            singleRequest.begin()
        }
        return singleRequest
    }

    private fun toCancellationException(cause: Throwable): CancellationException =
        cause as? CancellationException
            ?: CancellationException("Request scope was cancelled", cause)

    @Suppress("TooGenericExceptionCaught")
    private fun <R : Any> handleSynchronousHit(
        request: ImageRequest<R>,
        config: RequestConfig,
        model: Any,
        memoryHit: CoreResource<*>,
    ): GlideResult<R> {
        val received = memoryHit.get()
        if (!request.transcodeClass.isInstance(received)) {
            engine.release(memoryHit)
            val exception =
                CoreGlideException(
                    "Expected to receive an object of ${request.transcodeClass} but instead got " +
                        "${received::class}{$received} inside Resource{$memoryHit}."
                )
            notifyListenersLoadFailed<R>(config, exception, model)
            return GlideResult.Failure(exception)
        }

        @Suppress("UNCHECKED_CAST") val typedValue = received as R
        try {
            notifyListenersResourceReady(
                config = config,
                resource = typedValue,
                model = model,
                dataSource = CoreDataSource.MEMORY_CACHE,
                isAlternateCacheKey = false,
            )
        } catch (t: Throwable) {
            engine.release(memoryHit)
            throw t
        }
        return GlideResult.Success(
            value = typedValue,
            dataSource = CoreDataSource.MEMORY_CACHE,
            isFirstResource = true,
            releaseHandle = ResourceReleaseHandle { engine.release(memoryHit) },
        )
    }

    private fun resolveConfig(config: RequestConfig, model: Any? = null): RequestConfig {
        val base = if (config === RequestConfig.DEFAULT) defaultRequestConfig else config
        val needsByteArrayDefaults =
            model is ByteArray &&
                (!base.hasExplicitDiskCacheStrategy || !base.hasExplicitMemoryCacheable)
        return if (!needsByteArrayDefaults) {
            base
        } else {
            base.copy {
                if (!base.hasExplicitDiskCacheStrategy) {
                    diskCacheStrategy = CoreDiskCacheStrategy.NONE
                }
                if (!base.hasExplicitMemoryCacheable) {
                    isMemoryCacheable = false
                }
            }
        }
    }

    private fun resolveErrorToken(model: Any?, config: RequestConfig): Any? {
        var token: Any? = if (model == null) config.fallbackToken else null
        if (token == null) {
            token = config.errorToken
        }
        if (token == null) {
            token = config.placeholderToken
        }
        return token
    }

    private fun notifyListenersRequestStarted(config: RequestConfig, model: Any?) {
        val listeners = config.internalRequestListeners
        if (listeners.isEmpty()) {
            return
        }
        for (listener in listeners) {
            if (listener is CoreExperimentalRequestListener<*>) {
                listener.onRequestStarted(model)
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <R : Any> notifyListenersResourceReady(
        config: RequestConfig,
        resource: R,
        model: Any,
        dataSource: CoreDataSource,
        isAlternateCacheKey: Boolean,
    ) {
        val listeners = config.internalRequestListeners
        if (listeners.isEmpty()) {
            return
        }
        val target = FixedSizeCoreTarget<R>(config.overrideWidth, config.overrideHeight)
        for (rawListener in listeners) {
            val listener = rawListener as CoreRequestListener<R>
            listener.onResourceReady(
                resource = resource,
                model = model,
                target = target,
                dataSource = dataSource,
                isFirstResource = true,
            )
            if (listener is CoreExperimentalRequestListener<R>) {
                listener.onResourceReady(
                    resource = resource,
                    model = model,
                    target = target,
                    dataSource = dataSource,
                    isFirstResource = true,
                    isAlternateCacheKey = isAlternateCacheKey,
                )
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <R : Any> notifyListenersLoadFailed(
        config: RequestConfig,
        exception: CoreGlideException,
        model: Any?,
    ) {
        val listeners = config.internalRequestListeners
        if (listeners.isEmpty()) {
            return
        }
        val target = FixedSizeCoreTarget<R>(config.overrideWidth, config.overrideHeight)
        for (rawListener in listeners) {
            val listener = rawListener as CoreRequestListener<R>
            listener.onLoadFailed(
                e = exception,
                model = model,
                target = target,
                isFirstResource = true,
            )
        }
    }

    private open class FixedSizeCoreTarget<R>(private val width: Int, private val height: Int) :
        CoreTarget<R, Any?> {
        override var request: CoreRequest? = null

        override fun onLoadStarted(placeholder: Any?) {
            // Handled externally by Flow / execute caller.
        }

        override fun onLoadFailed(errorPlaceholder: Any?) {
            // Handled externally by Flow / execute caller.
        }

        override fun onResourceReady(resource: R, transition: CoreTransition<in R, *>?) {
            // Handled externally by Flow / execute caller.
        }

        override fun onLoadCleared(placeholder: Any?) {
            // Handled externally by Flow / execute caller.
        }

        override fun getSize(cb: CoreSizeReadyCallback) {
            cb.onSizeReady(width, height)
        }

        override fun removeCallback(cb: CoreSizeReadyCallback) {
            // No pending async size callbacks.
        }
    }

    private class PreloadCoreTarget<R>(
        width: Int,
        height: Int,
        private val mainFrameScheduler: MainFrameScheduler,
    ) : FixedSizeCoreTarget<R>(width, height) {
        var onTerminal: (() -> Unit)? = null

        fun disposeScopeRegistration() {
            val action = onTerminal
            onTerminal = null
            action?.invoke()
        }

        override fun onResourceReady(resource: R, transition: CoreTransition<in R, *>?) {
            disposeScopeRegistration()
            // Defer clear() to the next frame so we never re-enter CoreSingleRequest while
            // isCallingCallbacks is true (#2413).
            mainFrameScheduler.scheduleNextFrame { request?.clear() }
        }

        override fun onLoadFailed(errorPlaceholder: Any?) {
            disposeScopeRegistration()
        }

        override fun onLoadCleared(placeholder: Any?) {
            disposeScopeRegistration()
        }
    }

    /**
     * Reflection-free programmatic builder for [GlideCore].
     *
     * Performs zero runtime class-loading or manifest-discovery reflection.
     */
    @Suppress("TooManyFunctions")
    public class Builder {
        private val componentBlocks = ArrayList<CoreRegistry.() -> Unit>()
        private val modules = ArrayList<GlideCoreModule>()
        private val poolCleaners = ArrayList<CoreMemoryPoolCleaner>()

        private var memoryCache: CoreMemoryCache? = null
        private var diskCache: CoreDiskCache? = null
        private var arrayPool: CoreLruArrayPool? = null
        private var dispatchers: GlideDispatchers? = null
        private var mainFrameScheduler: MainFrameScheduler? = null
        private var defaultRequestConfig: RequestConfig = RequestConfig.DEFAULT
        private var decodePolicyHook: DecodePolicyHook = NoOpDecodePolicyHook
        private var isActiveResourceRetentionAllowed: Boolean = true

        /** Registers a [CoreRegistry] configuration block to run during [build]. */
        public fun components(block: CoreRegistry.() -> Unit): Builder = apply {
            componentBlocks.add(block)
        }

        /** Sets the [CoreMemoryCache] implementation. */
        public fun memoryCache(cache: CoreMemoryCache): Builder = apply { memoryCache = cache }

        /** Sets the [CoreDiskCache] implementation. */
        public fun diskCache(cache: CoreDiskCache): Builder = apply { diskCache = cache }

        /** Sets the [CoreLruArrayPool] implementation. */
        public fun arrayPool(pool: CoreLruArrayPool): Builder = apply { arrayPool = pool }

        /** Sets the [GlideDispatchers] used by [CoreEngine] and background loads. */
        public fun dispatchers(dispatchers: GlideDispatchers): Builder = apply {
            this.dispatchers = dispatchers
        }

        /** Sets the [MainFrameScheduler] used for deferred recycling and preload clears. */
        public fun mainFrameScheduler(scheduler: MainFrameScheduler): Builder = apply {
            mainFrameScheduler = scheduler
        }

        /** Sets the default [RequestConfig] used by requests with [RequestConfig.DEFAULT]. */
        public fun defaultRequestConfig(config: RequestConfig): Builder = apply {
            defaultRequestConfig = config
        }

        /** Configures [defaultRequestConfig] using a [RequestConfig.Builder] DSL block. */
        public fun defaultRequestConfig(block: RequestConfig.Builder.() -> Unit): Builder = apply {
            defaultRequestConfig = defaultRequestConfig.copy(block)
        }

        /** Sets the platform [DecodePolicyHook] SPI. */
        public fun decodePolicyHook(hook: DecodePolicyHook): Builder = apply {
            decodePolicyHook = hook
        }

        /** Controls whether GC-reclaimed active cacheable resources are returned to cache. */
        public fun isActiveResourceRetentionAllowed(allowed: Boolean): Builder = apply {
            isActiveResourceRetentionAllowed = allowed
        }

        /** Explicitly registers a [GlideCoreModule] without reflection. */
        public fun registerModule(module: GlideCoreModule): Builder = apply { modules.add(module) }

        /**
         * Registers a [CoreMemoryPoolCleaner] that will be cleared/trimmed/resized strictly AFTER
         * [memoryCache] (`#687`).
         */
        public fun registerPoolCleaner(cleaner: CoreMemoryPoolCleaner): Builder = apply {
            poolCleaners.add(cleaner)
        }

        /** Builds a configured [GlideCore] instance. */
        public fun build(): GlideCore {
            val modulesSnapshot = ArrayList(modules)
            for (module in modulesSnapshot) {
                module.applyOptions(this)
            }

            val resolvedMemoryCache = memoryCache ?: LruCoreMemoryCache(DEFAULT_MEMORY_CACHE_BYTES)
            val resolvedDiskCache = diskCache ?: NoOpDiskCache()
            val resolvedArrayPool = arrayPool ?: CoreLruArrayPool()
            val resolvedDispatchers = dispatchers ?: GlideDispatchers.default()
            val resolvedScheduler = mainFrameScheduler ?: createDefaultMainFrameScheduler()
            val recycler = CoreResourceRecycler(resolvedScheduler)
            val engine =
                CoreEngine(
                    memoryCache = resolvedMemoryCache,
                    diskCache = resolvedDiskCache,
                    dispatchers = resolvedDispatchers,
                    isActiveResourceRetentionAllowed = isActiveResourceRetentionAllowed,
                    resourceRecycler = recycler,
                    decodePolicyHook = decodePolicyHook,
                )
            val registry = CoreRegistry()
            val core =
                GlideCore(
                    registry = registry,
                    engine = engine,
                    memoryCache = resolvedMemoryCache,
                    diskCache = resolvedDiskCache,
                    arrayPool = resolvedArrayPool,
                    dispatchers = resolvedDispatchers,
                    mainFrameScheduler = resolvedScheduler,
                    defaultRequestConfig = defaultRequestConfig,
                    poolCleaners = ArrayList(poolCleaners),
                )

            for (module in modulesSnapshot) {
                module.registerComponents(core, registry)
            }
            for (block in componentBlocks) {
                registry.block()
            }
            return core
        }
    }

    public companion object {
        /**
         * Default in-memory cache capacity in bytes (16 MiB) when none is explicitly configured.
         */
        public const val DEFAULT_MEMORY_CACHE_BYTES: Long = 16L * 1024L * 1024L

        /** Returns a new reflection-free [Builder] for constructing [GlideCore]. */
        public fun builder(): Builder = Builder()

        private fun maybeApplySizeMultiplier(size: Int, sizeMultiplier: Float): Int =
            if (size == CoreTarget.SIZE_ORIGINAL) size else (sizeMultiplier * size).roundToInt()
    }
}

/** DSL helper for constructing a [GlideCore] instance via [GlideCore.Builder]. */
public fun glideCore(block: GlideCore.Builder.() -> Unit): GlideCore =
    GlideCore.Builder().apply(block).build()
