package com.bumptech.glide.core.request

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreCallbackExecutor
import com.bumptech.glide.core.load.engine.CoreEngine
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.CoreResourceCallback
import com.bumptech.glide.core.load.model.CoreModel
import com.bumptech.glide.core.request.target.CoreSizeReadyCallback
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.request.transition.CoreNoTransition
import com.bumptech.glide.core.request.transition.CoreTransition
import com.bumptech.glide.core.request.transition.CoreTransitionFactory
import com.bumptech.glide.core.util.CoreLogger
import kotlin.math.roundToInt
import kotlin.reflect.KClass
import kotlinx.coroutines.CoroutineScope

/**
 * Multiplatform port of Glide's `SingleRequest` loading a [CoreResource] into a [CoreTarget].
 *
 * Preserves all critical Glide invariants:
 * - **`isCallingCallbacks` re-entrancy guard (`#2413`):** Throws [IllegalStateException] if [begin]
 *   or [clear] is invoked re-entrantly from inside a [CoreRequestListener] or [CoreTarget]
 *   callback.
 * - **Multiplatform runtime type check:** Uses [KClass.isInstance] instead of JVM
 *   `Class.isAssignableFrom` to validate loaded resource types across JVM, Android, Apple, and
 *   WasmJs.
 * - **Lock ordering (`b/136032534`):** Honors `requestLock -> engineLock -> engineJobLock` and
 *   always releases discarded resources via [CoreEngine.release] outside [requestLock].
 * - **Request equivalence (`#2663`):** [isEquivalentTo] compares dimensions, model, classes,
 *   [RequestConfig.isEquivalentTo], priority, and listener count without comparing listener
 *   identity.
 * - **Synchronous memory hits:** When [CoreEngine.load] hits memory synchronously, completes inline
 *   with zero intermediate coroutine launches or dispatcher hops.
 *
 * @param R The transcoded resource type delivered to [target].
 * @param P The platform-neutral placeholder/error/fallback type consumed by [target].
 */
@Suppress("LongParameterList", "TooManyFunctions")
public class CoreSingleRequest<R : Any, P>(
    private val registry: CoreRegistry,
    private val engine: CoreEngine,
    private val requestLock: ReentrantLock = ReentrantLock(),
    private val model: Any?,
    private val transcodeClass: KClass<R>,
    private val resourceClass: KClass<*> = Any::class,
    private val requestConfig: RequestConfig = RequestConfig.DEFAULT,
    private val target: CoreTarget<R, P>,
    private val scope: CoroutineScope,
    private val overrideWidth: Int = requestConfig.overrideWidth,
    private val overrideHeight: Int = requestConfig.overrideHeight,
    private val priority: CorePriority = requestConfig.priority,
    private val targetListener: CoreRequestListener<R>? = null,
    requestListeners: List<CoreRequestListener<R>> = emptyList(),
    private val requestCoordinator: CoreRequestCoordinator? = null,
    private val transitionFactory: CoreTransitionFactory<in R, *> =
        CoreNoTransition.getFactory<R, Any?>(),
    private val callbackExecutor: CoreCallbackExecutor = CoreCallbackExecutor.DIRECT,
    private val placeholderResolver: (Any?) -> P? = { token ->
        @Suppress("UNCHECKED_CAST")
        token as P?
    },
    private val enableThumbnailClearAfterPauseFix: Boolean = true,
) : CoreRequest, CoreSizeReadyCallback, CoreResourceCallback {
    private enum class Status {
        PENDING,
        RUNNING,
        WAITING_FOR_SIZE,
        COMPLETE,
        FAILED,
        CLEARED,
        CLEARED_WITHOUT_NOTIFICATION,
    }

    private val extraRequestListeners: List<CoreRequestListener<R>> =
        if (requestListeners.isEmpty()) emptyList() else ArrayList(requestListeners)

    private val shouldUseOverrideDimensions: Boolean =
        requestConfig.hasExplicitOverride ||
            overrideWidth != requestConfig.overrideWidth ||
            overrideHeight != requestConfig.overrideHeight

    private var resource: CoreResource<R>? = null
    private var loadStatus: CoreEngine.JobHandle? = null
    private var status: Status = Status.PENDING
    private var width: Int = 0
    private var height: Int = 0
    private var isCallingCallbacks: Boolean = false

    private var resolvedPlaceholder: P? = null
    private var hasResolvedPlaceholder: Boolean = false
    private var resolvedError: P? = null
    private var hasResolvedError: Boolean = false
    private var resolvedFallback: P? = null
    private var hasResolvedFallback: Boolean = false

    /** Internal anchor used by WasmJs `WeakSet` to bind a `JsReference` to this request. */
    internal var platformWeakRefAnchor: Any? = null

    override val lock: ReentrantLock
        get() = requestLock

    override fun begin() {
        requestLock.withLock {
            assertNotCallingCallbacksLocked()
            if (model == null) {
                if (
                    shouldUseOverrideDimensions &&
                        CoreTarget.isValidDimensions(overrideWidth, overrideHeight)
                ) {
                    width = overrideWidth
                    height = overrideHeight
                }
                val logLevel =
                    if (resolveFallbackLocked() == null) CoreLogger.WARN else CoreLogger.DEBUG
                onLoadFailedLocked(CoreGlideException("Received null model"), logLevel)
                return
            }

            require(status != Status.RUNNING) { "Cannot restart a running request" }

            if (status == Status.COMPLETE) {
                onResourceReady(
                    resource = checkNotNull(resource),
                    dataSource = CoreDataSource.MEMORY_CACHE,
                    isLoadedFromAlternateCacheKey = false,
                )
                return
            }

            notifyExperimentalRequestStartedLocked(model)

            status = Status.WAITING_FOR_SIZE
            if (
                shouldUseOverrideDimensions &&
                    CoreTarget.isValidDimensions(overrideWidth, overrideHeight)
            ) {
                onSizeReady(overrideWidth, overrideHeight)
            } else {
                target.getSize(this)
            }

            if (
                (status == Status.RUNNING || status == Status.WAITING_FOR_SIZE) &&
                    canNotifyStatusChangedLocked()
            ) {
                target.onLoadStarted(resolvePlaceholderLocked())
            }
        }
    }

    override fun clear() {
        var toRelease: CoreResource<R>? = null
        requestLock.withLock {
            assertNotCallingCallbacksLocked()
            if (status == Status.CLEARED) {
                return
            }
            if (status == Status.CLEARED_WITHOUT_NOTIFICATION) {
                if (enableThumbnailClearAfterPauseFix && canNotifyClearedLocked()) {
                    status = Status.CLEARED
                    target.onLoadCleared(resolvePlaceholderLocked())
                }
                return
            }
            cancelLocked()
            if (resource != null) {
                toRelease = resource
                resource = null
            }
            val shouldNotifyCleared = canNotifyClearedLocked()
            if (shouldNotifyCleared) {
                target.onLoadCleared(resolvePlaceholderLocked())
            }
            status =
                if (shouldNotifyCleared) Status.CLEARED else Status.CLEARED_WITHOUT_NOTIFICATION
        }

        if (toRelease != null) {
            engine.release(toRelease)
        }
    }

    override fun pause() {
        requestLock.withLock {
            if (isRunning) {
                clear()
            }
        }
    }

    override val isRunning: Boolean
        get() =
            requestLock.withLock { status == Status.RUNNING || status == Status.WAITING_FOR_SIZE }

    override val isComplete: Boolean
        get() = requestLock.withLock { status == Status.COMPLETE }

    override val isCleared: Boolean
        get() =
            requestLock.withLock {
                status == Status.CLEARED || status == Status.CLEARED_WITHOUT_NOTIFICATION
            }

    override val isAnyResourceSet: Boolean
        get() = requestLock.withLock { status == Status.COMPLETE }

    override fun onSizeReady(width: Int, height: Int) {
        requestLock.withLock {
            if (status != Status.WAITING_FOR_SIZE) {
                return
            }
            status = Status.RUNNING

            val sizeMultiplier = requestConfig.sizeMultiplier
            this.width = maybeApplySizeMultiplier(width, sizeMultiplier)
            this.height = maybeApplySizeMultiplier(height, sizeMultiplier)

            loadStatus =
                engine.load(
                    registry = registry,
                    model = checkNotNull(model),
                    signature = requestConfig.signature,
                    width = this.width,
                    height = this.height,
                    resourceClass = resourceClass,
                    transcodeClass = transcodeClass,
                    priority = priority,
                    diskCacheStrategy = requestConfig.diskCacheStrategy,
                    transformations = requestConfig.internalTransformations,
                    isTransformationRequired = requestConfig.isTransformationRequired,
                    isScaleOnlyOrNoTransform = requestConfig.isScaleOnlyOrNoTransform,
                    options = requestConfig.internalOptions,
                    isMemoryCacheable = requestConfig.isMemoryCacheable,
                    useUnlimitedSourcePool = requestConfig.useUnlimitedSourceExecutorPool,
                    useAnimationPool = requestConfig.useAnimationPool,
                    onlyRetrieveFromCache = requestConfig.onlyRetrieveFromCache,
                    callback = this,
                    callbackExecutor = callbackExecutor,
                    scope = scope,
                )

            if (status != Status.RUNNING) {
                loadStatus = null
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    override fun onResourceReady(
        resource: CoreResource<*>,
        dataSource: CoreDataSource,
        isLoadedFromAlternateCacheKey: Boolean,
    ) {
        var toRelease: CoreResource<*>? = null
        try {
            requestLock.withLock {
                loadStatus = null
                val received: Any = resource.get()
                if (!transcodeClass.isInstance(received)) {
                    toRelease = resource
                    this.resource = null
                    val exception =
                        CoreGlideException(
                            "Expected to receive an object of $transcodeClass but instead got " +
                                "${received::class}{$received} inside Resource{$resource}."
                        )
                    onLoadFailedLocked(exception, CoreLogger.WARN)
                    return
                }

                if (!canSetResourceLocked()) {
                    toRelease = resource
                    this.resource = null
                    // Must not set status to COMPLETE before consulting canSetResourceLocked().
                    status = Status.COMPLETE
                    return
                }

                onResourceReadyLocked(
                    resource = resource as CoreResource<R>,
                    result = received as R,
                    dataSource = dataSource,
                    isAlternateCacheKey = isLoadedFromAlternateCacheKey,
                )
            }
        } finally {
            if (toRelease != null) {
                engine.release(toRelease)
            }
        }
    }

    override fun onLoadFailed(e: CoreGlideException) {
        requestLock.withLock { onLoadFailedLocked(e, CoreLogger.WARN) }
    }

    override fun isEquivalentTo(other: CoreRequest?): Boolean {
        if (other !is CoreSingleRequest<*, *>) {
            return false
        }
        val localListenerCount =
            requestConfig.internalRequestListeners.size + extraRequestListeners.size
        val otherListenerCount =
            other.requestConfig.internalRequestListeners.size + other.extraRequestListeners.size
        return overrideWidth == other.overrideWidth &&
            overrideHeight == other.overrideHeight &&
            shouldUseOverrideDimensions == other.shouldUseOverrideDimensions &&
            bothModelsNullEquivalentOrEquals(model, other.model) &&
            transcodeClass == other.transcodeClass &&
            resourceClass == other.resourceClass &&
            requestConfig.isEquivalentTo(other.requestConfig) &&
            priority == other.priority &&
            localListenerCount == otherListenerCount
    }

    override fun toString(): String =
        "CoreSingleRequest[model=$model, transcodeClass=$transcodeClass]"

    private fun onResourceReadyLocked(
        resource: CoreResource<R>,
        result: R,
        dataSource: CoreDataSource,
        isAlternateCacheKey: Boolean,
    ) {
        // Must compute isFirstReadyResource BEFORE transitioning status to COMPLETE.
        val isFirstResource = isFirstReadyResourceLocked()
        status = Status.COMPLETE
        this.resource = resource

        notifyRequestCoordinatorLoadSucceededLocked()

        isCallingCallbacks = true
        try {
            val nonNullModel = checkNotNull(model)
            var anyListenerHandledUpdatingTarget =
                notifyResourceReadyListenersLocked(
                    result = result,
                    model = nonNullModel,
                    dataSource = dataSource,
                    isFirstResource = isFirstResource,
                    isAlternateCacheKey = isAlternateCacheKey,
                )

            if (targetListener != null) {
                val handled =
                    targetListener.onResourceReady(
                        resource = result,
                        model = nonNullModel,
                        target = target,
                        dataSource = dataSource,
                        isFirstResource = isFirstResource,
                    )
                anyListenerHandledUpdatingTarget = anyListenerHandledUpdatingTarget || handled
            }

            if (!anyListenerHandledUpdatingTarget) {
                val animation = buildTransition(transitionFactory, dataSource, isFirstResource)
                target.onResourceReady(result, animation)
            }
        } finally {
            isCallingCallbacks = false
        }
    }

    private fun onLoadFailedLocked(e: CoreGlideException, maxLogLevel: Int) {
        if (CoreLogger.isLoggable(GLIDE_TAG, maxLogLevel)) {
            CoreLogger.w(
                GLIDE_TAG,
                "Load failed for [$model] with dimensions [${width}x$height]",
                e,
            )
        }

        loadStatus = null
        status = Status.FAILED

        notifyRequestCoordinatorLoadFailedLocked()

        isCallingCallbacks = true
        try {
            var anyListenerHandledUpdatingTarget = notifyLoadFailedListenersLocked(e)
            if (targetListener != null) {
                val handled =
                    targetListener.onLoadFailed(
                        e = e,
                        model = model,
                        target = target,
                        isFirstResource = isFirstReadyResourceLocked(),
                    )
                anyListenerHandledUpdatingTarget = anyListenerHandledUpdatingTarget || handled
            }

            if (!anyListenerHandledUpdatingTarget) {
                setErrorPlaceholderLocked()
            }
        } finally {
            isCallingCallbacks = false
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun notifyExperimentalRequestStartedLocked(model: Any?) {
        for (listener in requestConfig.internalRequestListeners) {
            if (listener is CoreExperimentalRequestListener<*>) {
                listener.onRequestStarted(model)
            }
        }
        for (listener in extraRequestListeners) {
            if (listener is CoreExperimentalRequestListener<R>) {
                listener.onRequestStarted(model)
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun notifyResourceReadyListenersLocked(
        result: R,
        model: Any,
        dataSource: CoreDataSource,
        isFirstResource: Boolean,
        isAlternateCacheKey: Boolean,
    ): Boolean {
        var anyHandled = false
        for (rawListener in requestConfig.internalRequestListeners) {
            val listener = rawListener as CoreRequestListener<R>
            anyHandled =
                invokeResourceReadyListener(
                    listener = listener,
                    result = result,
                    model = model,
                    dataSource = dataSource,
                    isFirstResource = isFirstResource,
                    isAlternateCacheKey = isAlternateCacheKey,
                ) || anyHandled
        }
        for (listener in extraRequestListeners) {
            anyHandled =
                invokeResourceReadyListener(
                    listener = listener,
                    result = result,
                    model = model,
                    dataSource = dataSource,
                    isFirstResource = isFirstResource,
                    isAlternateCacheKey = isAlternateCacheKey,
                ) || anyHandled
        }
        return anyHandled
    }

    private fun invokeResourceReadyListener(
        listener: CoreRequestListener<R>,
        result: R,
        model: Any,
        dataSource: CoreDataSource,
        isFirstResource: Boolean,
        isAlternateCacheKey: Boolean,
    ): Boolean {
        var handled =
            listener.onResourceReady(
                resource = result,
                model = model,
                target = target,
                dataSource = dataSource,
                isFirstResource = isFirstResource,
            )
        if (listener is CoreExperimentalRequestListener<R>) {
            val experimentalHandled =
                listener.onResourceReady(
                    resource = result,
                    model = model,
                    target = target,
                    dataSource = dataSource,
                    isFirstResource = isFirstResource,
                    isAlternateCacheKey = isAlternateCacheKey,
                )
            handled = handled || experimentalHandled
        }
        return handled
    }

    @Suppress("UNCHECKED_CAST")
    private fun notifyLoadFailedListenersLocked(e: CoreGlideException): Boolean {
        var anyHandled = false
        for (rawListener in requestConfig.internalRequestListeners) {
            val listener = rawListener as CoreRequestListener<R>
            val handled =
                listener.onLoadFailed(
                    e = e,
                    model = model,
                    target = target,
                    isFirstResource = isFirstReadyResourceLocked(),
                )
            anyHandled = anyHandled || handled
        }
        for (listener in extraRequestListeners) {
            val handled =
                listener.onLoadFailed(
                    e = e,
                    model = model,
                    target = target,
                    isFirstResource = isFirstReadyResourceLocked(),
                )
            anyHandled = anyHandled || handled
        }
        return anyHandled
    }

    private fun cancelLocked() {
        assertNotCallingCallbacksLocked()
        target.removeCallback(this)
        val currentLoadStatus = loadStatus
        if (currentLoadStatus != null) {
            currentLoadStatus.cancel()
            loadStatus = null
        }
    }

    private fun assertNotCallingCallbacksLocked() {
        check(!isCallingCallbacks) {
            "You can't start or clear loads in CoreRequestListener or CoreTarget callbacks. " +
                "Use CoreErrorRequestCoordinator for fallback requests or schedule " +
                "clear()/begin() asynchronously via MainFrameScheduler."
        }
    }

    private fun setErrorPlaceholderLocked() {
        if (!canNotifyStatusChangedLocked()) {
            return
        }
        var error: P? = null
        if (model == null) {
            error = resolveFallbackLocked()
        }
        if (error == null) {
            error = resolveErrorLocked()
        }
        if (error == null) {
            error = resolvePlaceholderLocked()
        }
        target.onLoadFailed(error)
    }

    private fun resolvePlaceholderLocked(): P? {
        if (!hasResolvedPlaceholder) {
            hasResolvedPlaceholder = true
            resolvedPlaceholder = requestConfig.placeholderToken?.let(placeholderResolver)
        }
        return resolvedPlaceholder
    }

    private fun resolveErrorLocked(): P? {
        if (!hasResolvedError) {
            hasResolvedError = true
            resolvedError = requestConfig.errorToken?.let(placeholderResolver)
        }
        return resolvedError
    }

    private fun resolveFallbackLocked(): P? {
        if (!hasResolvedFallback) {
            hasResolvedFallback = true
            resolvedFallback = requestConfig.fallbackToken?.let(placeholderResolver)
        }
        return resolvedFallback
    }

    private fun canSetResourceLocked(): Boolean =
        requestCoordinator == null || requestCoordinator.canSetImage(this)

    private fun canNotifyClearedLocked(): Boolean =
        requestCoordinator == null || requestCoordinator.canNotifyCleared(this)

    private fun canNotifyStatusChangedLocked(): Boolean =
        requestCoordinator == null || requestCoordinator.canNotifyStatusChanged(this)

    private fun isFirstReadyResourceLocked(): Boolean =
        requestCoordinator == null || !requestCoordinator.root.isAnyResourceSet

    private fun notifyRequestCoordinatorLoadSucceededLocked() {
        requestCoordinator?.onRequestSuccess(this)
    }

    private fun notifyRequestCoordinatorLoadFailedLocked() {
        requestCoordinator?.onRequestFailed(this)
    }

    private companion object {
        private const val GLIDE_TAG = "Glide"

        private fun maybeApplySizeMultiplier(size: Int, sizeMultiplier: Float): Int =
            if (size == CoreTarget.SIZE_ORIGINAL) size else (sizeMultiplier * size).roundToInt()

        private fun bothModelsNullEquivalentOrEquals(a: Any?, b: Any?): Boolean =
            when {
                a == null -> b == null
                a is CoreModel -> a.isEquivalentTo(b)
                else -> a == b
            }

        private fun <T, A> buildTransition(
            factory: CoreTransitionFactory<T, A>,
            dataSource: CoreDataSource,
            isFirstResource: Boolean,
        ): CoreTransition<T, A> = factory.build(dataSource, isFirstResource)
    }
}
