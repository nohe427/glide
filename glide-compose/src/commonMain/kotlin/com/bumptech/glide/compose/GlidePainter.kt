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
import androidx.compose.ui.platform.LocalInspectionMode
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
import kotlin.coroutines.EmptyCoroutineContext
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
    private val requestBuilder: GlideRequestBuilder?,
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
    private val imageToPainter: (PlatformImage) -> Painter = DEFAULT_IMAGE_TO_PAINTER,
) : Painter(), RememberObserver {
    private val clearOnStop: Boolean = requestBuilder?.clearOnStop == true
    private val parentScope: CoroutineScope = scope

    private var statusState by mutableStateOf(GlidePainterStatus.CLEARED)
    internal val requestStateHolder: MutableState<RequestState> =
        mutableStateOf(RequestState.Loading)
    internal val currentImageHolder: MutableState<PlatformImage?> = mutableStateOf(null)
    private var alpha by mutableFloatStateOf(DefaultAlpha)
    private var colorFilter by mutableStateOf<ColorFilter?>(null)
    private var layoutDirection by mutableStateOf(LayoutDirection.Ltr)
    private var delegate by
        mutableStateOf<Painter?>(if (requestBuilder == null) loadingPainter else null)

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
    private var loadingObserver: RefCountedObserverPainter? = null
    private var failureObserver: RefCountedObserverPainter? = null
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
        drawWithLayoutDirection(
            activeDelegate,
            this@GlidePainter.layoutDirection,
            alpha,
            colorFilter,
        )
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
        if (requestBuilder == null) {
            return
        }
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
        if (requestBuilder != null) {
            cancelAndClear(abandoned = false)
        }
    }

    override fun onAbandoned() {
        if (requestBuilder != null) {
            cancelAndClear(abandoned = true)
        }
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
                requestBuilder?.glideCore?.engine?.release(syncToRelease)
            }
            if (!isRemembered) {
                loadingObserver?.unpin(abandoned)
                failureObserver?.unpin(abandoned)
                loadingObserver = null
                failureObserver = null
            }
        }
    }

    private fun clearImageAndDelegate(abandoned: Boolean) {
        setAnimatableRunning(false)
        hasRenderedThumbnail = false
        lastThumbnailPainter = null
        lastDispatchedState = null
        updateDelegate(
            newDelegate = null,
            image = null,
            abandoned = abandoned,
            rememberNewBeforeForgetOld = false,
        )
        statusState = GlidePainterStatus.CLEARED
        requestStateHolder.value = RequestState.Loading
    }

    private fun trySyncMemoryCacheHit(resolvedSizeOverride: GlideSize? = null): Boolean {
        val builder = requestBuilder
        val model = builder?.model
        val resolvedSize = resolvedSizeOverride ?: (size as? ImmediateGlideSize)?.size
        val hit =
            if (builder != null && model != null && resolvedSize != null) {
                val effectiveConfig = resolveEffectiveConfig(builder)
                if (isSyncMemoryHitEligible(builder, effectiveConfig)) {
                    val engine = builder.glideCore.engine
                    val engineKey = getOrCreateSyncEngineKey(model, resolvedSize, effectiveConfig)
                    val memoryHit = engine.tryLoadFromMemory(engineKey, isMemoryCacheable = true)
                    val received = memoryHit?.get()
                    if (received is PlatformImage) {
                        deliverSyncMemoryCacheHit(builder, memoryHit, received)
                        true
                    } else {
                        if (memoryHit != null) {
                            engine.release(memoryHit)
                        }
                        false
                    }
                } else {
                    false
                }
            } else {
                false
            }
        return hit
    }

    private fun isSyncMemoryHitEligible(
        builder: GlideRequestBuilder,
        effectiveConfig: RequestConfig,
    ): Boolean =
        builder.thumbnailBuilder == null &&
            builder.thumbnailSizeMultiplier == null &&
            effectiveConfig.isMemoryCacheable &&
            effectiveConfig.requestListeners.isEmpty()

    private fun deliverSyncMemoryCacheHit(
        builder: GlideRequestBuilder,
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
                builder.glideCore.engine.release(memoryHit)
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
        val builder = requestBuilder ?: return
        statusState = GlidePainterStatus.RUNNING
        hasRenderedThumbnail = false
        lastThumbnailPainter = null
        val resolvedLoadingPainter = resolvePlaceholder(isFailure = false)
        updateDelegate(
            newDelegate = resolvedLoadingPainter,
            image = null,
            abandoned = false,
            rememberNewBeforeForgetOld = false,
        )
        if (clearOnStop || (hasExplicitFailurePlaceholder && failurePainter === loadingPainter)) {
            loadingObserver?.pin()
        }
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
        val requestScope = activeScope + builder.glideCore.dispatchers.sourceDispatcher
        val events = Channel<PainterLoadEvent>(Channel.UNLIMITED)
        val target = ComposeRequestTarget(resolvedSize)
        val rootRequest =
            CoordinatedRequestFactory.build(
                builder = builder,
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
            is PainterLoadEvent.Ready ->
                if (!event.isThumbnail) {
                    applyPrimaryReady(event.image, event.dataSource, activeScope)
                } else if (statusState == GlidePainterStatus.RUNNING) {
                    val rawTarget = convertImageToPainter(event.image)
                    val targetPainter =
                        if (rawTarget is RememberObserver) {
                            wrapRememberObserver(rawTarget)
                        } else {
                            rawTarget
                        }
                    transitionToTarget(
                        targetPainter = targetPainter,
                        image = event.image,
                        dataSource = event.dataSource,
                        activeScope = activeScope,
                    )
                    hasRenderedThumbnail = true
                    lastThumbnailPainter = targetPainter
                }
            is PainterLoadEvent.Failed -> handleFailedEvent(event = event)
        }
    }

    private fun applyPrimaryReady(
        image: PlatformImage,
        dataSource: CoreDataSource,
        activeScope: CoroutineScope,
    ) {
        val targetPainter = convertImageToPainter(image)
        transitionToTarget(
            targetPainter = targetPainter,
            image = image,
            dataSource = dataSource,
            activeScope = activeScope,
        )
        hasRenderedThumbnail = false
        lastThumbnailPainter = null
        statusState = GlidePainterStatus.SUCCEEDED
        if (clearOnStop) {
            loadingObserver?.pin()
        } else {
            loadingObserver?.unpin(abandoned = false)
        }
        dispatchRequestState(RequestState.Success(painter = targetPainter, dataSource = dataSource))
    }

    private fun transitionToTarget(
        targetPainter: Painter,
        image: PlatformImage,
        dataSource: CoreDataSource,
        activeScope: CoroutineScope,
    ) {
        val transitionedPainter: Painter
        val rememberBeforeForget: Boolean
        if (transitionFactory === DoNotTransition) {
            transitionedPainter = targetPainter
            rememberBeforeForget = false
        } else {
            val lo = loadingObserver
            val transitionPlaceholder =
                lastThumbnailPainter
                    ?: when {
                        lo != null && !lo.isDisposed -> lo
                        transitionFactory is CrossFade &&
                            dataSource == CoreDataSource.MEMORY_CACHE -> loadingPainter
                        else -> resolvePlaceholder(isFailure = false)
                    }
            transitionedPainter =
                transitionFactory
                    .build()
                    .createPainter(
                        placeholder = transitionPlaceholder,
                        target = targetPainter,
                        dataSource = dataSource,
                        scope = activeScope,
                    )
            rememberBeforeForget = transitionPlaceholder != null
        }
        updateDelegate(
            newDelegate = transitionedPainter,
            image = image,
            abandoned = false,
            rememberNewBeforeForgetOld = rememberBeforeForget,
        )
    }

    private fun handleFailedEvent(event: PainterLoadEvent.Failed) {
        if (statusState == GlidePainterStatus.SUCCEEDED) {
            return
        }
        statusState = GlidePainterStatus.FAILED
        if (!hasRenderedThumbnail || hasExplicitFailurePlaceholder) {
            hasRenderedThumbnail = false
            lastThumbnailPainter = null
            val targetFailurePainter = resolvePlaceholder(isFailure = true)
            updateDelegate(
                newDelegate = targetFailurePainter,
                image = null,
                abandoned = false,
                rememberNewBeforeForgetOld =
                    targetFailurePainter != null && targetFailurePainter === loadingObserver,
            )
            if (clearOnStop) {
                failureObserver?.pin()
            } else {
                loadingObserver?.unpin(abandoned = false)
            }
        }
        dispatchRequestState(RequestState.Failure(event.exception))
    }

    private fun resolvePlaceholder(isFailure: Boolean): Painter? {
        val raw: Painter?
        val existing: RefCountedObserverPainter?
        if (!isFailure || failurePainter === loadingPainter) {
            raw = loadingPainter
            existing = loadingObserver
        } else {
            raw = failurePainter
            existing = failureObserver
        }
        return when {
            raw !is RememberObserver -> raw
            existing != null && !existing.isDisposed -> existing
            else ->
                wrapRememberObserver(raw).also { wrapped ->
                    if (raw === loadingPainter) {
                        loadingObserver = wrapped
                    }
                    if (raw === failurePainter) {
                        failureObserver = wrapped
                    }
                }
        }
    }

    private fun wrapRememberObserver(painter: Painter): RefCountedObserverPainter =
        if (painter is GlideAnimatablePainter) {
            RefCountedAnimatableObserverPainter(painter)
        } else {
            RefCountedObserverPainter(painter)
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
        rememberNewBeforeForgetOld: Boolean,
    ) {
        val oldDelegate = delegate
        if (newDelegate !== oldDelegate) {
            (oldDelegate as? GlideAnimatablePainter)?.stopAnimation()
            currentImageHolder.value = image
            delegate = newDelegate
            val newObserver = newDelegate as? RememberObserver
            if (rememberNewBeforeForgetOld) {
                newObserver?.onRemembered()
            }
            if (oldDelegate is RememberObserver) {
                if (abandoned) {
                    oldDelegate.onAbandoned()
                } else {
                    oldDelegate.onForgotten()
                }
            }
            if (!rememberNewBeforeForgetOld) {
                newObserver?.onRemembered()
            }
            setAnimatableRunning(lifecycleState.isAnimationStarted)
            if (isRemembered && newDelegate.needsAnimationLifecycle()) {
                ensureAnimationLifecycleJobIfNeeded()
            }
        } else {
            currentImageHolder.value = image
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

    private fun Painter?.needsAnimationLifecycle(): Boolean =
        when (this) {
            null -> false
            is CrossFadePainter ->
                target is GlideAnimatablePainter ||
                    (dataSource != CoreDataSource.MEMORY_CACHE &&
                        placeholder is GlideAnimatablePainter)
            is GlideAnimatablePainter -> true
            else -> false
        }

    private fun convertImageToPainter(image: PlatformImage): Painter =
        if (imageToPainter === DEFAULT_IMAGE_TO_PAINTER) {
            image.toPainter(scope = parentScope, lifecycleState = lifecycleState)
        } else {
            imageToPainter(image)
        }

    private fun maybeApplySizeMultiplier(dimension: Int, sizeMultiplier: Float): Int =
        if (dimension == CoreTarget.SIZE_ORIGINAL) {
            dimension
        } else {
            (sizeMultiplier * dimension).roundToInt()
        }
}

private val DEFAULT_IMAGE_TO_PAINTER: (PlatformImage) -> Painter = { it.toPainter() }

internal fun resolveEffectiveConfig(builder: GlideRequestBuilder): RequestConfig =
    if (builder.config === RequestConfig.DEFAULT) {
        builder.glideCore.defaultRequestConfig
    } else {
        builder.config
    }

private fun DrawScope.drawWithLayoutDirection(
    target: Painter,
    targetLayoutDirection: LayoutDirection,
    alpha: Float,
    colorFilter: ColorFilter?,
) {
    val previousDirection = drawContext.layoutDirection
    if (previousDirection != targetLayoutDirection) {
        drawContext.layoutDirection = targetLayoutDirection
        try {
            with(target) { draw(size, alpha, colorFilter) }
        } finally {
            drawContext.layoutDirection = previousDirection
        }
    } else {
        with(target) { draw(size, alpha, colorFilter) }
    }
}

private open class RefCountedObserverPainter(private val target: Painter) :
    Painter(), RememberObserver {
    private val observer: RememberObserver = target as RememberObserver
    private var currentAlpha: Float = DefaultAlpha
    private var currentColorFilter: ColorFilter? = null
    private var currentLayoutDirection: LayoutDirection = LayoutDirection.Ltr
    private var activeCount: Int = 0
    private var isPinned: Boolean = false
    private var hasBeenRemembered: Boolean = false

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
        if (!isDisposed) {
            drawWithLayoutDirection(
                target,
                currentLayoutDirection,
                currentAlpha,
                currentColorFilter,
            )
        }
    }

    fun pin() {
        if (hasBeenRemembered && !isDisposed && !isPinned) {
            isPinned = true
            activeCount++
        }
    }

    fun unpin(abandoned: Boolean) {
        if (isPinned) {
            isPinned = false
            release(abandoned)
        }
    }

    override fun onRemembered() {
        if (isDisposed) {
            return
        }
        activeCount++
        if (!hasBeenRemembered) {
            hasBeenRemembered = true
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

private class RefCountedAnimatableObserverPainter(target: Painter) :
    RefCountedObserverPainter(target), GlideAnimatablePainter {
    private val animatable: GlideAnimatablePainter = target as GlideAnimatablePainter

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
                RequestConfig.Builder(resolveEffectiveConfig(builder))
                    .override(effectiveSize.width, effectiveSize.height)
                    .sizeMultiplier(multiplier)
                    .priority(thumbPriority)
                    .build()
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
            RequestConfig.Builder(baseConfig)
                .override(effectiveSize.width, effectiveSize.height)
                .priority(effectivePriority)
                .build()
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
    if (LocalInspectionMode.current) {
        val previewPainter = loading ?: failure
        return remember(previewPainter) { createPreviewGlidePainter(previewPainter) }
    }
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
    val effectiveConfig = resolveEffectiveConfig(requestBuilder)
    val effectiveLoadingPainter = loading ?: (effectiveConfig.placeholderToken as? Painter)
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

private fun createPreviewGlidePainter(previewPainter: Painter?): GlidePainter =
    GlidePainter(
        requestBuilder = null,
        size = ImmediateGlideSize(GlideSize(CoreTarget.SIZE_ORIGINAL, CoreTarget.SIZE_ORIGINAL)),
        scope = CoroutineScope(EmptyCoroutineContext),
        lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STOPPED),
        loadingPainter = previewPainter,
    )

internal fun resolveBuilderFailurePainter(
    explicitFailureProvided: Boolean,
    explicitFailurePainter: Painter?,
    requestBuilder: GlideRequestBuilder,
    fallbackLoadingPainter: Painter?,
): Pair<Painter?, Boolean> {
    val effectiveConfig = resolveEffectiveConfig(requestBuilder)
    val fallbackPainter =
        if (requestBuilder.model == null) {
            effectiveConfig.fallbackToken as? Painter
        } else {
            null
        }
    val errorPainter = effectiveConfig.errorToken as? Painter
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
