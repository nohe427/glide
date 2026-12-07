package com.bumptech.glide.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.LayoutDirection
import com.bumptech.glide.core.LoadState
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.coroutines.flow
import com.bumptech.glide.core.request.target.CoreTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus

/** Lifecycle status of an image load managed by [GlidePainter]. */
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
 * Multiplatform Compose [Painter] and [RememberObserver] that collects `:glide-core`'s
 * [com.bumptech.glide.core.GlideCore.loadFlow], coordinates [GlideLifecycleState] (honoring
 * [GlideRequestBuilder.clearOnStop] and pausing/resuming [GlideAnimatablePainter]s), and releases
 * underlying engine resources cleanly on [onForgotten] and [onAbandoned].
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
        val existingScope = painterScope
        val activeScope =
            if (painterJob?.isActive == true && existingScope != null) {
                existingScope
            } else {
                val newJob = SupervisorJob(parent = parentScope.coroutineContext[Job])
                val newScope = parentScope + newJob
                painterJob = newJob
                painterScope = newScope
                newScope
            }
        if (clearOnStop) {
            if (currentJob?.isActive != true) {
                currentJob =
                    activeScope.launch {
                        lifecycleState.isClearScopeStartedFlow.collectLatest { isStarted ->
                            if (isStarted) {
                                try {
                                    collectRequest()
                                } catch (e: CancellationException) {
                                    clearImageAndDelegate(abandoned = false)
                                    throw e
                                }
                            } else {
                                clearImageAndDelegate(abandoned = false)
                            }
                        }
                    }
            }
        } else if (currentJob?.isActive != true) {
            currentJob = activeScope.launch { collectRequest() }
        }

        if (animationLifecycleJob?.isActive != true) {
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

    override fun onForgotten() {
        cancelAndClear(abandoned = false)
    }

    override fun onAbandoned() {
        cancelAndClear(abandoned = true)
    }

    private fun cancelAndClear(abandoned: Boolean) {
        currentJob?.cancel()
        currentJob = null
        animationLifecycleJob?.cancel()
        animationLifecycleJob = null
        painterJob?.cancel()
        painterJob = null
        painterScope = null
        clearImageAndDelegate(abandoned = abandoned)
    }

    private fun clearImageAndDelegate(abandoned: Boolean) {
        setAnimatableRunning(false)
        updateDelegate(newDelegate = null, image = null, abandoned = abandoned)
        statusState = GlidePainterStatus.CLEARED
        requestStateHolder.value = RequestState.Loading
    }

    private suspend fun collectRequest() {
        statusState = GlidePainterStatus.RUNNING
        requestStateHolder.value = RequestState.Loading
        updateDelegate(newDelegate = loadingPainter, image = null, abandoned = false)

        val resolvedSize =
            when (size) {
                is ImmediateGlideSize -> size.size
                is AsyncGlideSize -> size.getSize()
            }

        val imageRequest = requestBuilder.buildImageRequest(resolvedSize)
        imageRequest.flow(requestBuilder.glideCore).collect { state ->
            when (state) {
                is LoadState.Loading -> {
                    statusState = GlidePainterStatus.RUNNING
                    requestStateHolder.value = RequestState.Loading
                    updateDelegate(newDelegate = loadingPainter, image = null, abandoned = false)
                }
                is LoadState.Success -> {
                    val image = state.value
                    val loadedPainter = image.toPainter()
                    val activeScope = painterScope ?: parentScope
                    val transitionedPainter =
                        transitionFactory
                            .build()
                            .createPainter(
                                placeholder = loadingPainter,
                                target = loadedPainter,
                                dataSource = state.dataSource,
                                scope = activeScope,
                            )
                    statusState = GlidePainterStatus.SUCCEEDED
                    requestStateHolder.value =
                        RequestState.Success(painter = loadedPainter, dataSource = state.dataSource)
                    updateDelegate(
                        newDelegate = transitionedPainter,
                        image = image,
                        abandoned = false,
                    )
                }
                is LoadState.Failure -> {
                    statusState = GlidePainterStatus.FAILED
                    requestStateHolder.value = RequestState.Failure(state.exception)
                    updateDelegate(newDelegate = failurePainter, image = null, abandoned = false)
                }
            }
        }
    }

    private fun updateDelegate(newDelegate: Painter?, image: PlatformImage?, abandoned: Boolean) {
        val oldDelegate = delegate
        if (newDelegate !== oldDelegate) {
            (oldDelegate as? GlideAnimatablePainter)?.stopAnimation()
            if (abandoned) {
                (oldDelegate as? RememberObserver)?.onAbandoned()
            } else {
                (oldDelegate as? RememberObserver)?.onForgotten()
            }
            currentImageHolder.value = image
            delegate = newDelegate
            (newDelegate as? RememberObserver)?.onRemembered()
            if (lifecycleState.isAnimationStarted) {
                (newDelegate as? GlideAnimatablePainter)?.startAnimation()
            } else {
                (newDelegate as? GlideAnimatablePainter)?.stopAnimation()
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
}

/**
 * Remembers a [GlidePainter] loading [model] with the configured [requestManager] (or
 * [LocalGlideRequestManager] / platform default), optional [transition], and
 * [requestBuilderTransform].
 *
 * When [requestBuilderTransform] does not set an explicit `override(width, height)`, this helper
 * loads using [CoreTarget.SIZE_ORIGINAL]. Prefer [GlideImage] when you want automatic layout-based
 * sizing.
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
    requestBuilderTransform: GlideRequestBuilderTransform = { it },
): GlidePainter {
    val effectiveRequestManager = requestManager ?: rememberDefaultGlideRequestManager()
    val requestBuilder =
        remember(model, effectiveRequestManager, requestBuilderTransform, contentScale) {
            requestBuilderTransform(
                effectiveRequestManager.load(model).applyContentScale(contentScale)
            )
        }
    val resolvedSize =
        remember(requestBuilder) {
            ImmediateGlideSize(
                requestBuilder.overrideSize()
                    ?: GlideSize(CoreTarget.SIZE_ORIGINAL, CoreTarget.SIZE_ORIGINAL)
            )
        }
    return rememberGlidePainterInternal(
        requestBuilder = requestBuilder,
        size = resolvedSize,
        loadingPainter = loading,
        failurePainter = failure ?: loading,
        transitionFactory = transition,
    )
}

@Composable
internal fun rememberGlidePainterInternal(
    requestBuilder: GlideRequestBuilder,
    size: ResolvableGlideSize,
    loadingPainter: Painter?,
    failurePainter: Painter?,
    transitionFactory: Transition.Factory = DoNotTransition,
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
    ) {
        GlidePainter(
            requestBuilder = requestBuilder,
            size = size,
            scope = scope,
            lifecycleState = lifecycleState,
            loadingPainter = loadingPainter,
            failurePainter = failurePainter,
            transitionFactory = transitionFactory,
        )
    }
}
