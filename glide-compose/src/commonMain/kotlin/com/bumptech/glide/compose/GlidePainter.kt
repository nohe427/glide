package com.bumptech.glide.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.LayoutDirection
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreCallbackExecutor
import com.bumptech.glide.core.load.engine.CoreEngineKey
import com.bumptech.glide.core.load.engine.CoreEngineResource
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.request.CoreErrorRequestCoordinator
import com.bumptech.glide.core.request.CoreRequest
import com.bumptech.glide.core.request.CoreRequestCoordinator
import com.bumptech.glide.core.request.CoreRequestListener
import com.bumptech.glide.core.request.CoreSingleRequest
import com.bumptech.glide.core.request.CoreThumbnailRequestCoordinator
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.request.target.CoreSizeReadyCallback
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.request.transition.CoreTransition
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus

/**
 * Lifecycle status of an image load managed by [GlidePainter].
 *
 * @sample com.bumptech.glide.compose.samples.rememberGlidePainterSample
 */
public enum class GlidePainterStatus {
    /** No load is active or the previous load has been cleared. */
    CLEARED,

    /** A load is in progress or waiting for layout dimensions. */
    RUNNING,

    /** The load completed successfully and an image is available. */
    SUCCEEDED,

    /** The load failed. */
    FAILED,
}

/**
 * Multiplatform Compose [Painter] and [RememberObserver] that executes coordinated `:glide-core`
 * requests (including [CoreThumbnailRequestCoordinator] and [CoreErrorRequestCoordinator] chains),
 * observes [GlideLifecycleState] (honoring [GlideRequestBuilder.clearOnStop] and pausing/resuming
 * [GlideAnimatablePainter]s), dispatches Compose-safe [RequestState] callbacks, and releases
 * underlying engine resources cleanly on [onForgotten] and [onAbandoned].
 *
 * @sample com.bumptech.glide.compose.samples.rememberGlidePainterSample
 */
@Stable
@Suppress("LongParameterList", "TooManyFunctions")
public class GlidePainter
internal constructor(
    private val requestBuilder: GlideRequestBuilder,
    private val size: ResolvableGlideSize,
    scope: CoroutineScope,
    private val lifecycleState: GlideLifecycleState,
    private val loadingPainter: Painter? = null,
    private val failurePainter: Painter? = null,
    private val transitionFactory: Transition.Factory = DoNotTransition,
    private val hasExplicitFailurePlaceholder: Boolean = failurePainter != null,
    private val onStateProvider: State<((RequestState) -> Unit)?>? = null,
    private val onSuccessProvider: State<((RequestState.Success) -> Unit)?>? = null,
    private val onErrorProvider: State<((RequestState.Failure) -> Unit)?>? = null,
    private val imageToPainter: (PlatformImage) -> Painter = { it.toPainter() },
) : Painter(), RememberObserver {
    private val clearOnStop: Boolean = requestBuilder.clearOnStop
    private val parentScope: CoroutineScope = scope

    private var statusState by mutableStateOf(GlidePainterStatus.CLEARED)
    internal val requestStateHolder: MutableState<RequestState> =
        mutableStateOf(RequestState.Loading)
    internal val currentImageHolder: MutableState<PlatformImage?> = mutableStateOf(null)
    private var alpha by mutableFloatStateOf(DefaultAlpha)
    private var colorFilter by mutableStateOf<ColorFilter?>(null)
    private var layoutDirection by mutableStateOf(LayoutDirection.Ltr)
    private var delegate by mutableStateOf<Painter?>(null)

    private var painterJob: CompletableJob? = null
    private var painterScope: CoroutineScope? = null
    private var currentJob: Job? = null
    private var animationLifecycleJob: Job? = null
    private var activeRootRequest: CoreRequest? = null
    private var activeSyncResource: CoreEngineResource<*>? = null
    private var cachedSyncEngineKey: CoreEngineKey? = null
    private var isRemembered: Boolean = false
    private var hasRenderedThumbnail: Boolean = false
    private var lastThumbnailPainter: Painter? = null
    private var activeLoadingPainter: Painter? = null
    private var lastDispatchedState: RequestState? = null

    /** Current [GlidePainterStatus] of this painter's load. */
    public val status: GlidePainterStatus
        get() = statusState

    /** Current [RequestState] (`Loading`, `Success`, or `Failure`) of this painter's load. */
    public val requestState: RequestState
        get() = requestStateHolder.value

    /** The most recently loaded [PlatformImage], or `null` when loading, failed, or cleared. */
    public val currentImage: PlatformImage?
        get() = currentImageHolder.value

    internal val activeDelegatePainter: Painter?
        get() = delegate

    internal val activeLayoutDirection: LayoutDirection
        get() = layoutDirection

    internal fun drawForTest(scope: DrawScope) {
        with(scope) { onDraw() }
    }

    override val intrinsicSize: Size
        get() = delegate?.intrinsicSize ?: Size.Unspecified

    override fun DrawScope.onDraw() {
        val activeDelegate = delegate ?: return
        val targetLayoutDirection = this@GlidePainter.layoutDirection
        val previousLayoutDirection = drawContext.layoutDirection
        if (previousLayoutDirection != targetLayoutDirection) {
            drawContext.layoutDirection = targetLayoutDirection
            try {
                with(activeDelegate) { draw(size, alpha, colorFilter) }
            } finally {
                drawContext.layoutDirection = previousLayoutDirection
            }
        } else {
            with(activeDelegate) { draw(size, alpha, colorFilter) }
        }
    }

    override fun applyAlpha(alpha: Float): Boolean {
        this.alpha = alpha
        return true
    }

    override fun applyColorFilter(colorFilter: ColorFilter?): Boolean {
        this.colorFilter = colorFilter
        return true
    }

    override fun applyLayoutDirection(layoutDirection: LayoutDirection): Boolean {
        this.layoutDirection = layoutDirection
        return true
    }

    override fun onRemembered() {
        if (isRemembered) {
            if (!lifecycleState.isAnimationStarted) {
                setAnimatableRunning(false)
            }
            return
        }
        isRemembered = true

        if (clearOnStop) {
            if (lifecycleState.isClearScopeStarted && trySyncMemoryCacheHit()) {
                if (isRemembered) {
                    ensureClearOnStopJob(skipInitialStarted = true)
                }
            } else {
                ensureClearOnStopJob(skipInitialStarted = false)
            }
        } else if (!trySyncMemoryCacheHit()) {
            startAsyncImmediatePipeline()
        }
    }

    override fun onForgotten() {
        cancelAndClear(abandoned = false)
    }

    override fun onAbandoned() {
        cancelAndClear(abandoned = true)
    }

    private fun getOrCreatePainterScope(): CoroutineScope {
        val existingScope = painterScope
        return if (painterJob?.isActive == true && existingScope != null) {
            existingScope
        } else {
            val newJob = SupervisorJob(parent = parentScope.coroutineContext[Job])
            val newScope = parentScope + newJob
            painterJob = newJob
            painterScope = newScope
            newScope
        }
    }

    private fun startAsyncImmediatePipeline() {
        val activeScope = getOrCreatePainterScope()
        if (currentJob?.isActive != true) {
            currentJob = activeScope.launch { collectRequest() }
        }
    }

    private fun ensureClearOnStopJob(skipInitialStarted: Boolean) {
        if (currentJob?.isActive == true) {
            return
        }
        val activeScope = getOrCreatePainterScope()
        currentJob =
            activeScope.launch {
                var awaitingInitialStopped = skipInitialStarted
                lifecycleState.isClearScopeStartedFlow.collectLatest { isStarted ->
                    if (isStarted) {
                        if (awaitingInitialStopped) {
                            awaitingInitialStopped = false
                        } else if (!trySyncMemoryCacheHit()) {
                            try {
                                collectRequest()
                            } catch (e: CancellationException) {
                                clearActiveLoad(abandoned = false)
                                throw e
                            }
                        }
                    } else {
                        awaitingInitialStopped = false
                        clearActiveLoad(abandoned = false)
                    }
                }
            }
    }

    private fun ensureAnimationLifecycleJobIfNeeded() {
        if (!isRemembered || !delegate.needsAnimationLifecycle()) {
            return
        }
        if (animationLifecycleJob?.isActive != true) {
            val activeScope = getOrCreatePainterScope()
            animationLifecycleJob =
                activeScope.launch {
                    lifecycleState.isAnimationStartedFlow.collect { isStarted ->
                        setAnimatableRunning(isStarted)
                    }
                }
        }
        if (!lifecycleState.isAnimationStarted) {
            setAnimatableRunning(false)
        }
    }

    private fun cancelAndClear(abandoned: Boolean) {
        isRemembered = false
        currentJob?.cancel()
        currentJob = null
        animationLifecycleJob?.cancel()
        animationLifecycleJob = null
        painterJob?.cancel()
        painterJob = null
        painterScope = null
        clearActiveLoad(abandoned = abandoned)
    }

    private fun clearActiveLoad(abandoned: Boolean) {
        val rootToClear = activeRootRequest
        activeRootRequest = null
        val syncToRelease = activeSyncResource
        activeSyncResource = null
        rootToClear?.clear()
        try {
            clearImageAndDelegate(abandoned = abandoned)
        } finally {
            if (syncToRelease != null) {
                requestBuilder.glideCore.engine.release(syncToRelease)
            }
        }
    }

    private fun clearImageAndDelegate(abandoned: Boolean) {
        setAnimatableRunning(false)
        hasRenderedThumbnail = false
        lastThumbnailPainter = null
        activeLoadingPainter = null
        lastDispatchedState = null
        updateDelegate(newDelegate = null, image = null, abandoned = abandoned)
        statusState = GlidePainterStatus.CLEARED
        requestStateHolder.value = RequestState.Loading
    }

    private fun trySyncMemoryCacheHit(resolvedSizeOverride: GlideSize? = null): Boolean {
        val model = requestBuilder.model
        val resolvedSize = resolvedSizeOverride ?: (size as? ImmediateGlideSize)?.size
        val effectiveConfig = resolveEffectiveConfig(requestBuilder)
        if (model == null || resolvedSize == null || !isSyncMemoryHitEligible(effectiveConfig)) {
            return false
        }
        val engine = requestBuilder.glideCore.engine
        val engineKey = getOrCreateSyncEngineKey(model, resolvedSize, effectiveConfig)
        val memoryHit = engine.tryLoadFromMemory(engineKey, isMemoryCacheable = true)
        val received = memoryHit?.get()
        return if (received is PlatformImage) {
            deliverSyncMemoryCacheHit(memoryHit, received)
            true
        } else {
            if (memoryHit != null) {
                engine.release(memoryHit)
            }
            false
        }
    }

    private fun isSyncMemoryHitEligible(effectiveConfig: RequestConfig): Boolean =
        requestBuilder.thumbnailBuilder == null &&
            requestBuilder.thumbnailSizeMultiplier == null &&
            effectiveConfig.isMemoryCacheable &&
            effectiveConfig.requestListeners.isEmpty()

    private fun deliverSyncMemoryCacheHit(
        memoryHit: CoreEngineResource<*>,
        received: PlatformImage,
    ) {
        activeSyncResource = memoryHit
        var handedOff = false
        try {
            val activeScope = painterScope ?: resolveTransitionScope(CoreDataSource.MEMORY_CACHE)
            applyPrimaryReady(
                image = received,
                dataSource = CoreDataSource.MEMORY_CACHE,
                activeScope = activeScope,
            )
            handedOff = true
        } finally {
            if (!handedOff && activeSyncResource === memoryHit) {
                activeSyncResource = null
                requestBuilder.glideCore.engine.release(memoryHit)
            }
        }
    }

    private fun getOrCreateSyncEngineKey(
        model: Any,
        resolvedSize: GlideSize,
        config: RequestConfig,
    ): CoreEngineKey {
        val effectiveWidth = maybeApplySizeMultiplier(resolvedSize.width, config.sizeMultiplier)
        val effectiveHeight = maybeApplySizeMultiplier(resolvedSize.height, config.sizeMultiplier)
        val existing = cachedSyncEngineKey
        return if (
            existing != null &&
                existing.width == effectiveWidth &&
                existing.height == effectiveHeight
        ) {
            existing
        } else {
            CoreEngineKey(
                    model = model,
                    signature = config.signature,
                    width = effectiveWidth,
                    height = effectiveHeight,
                    resourceClass = Any::class,
                    transcodeClass = PlatformImage::class,
                    transformations = config.transformations,
                    options = config.options,
                )
                .also { cachedSyncEngineKey = it }
        }
    }

    private fun resolveTransitionScope(dataSource: CoreDataSource): CoroutineScope =
        when {
            transitionFactory === DoNotTransition -> parentScope
            transitionFactory is CrossFade && dataSource == CoreDataSource.MEMORY_CACHE ->
                parentScope
            else -> getOrCreatePainterScope()
        }

    private suspend fun collectRequest() {
        statusState = GlidePainterStatus.RUNNING
        hasRenderedThumbnail = false
        lastThumbnailPainter = null
        val resolvedLoadingPainter = loadingPainter?.let(::wrapObserverPainter)
        activeLoadingPainter = resolvedLoadingPainter
        updateDelegate(newDelegate = resolvedLoadingPainter, image = null, abandoned = false)
        dispatchRequestState(RequestState.Loading)

        val resolvedSize =
            when (size) {
                is ImmediateGlideSize -> size.size
                is AsyncGlideSize -> size.getSize()
            }

        if (trySyncMemoryCacheHit(resolvedSizeOverride = resolvedSize)) {
            return
        }

        val activeScope = getOrCreatePainterScope()
        val requestScope = activeScope + requestBuilder.glideCore.dispatchers.sourceDispatcher
        val events = Channel<PainterLoadEvent>(Channel.UNLIMITED)
        val target = ComposeRequestTarget(resolvedSize)
        val rootRequest =
            CoordinatedRequestFactory.build(
                builder = requestBuilder,
                resolvedSize = resolvedSize,
                target = target,
                loadScope = requestScope,
                events = events,
            )
        target.request = rootRequest
        activeRootRequest = rootRequest

        try {
            rootRequest.begin()
            for (event in events) {
                handleLoadEvent(event = event, activeScope = activeScope)
            }
        } finally {
            events.close()
            if (activeRootRequest === rootRequest) {
                activeRootRequest = null
            }
            rootRequest.clear()
        }
    }

    private fun handleLoadEvent(event: PainterLoadEvent, activeScope: CoroutineScope) {
        when (event) {
            is PainterLoadEvent.Ready -> handleReadyEvent(event = event, activeScope = activeScope)
            is PainterLoadEvent.Failed -> handleFailedEvent(event = event)
        }
    }

    private fun handleReadyEvent(event: PainterLoadEvent.Ready, activeScope: CoroutineScope) {
        if (event.isThumbnail) {
            handleThumbnailReady(event = event, activeScope = activeScope)
        } else {
            handlePrimaryReady(event = event, activeScope = activeScope)
        }
    }

    private fun handleThumbnailReady(event: PainterLoadEvent.Ready, activeScope: CoroutineScope) {
        // Late thumbnails must never regress a completed or already-failed primary load.
        if (statusState != GlidePainterStatus.RUNNING) {
            return
        }
        val thumbPainter = wrapObserverPainter(imageToPainter(event.image))
        val previousThumbnail = lastThumbnailPainter
        val transitionPlaceholder = previousThumbnail ?: activeLoadingPainter ?: loadingPainter
        val transitionedPainter =
            createTransitionPainter(
                placeholder = transitionPlaceholder,
                target = thumbPainter,
                dataSource = event.dataSource,
                activeScope = activeScope,
            )
        hasRenderedThumbnail = true
        lastThumbnailPainter = thumbPainter
        updateDelegate(
            newDelegate = transitionedPainter,
            image = event.image,
            abandoned = false,
            rememberNewBeforeForgetOld =
                reusesTransitionPlaceholder(transitionedPainter, transitionPlaceholder),
        )
    }

    private fun handlePrimaryReady(event: PainterLoadEvent.Ready, activeScope: CoroutineScope) {
        applyPrimaryReady(
            image = event.image,
            dataSource = event.dataSource,
            activeScope = activeScope,
        )
    }

    private fun applyPrimaryReady(
        image: PlatformImage,
        dataSource: CoreDataSource,
        activeScope: CoroutineScope,
    ) {
        val loadedPainter = imageToPainter(image)
        val previousThumbnail = lastThumbnailPainter
        val transitionPlaceholder = previousThumbnail ?: activeLoadingPainter ?: loadingPainter
        val transitionedPainter =
            createTransitionPainter(
                placeholder = transitionPlaceholder,
                target = loadedPainter,
                dataSource = dataSource,
                activeScope = activeScope,
            )
        hasRenderedThumbnail = false
        lastThumbnailPainter = null
        activeLoadingPainter = null
        statusState = GlidePainterStatus.SUCCEEDED
        updateDelegate(
            newDelegate = transitionedPainter,
            image = image,
            abandoned = false,
            rememberNewBeforeForgetOld =
                reusesTransitionPlaceholder(transitionedPainter, transitionPlaceholder),
        )
        dispatchRequestState(RequestState.Success(painter = loadedPainter, dataSource = dataSource))
    }

    private fun createTransitionPainter(
        placeholder: Painter?,
        target: Painter,
        dataSource: CoreDataSource,
        activeScope: CoroutineScope,
    ): Painter =
        if (transitionFactory === DoNotTransition) {
            target
        } else {
            transitionFactory
                .build()
                .createPainter(
                    placeholder = placeholder,
                    target = target,
                    dataSource = dataSource,
                    scope = activeScope,
                )
        }

    private fun reusesTransitionPlaceholder(
        transitionedPainter: Painter,
        transitionPlaceholder: Painter?,
    ): Boolean =
        transitionPlaceholder != null &&
            transitionedPainter is CrossFadePainter &&
            transitionedPainter.placeholder === transitionPlaceholder

    private fun handleFailedEvent(event: PainterLoadEvent.Failed) {
        if (statusState == GlidePainterStatus.SUCCEEDED) {
            return
        }
        statusState = GlidePainterStatus.FAILED
        if (!hasRenderedThumbnail || hasExplicitFailurePlaceholder) {
            hasRenderedThumbnail = false
            lastThumbnailPainter = null
            val currentLoading = activeLoadingPainter
            val reuseActiveLoading =
                failurePainter != null &&
                    failurePainter === loadingPainter &&
                    currentLoading != null &&
                    !currentLoading.isObserverDisposed()
            val targetFailurePainter =
                if (reuseActiveLoading) {
                    currentLoading
                } else {
                    activeLoadingPainter = null
                    failurePainter
                }
            val rememberBeforeForget = reuseActiveLoading && targetFailurePainter !== delegate
            updateDelegate(
                newDelegate = targetFailurePainter,
                image = null,
                abandoned = false,
                rememberNewBeforeForgetOld = rememberBeforeForget,
            )
        }
        dispatchRequestState(RequestState.Failure(event.exception))
    }

    private fun dispatchRequestState(newState: RequestState) {
        requestStateHolder.value = newState
        if (lastDispatchedState != newState) {
            lastDispatchedState = newState
            onStateProvider?.value?.invoke(newState)
            when (newState) {
                is RequestState.Success -> onSuccessProvider?.value?.invoke(newState)
                is RequestState.Failure -> onErrorProvider?.value?.invoke(newState)
                RequestState.Loading -> Unit
            }
        }
    }

    private fun updateDelegate(
        newDelegate: Painter?,
        image: PlatformImage?,
        abandoned: Boolean,
        rememberNewBeforeForgetOld: Boolean = false,
    ) {
        val oldDelegate = delegate
        if (newDelegate !== oldDelegate) {
            val effectiveRememberNewBeforeForgetOld =
                rememberNewBeforeForgetOld ||
                    (newDelegate is CrossFadePainter &&
                        oldDelegate != null &&
                        newDelegate.placeholder === oldDelegate)
            (oldDelegate as? GlideAnimatablePainter)?.stopAnimation()
            currentImageHolder.value = image
            delegate = newDelegate
            if (effectiveRememberNewBeforeForgetOld) {
                (newDelegate as? RememberObserver)?.onRemembered()
                forgetOrAbandonDelegate(oldDelegate, abandoned)
            } else {
                forgetOrAbandonDelegate(oldDelegate, abandoned)
                (newDelegate as? RememberObserver)?.onRemembered()
            }
            if (lifecycleState.isAnimationStarted) {
                (newDelegate as? GlideAnimatablePainter)?.startAnimation()
            } else {
                (newDelegate as? GlideAnimatablePainter)?.stopAnimation()
            }
            if (isRemembered && newDelegate.needsAnimationLifecycle()) {
                ensureAnimationLifecycleJobIfNeeded()
            }
        } else {
            currentImageHolder.value = image
        }
    }

    private fun forgetOrAbandonDelegate(oldDelegate: Painter?, abandoned: Boolean) {
        if (abandoned) {
            (oldDelegate as? RememberObserver)?.onAbandoned()
        } else {
            (oldDelegate as? RememberObserver)?.onForgotten()
        }
    }

    private fun setAnimatableRunning(running: Boolean) {
        val animatable = delegate as? GlideAnimatablePainter ?: return
        if (running) {
            animatable.startAnimation()
        } else {
            animatable.stopAnimation()
        }
    }
}

private fun Painter?.needsAnimationLifecycle(): Boolean =
    when (this) {
        null -> false
        is CrossFadePainter ->
            target is GlideAnimatablePainter ||
                (dataSource != CoreDataSource.MEMORY_CACHE && placeholder is GlideAnimatablePainter)
        is GlideAnimatablePainter -> true
        else -> false
    }

private fun resolveEffectiveConfig(builder: GlideRequestBuilder): RequestConfig =
    if (builder.config === RequestConfig.DEFAULT) {
        builder.glideCore.defaultRequestConfig
    } else {
        builder.config
    }

private fun maybeApplySizeMultiplier(dimension: Int, sizeMultiplier: Float): Int =
    if (dimension == CoreTarget.SIZE_ORIGINAL) {
        dimension
    } else {
        (sizeMultiplier * dimension).roundToInt()
    }

private fun wrapObserverPainter(painter: Painter): Painter =
    when {
        painter !is RememberObserver -> painter
        painter is RefCountedObserverPainter -> painter
        painter is GlideAnimatablePainter -> RefCountedAnimatableObserverPainter(painter, painter)
        else -> RefCountedObserverPainter(painter)
    }

private fun Painter.isObserverDisposed(): Boolean = this is RefCountedObserverPainter && isDisposed

private open class RefCountedObserverPainter(private val target: Painter) :
    Painter(), RememberObserver {
    private val observer: RememberObserver = target as RememberObserver
    private var currentAlpha: Float = DefaultAlpha
    private var currentColorFilter: ColorFilter? = null
    private var currentLayoutDirection: LayoutDirection = LayoutDirection.Ltr
    private var activeCount: Int = 0
    private var rememberedOnce: Boolean = false
    var isDisposed: Boolean = false
        private set

    override val intrinsicSize: Size
        get() = target.intrinsicSize

    override fun applyAlpha(alpha: Float): Boolean {
        currentAlpha = alpha
        return true
    }

    override fun applyColorFilter(colorFilter: ColorFilter?): Boolean {
        currentColorFilter = colorFilter
        return true
    }

    override fun applyLayoutDirection(layoutDirection: LayoutDirection): Boolean {
        currentLayoutDirection = layoutDirection
        return true
    }

    override fun DrawScope.onDraw() {
        if (isDisposed) {
            return
        }
        val previousDirection = drawContext.layoutDirection
        if (previousDirection != currentLayoutDirection) {
            drawContext.layoutDirection = currentLayoutDirection
            try {
                with(target) { draw(size, currentAlpha, currentColorFilter) }
            } finally {
                drawContext.layoutDirection = previousDirection
            }
        } else {
            with(target) { draw(size, currentAlpha, currentColorFilter) }
        }
    }

    override fun onRemembered() {
        if (isDisposed) {
            return
        }
        activeCount++
        if (!rememberedOnce) {
            rememberedOnce = true
            observer.onRemembered()
        }
    }

    override fun onForgotten() {
        release(abandoned = false)
    }

    override fun onAbandoned() {
        release(abandoned = true)
    }

    private fun release(abandoned: Boolean) {
        if (isDisposed) {
            return
        }
        if (activeCount > 0) {
            activeCount--
        }
        if (activeCount == 0) {
            isDisposed = true
            if (abandoned) {
                observer.onAbandoned()
            } else {
                observer.onForgotten()
            }
        }
    }
}

private class RefCountedAnimatableObserverPainter(
    target: Painter,
    private val animatable: GlideAnimatablePainter,
) : RefCountedObserverPainter(target), GlideAnimatablePainter {
    override fun startAnimation() {
        if (!isDisposed) {
            animatable.startAnimation()
        }
    }

    override fun stopAnimation() {
        if (!isDisposed) {
            animatable.stopAnimation()
        }
    }

    override val isAnimationRunning: Boolean
        get() = !isDisposed && animatable.isAnimationRunning
}

internal sealed interface PainterLoadEvent {
    data class Ready(
        val image: PlatformImage,
        val dataSource: CoreDataSource,
        val isThumbnail: Boolean,
    ) : PainterLoadEvent

    data class Failed(val exception: CoreGlideException) : PainterLoadEvent
}

private class ComposeRequestTarget(private val resolvedSize: GlideSize) :
    CoreTarget<PlatformImage, Painter?> {
    override var request: CoreRequest? = null

    override fun onLoadStarted(placeholder: Painter?) = Unit

    override fun onLoadFailed(errorPlaceholder: Painter?) = Unit

    override fun onResourceReady(
        resource: PlatformImage,
        transition: CoreTransition<in PlatformImage, *>?,
    ) = Unit

    override fun onLoadCleared(placeholder: Painter?) = Unit

    override fun getSize(cb: CoreSizeReadyCallback) {
        cb.onSizeReady(resolvedSize.width, resolvedSize.height)
    }

    override fun removeCallback(cb: CoreSizeReadyCallback) = Unit
}

private class NodeRequestListener(
    private val model: Any?,
    private val isThumbnailNode: Boolean,
    private val hasErrorBranch: Boolean,
    private val events: Channel<PainterLoadEvent>,
) : CoreRequestListener<PlatformImage> {
    override fun onLoadFailed(
        e: CoreGlideException?,
        model: Any?,
        target: CoreTarget<PlatformImage, *>,
        isFirstResource: Boolean,
    ): Boolean {
        if (!isThumbnailNode && !hasErrorBranch) {
            val failure = e ?: CoreGlideException("Load failed for [${this.model}]")
            events.trySend(PainterLoadEvent.Failed(failure))
        }
        return true
    }

    override fun onResourceReady(
        resource: PlatformImage,
        model: Any,
        target: CoreTarget<PlatformImage, *>,
        dataSource: CoreDataSource,
        isFirstResource: Boolean,
    ): Boolean {
        events.trySend(
            PainterLoadEvent.Ready(
                image = resource,
                dataSource = dataSource,
                isThumbnail = isThumbnailNode,
            )
        )
        return true
    }
}

internal object CoordinatedRequestFactory {
    fun <T> build(
        builder: GlideRequestBuilder,
        resolvedSize: GlideSize,
        target: CoreTarget<PlatformImage, T>,
        loadScope: CoroutineScope,
        events: Channel<PainterLoadEvent>?,
    ): CoreRequest {
        val requestLock = ReentrantLock()
        return buildNodeRequest(
            builder = builder,
            requestLock = requestLock,
            parentCoordinator = null,
            parentWidth = resolvedSize.width,
            parentHeight = resolvedSize.height,
            priorityOverride = null,
            isThumbnailNode = false,
            target = target,
            loadScope = loadScope,
            events = events,
        )
    }

    @Suppress("LongParameterList")
    private fun <T> buildNodeRequest(
        builder: GlideRequestBuilder,
        requestLock: ReentrantLock,
        parentCoordinator: CoreRequestCoordinator?,
        parentWidth: Int,
        parentHeight: Int,
        priorityOverride: CorePriority?,
        isThumbnailNode: Boolean,
        target: CoreTarget<PlatformImage, T>,
        loadScope: CoroutineScope,
        events: Channel<PainterLoadEvent>?,
    ): CoreRequest {
        val effectiveErrorBranch = resolveEffectiveErrorBranch(builder)
        val errorCoordinator =
            if (effectiveErrorBranch != null) {
                CoreErrorRequestCoordinator(requestLock = requestLock, parent = parentCoordinator)
            } else {
                null
            }
        val nextParentCoordinator = errorCoordinator ?: parentCoordinator
        val hasErrorBranch = errorCoordinator != null

        val effectiveSize = resolveNodeSize(builder, parentWidth, parentHeight)
        val effectivePriority = priorityOverride ?: resolveEffectiveConfig(builder).priority

        val primaryRequest =
            buildThumbnailOrSingleRequest(
                builder = builder,
                requestLock = requestLock,
                parentCoordinator = nextParentCoordinator,
                effectiveSize = effectiveSize,
                effectivePriority = effectivePriority,
                isThumbnailNode = isThumbnailNode,
                hasErrorBranch = hasErrorBranch,
                target = target,
                loadScope = loadScope,
                events = events,
            )

        if (errorCoordinator == null || effectiveErrorBranch == null) {
            return primaryRequest
        }

        val errorRequest =
            buildNodeRequest(
                builder = effectiveErrorBranch,
                requestLock = requestLock,
                parentCoordinator = errorCoordinator,
                parentWidth = effectiveSize.width,
                parentHeight = effectiveSize.height,
                priorityOverride = null,
                isThumbnailNode = isThumbnailNode,
                target = target,
                loadScope = loadScope,
                events = events,
            )
        errorCoordinator.setRequests(primary = primaryRequest, error = errorRequest)
        return errorCoordinator
    }

    private fun resolveEffectiveErrorBranch(builder: GlideRequestBuilder): GlideRequestBuilder? =
        if (builder.model == null && builder.fallbackBuilder != null) {
            val fallback = builder.fallbackBuilder
            if (fallback.errorBuilder == null && builder.errorBuilder != null) {
                fallback.error(builder.errorBuilder)
            } else {
                fallback
            }
        } else {
            builder.errorBuilder
        }

    @Suppress("LongParameterList")
    private fun <T> buildThumbnailOrSingleRequest(
        builder: GlideRequestBuilder,
        requestLock: ReentrantLock,
        parentCoordinator: CoreRequestCoordinator?,
        effectiveSize: GlideSize,
        effectivePriority: CorePriority,
        isThumbnailNode: Boolean,
        hasErrorBranch: Boolean,
        target: CoreTarget<PlatformImage, T>,
        loadScope: CoroutineScope,
        events: Channel<PainterLoadEvent>?,
    ): CoreRequest {
        // Do not start thumbnail work when primary model is null; primary fails immediately.
        val hasThumbBuilder = builder.model != null && builder.thumbnailBuilder != null
        val hasThumbMultiplier = builder.model != null && builder.thumbnailSizeMultiplier != null
        if (!hasThumbBuilder && !hasThumbMultiplier) {
            return createSingleRequest(
                builder = builder,
                requestLock = requestLock,
                requestCoordinator = parentCoordinator,
                effectiveSize = effectiveSize,
                effectivePriority = effectivePriority,
                configOverride = null,
                isThumbnailNode = isThumbnailNode,
                hasErrorBranch = hasErrorBranch,
                target = target,
                loadScope = loadScope,
                events = events,
            )
        }

        val thumbCoordinator =
            CoreThumbnailRequestCoordinator(requestLock = requestLock, parent = parentCoordinator)
        val fullRequest =
            createSingleRequest(
                builder = builder,
                requestLock = requestLock,
                requestCoordinator = thumbCoordinator,
                effectiveSize = effectiveSize,
                effectivePriority = effectivePriority,
                configOverride = null,
                isThumbnailNode = isThumbnailNode,
                hasErrorBranch = hasErrorBranch,
                target = target,
                loadScope = loadScope,
                events = events,
            )
        val thumbRequest =
            createThumbnailChildRequest(
                builder = builder,
                hasThumbBuilder = hasThumbBuilder,
                requestLock = requestLock,
                thumbCoordinator = thumbCoordinator,
                effectiveSize = effectiveSize,
                effectivePriority = effectivePriority,
                target = target,
                loadScope = loadScope,
                events = events,
            )
        thumbCoordinator.setRequests(full = fullRequest, thumb = thumbRequest)
        return thumbCoordinator
    }

    @Suppress("LongParameterList")
    private fun <T> createThumbnailChildRequest(
        builder: GlideRequestBuilder,
        hasThumbBuilder: Boolean,
        requestLock: ReentrantLock,
        thumbCoordinator: CoreThumbnailRequestCoordinator,
        effectiveSize: GlideSize,
        effectivePriority: CorePriority,
        target: CoreTarget<PlatformImage, T>,
        loadScope: CoroutineScope,
        events: Channel<PainterLoadEvent>?,
    ): CoreRequest =
        if (hasThumbBuilder) {
            val thumbBuilder = checkNotNull(builder.thumbnailBuilder)
            val thumbPriority =
                if (thumbBuilder.hasExplicitPriority) {
                    resolveEffectiveConfig(thumbBuilder).priority
                } else {
                    getThumbnailPriority(effectivePriority)
                }
            buildNodeRequest(
                builder = thumbBuilder,
                requestLock = requestLock,
                parentCoordinator = thumbCoordinator,
                parentWidth = effectiveSize.width,
                parentHeight = effectiveSize.height,
                priorityOverride = thumbPriority,
                isThumbnailNode = true,
                target = target,
                loadScope = loadScope,
                events = events,
            )
        } else {
            val multiplier = checkNotNull(builder.thumbnailSizeMultiplier)
            val thumbPriority = getThumbnailPriority(effectivePriority)
            val thumbConfig =
                resolveEffectiveConfig(builder).copy {
                    override(effectiveSize.width, effectiveSize.height)
                    sizeMultiplier(multiplier)
                    priority(thumbPriority)
                }
            createSingleRequest(
                builder = builder,
                requestLock = requestLock,
                requestCoordinator = thumbCoordinator,
                effectiveSize = effectiveSize,
                effectivePriority = thumbPriority,
                configOverride = thumbConfig,
                isThumbnailNode = true,
                hasErrorBranch = false,
                target = target,
                loadScope = loadScope,
                events = events,
            )
        }

    @Suppress("LongParameterList")
    private fun <T> createSingleRequest(
        builder: GlideRequestBuilder,
        requestLock: ReentrantLock,
        requestCoordinator: CoreRequestCoordinator?,
        effectiveSize: GlideSize,
        effectivePriority: CorePriority,
        configOverride: RequestConfig?,
        isThumbnailNode: Boolean,
        hasErrorBranch: Boolean,
        target: CoreTarget<PlatformImage, T>,
        loadScope: CoroutineScope,
        events: Channel<PainterLoadEvent>?,
    ): CoreSingleRequest<PlatformImage, T> {
        val baseConfig = configOverride ?: resolveEffectiveConfig(builder)
        val finalConfig =
            baseConfig.copy {
                override(effectiveSize.width, effectiveSize.height)
                priority(effectivePriority)
            }
        return CoreSingleRequest(
            registry = builder.glideCore.registry,
            engine = builder.glideCore.engine,
            requestLock = requestLock,
            model = builder.model,
            transcodeClass = PlatformImage::class,
            requestConfig = finalConfig,
            target = target,
            scope = loadScope,
            overrideWidth = effectiveSize.width,
            overrideHeight = effectiveSize.height,
            priority = effectivePriority,
            targetListener =
                if (events != null) {
                    NodeRequestListener(
                        model = builder.model,
                        isThumbnailNode = isThumbnailNode,
                        hasErrorBranch = hasErrorBranch,
                        events = events,
                    )
                } else {
                    null
                },
            requestCoordinator = requestCoordinator,
            callbackExecutor = CoreCallbackExecutor.DIRECT,
        )
    }

    private fun resolveNodeSize(
        builder: GlideRequestBuilder,
        parentWidth: Int,
        parentHeight: Int,
    ): GlideSize = builder.overrideSize() ?: GlideSize(parentWidth, parentHeight)

    private fun getThumbnailPriority(current: CorePriority): CorePriority =
        when (current) {
            CorePriority.LOW -> CorePriority.NORMAL
            CorePriority.NORMAL -> CorePriority.HIGH
            CorePriority.HIGH,
            CorePriority.IMMEDIATE -> CorePriority.IMMEDIATE
        }
}

/**
 * Remembers a [GlidePainter] loading [model] with the configured [requestManager] (or
 * [LocalGlideRequestManager] / platform default), optional [options], [transition], Compose-safe
 * state callbacks ([onState], [onSuccess], [onError]), and [requestBuilderTransform].
 *
 * Callback identities ([onState], [onSuccess], [onError]) are wrapped via [rememberUpdatedState]
 * and excluded from `remember(...)` keys so changing lambdas during parent recompositions causes
 * zero load cancellations or restarts.
 *
 * When neither [options] nor [requestBuilderTransform] sets an explicit `override(width, height)`,
 * this helper loads using [CoreTarget.SIZE_ORIGINAL]. Prefer [GlideImage] when you want automatic
 * layout-based sizing.
 *
 * @sample com.bumptech.glide.compose.samples.rememberGlidePainterSample
 */
@Composable
@Suppress("LongParameterList")
public fun rememberGlidePainter(
    model: Any?,
    contentScale: ContentScale = ContentScale.Fit,
    loading: Painter? = null,
    failure: Painter? = null,
    transition: Transition.Factory = DoNotTransition,
    requestManager: GlideRequestManager? = LocalGlideRequestManager.current,
    options: GlideRequestOptions = GlideRequestOptions.DEFAULT,
    onState: ((RequestState) -> Unit)? = null,
    onSuccess: ((RequestState.Success) -> Unit)? = null,
    onError: ((RequestState.Failure) -> Unit)? = null,
    requestBuilderTransform: GlideRequestBuilderTransform = { it },
): GlidePainter {
    val effectiveRequestManager = requestManager ?: rememberDefaultGlideRequestManager()
    val requestBuilder =
        remember(model, effectiveRequestManager, options, requestBuilderTransform, contentScale) {
            requestBuilderTransform(
                effectiveRequestManager.load(model).applyContentScale(contentScale).apply(options)
            )
        }
    val resolvedSize =
        remember(requestBuilder) {
            ImmediateGlideSize(
                requestBuilder.overrideSize()
                    ?: GlideSize(CoreTarget.SIZE_ORIGINAL, CoreTarget.SIZE_ORIGINAL)
            )
        }
    val onStateState = rememberUpdatedState(onState)
    val onSuccessState = rememberUpdatedState(onSuccess)
    val onErrorState = rememberUpdatedState(onError)
    val effectiveLoadingPainter = loading ?: (requestBuilder.config.placeholderToken as? Painter)
    val (effectiveFailurePainter, hasExplicitFailure) =
        resolveBuilderFailurePainter(
            explicitFailureProvided = failure != null,
            explicitFailurePainter = failure,
            requestBuilder = requestBuilder,
            fallbackLoadingPainter = effectiveLoadingPainter,
        )
    return rememberGlidePainterInternal(
        requestBuilder = requestBuilder,
        size = resolvedSize,
        loadingPainter = effectiveLoadingPainter,
        failurePainter = effectiveFailurePainter,
        transitionFactory = transition,
        hasExplicitFailurePlaceholder = hasExplicitFailure,
        onStateState = onStateState,
        onSuccessState = onSuccessState,
        onErrorState = onErrorState,
    )
}

internal fun resolveBuilderFailurePainter(
    explicitFailureProvided: Boolean,
    explicitFailurePainter: Painter?,
    requestBuilder: GlideRequestBuilder,
    fallbackLoadingPainter: Painter?,
): Pair<Painter?, Boolean> {
    val fallbackPainter =
        if (requestBuilder.model == null) {
            requestBuilder.config.fallbackToken as? Painter
        } else {
            null
        }
    val errorPainter = requestBuilder.config.errorToken as? Painter
    return when {
        explicitFailureProvided -> explicitFailurePainter to true
        fallbackPainter != null -> fallbackPainter to true
        errorPainter != null -> errorPainter to true
        else -> fallbackLoadingPainter to false
    }
}

@Composable
@Suppress("LongParameterList")
internal fun rememberGlidePainterInternal(
    requestBuilder: GlideRequestBuilder,
    size: ResolvableGlideSize,
    loadingPainter: Painter?,
    failurePainter: Painter?,
    transitionFactory: Transition.Factory = DoNotTransition,
    hasExplicitFailurePlaceholder: Boolean = failurePainter != null,
    onStateState: State<((RequestState) -> Unit)?>? = null,
    onSuccessState: State<((RequestState.Success) -> Unit)?>? = null,
    onErrorState: State<((RequestState.Failure) -> Unit)?>? = null,
): GlidePainter {
    val scope = rememberCoroutineScope()
    val lifecycleState = rememberGlideLifecycleState()
    return remember(
        requestBuilder,
        size,
        lifecycleState,
        loadingPainter,
        failurePainter,
        transitionFactory,
        hasExplicitFailurePlaceholder,
    ) {
        GlidePainter(
            requestBuilder = requestBuilder,
            size = size,
            scope = scope,
            lifecycleState = lifecycleState,
            loadingPainter = loadingPainter,
            failurePainter = failurePainter,
            transitionFactory = transitionFactory,
            hasExplicitFailurePlaceholder = hasExplicitFailurePlaceholder,
            onStateProvider = onStateState,
            onSuccessProvider = onSuccessState,
            onErrorProvider = onErrorState,
        )
    }
}
