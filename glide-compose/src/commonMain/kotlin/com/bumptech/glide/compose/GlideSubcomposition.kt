package com.bumptech.glide.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter

/**
 * Receiver scope passed to [GlideSubcomposition]'s `content` lambda, exposing the current
 * [RequestState] (`Loading`, `Success`, or `Failure`) and the Compose [Painter] backed by
 * `:glide-core`.
 *
 * @sample com.bumptech.glide.compose.samples.glideSubcompositionSample
 */
@Stable
public interface GlideSubcompositionScope {
    /** Current [RequestState] of the image load. */
    public val state: RequestState

    /**
     * Compose [Painter] reflecting the current load state, ready to render inside
     * [androidx.compose.foundation.Image] or custom drawing modifiers.
     */
    public val painter: Painter
}

@Stable
internal class GlideSubcompositionScopeImpl(override val painter: GlidePainter) :
    GlideSubcompositionScope {
    override val state: RequestState
        get() = painter.requestState
}

/**
 * Loads [model] via `:glide-core` and invokes [content] with a [GlideSubcompositionScope] exposing
 * explicit [RequestState] (`Loading`, `Success(painter, dataSource)`, `Failure(throwable)`) and the
 * managed [Painter].
 *
 * Declarative [options] compose cleanly before [requestBuilderTransform], supporting progressive
 * thumbnails, error fallbacks, and `null`-model fallbacks. Compose-safe state callbacks ([onState],
 * [onSuccess], [onError]) are wrapped via [rememberUpdatedState] and never trigger load restarts
 * when lambda identities change across parent recompositions.
 *
 * Layout measurement matches [GlideImage]: when [options] or [requestBuilderTransform] specifies an
 * explicit `override(width, height)`, the load starts immediately; otherwise [GlideSubcomposition]
 * observes the wrapping [Box]'s layout constraints safely (ignoring zero-width or zero-height
 * constraints without crashing).
 *
 * Lifecycle observation honors [GlideRequestBuilder.clearOnStop] and pauses/resumes
 * [GlideAnimatablePainter]s automatically, releasing underlying engine resources cleanly when
 * disposed.
 *
 * @sample com.bumptech.glide.compose.samples.glideSubcompositionSample
 */
@Composable
@Suppress("LongParameterList")
public fun GlideSubcomposition(
    model: Any?,
    modifier: Modifier = Modifier,
    requestManager: GlideRequestManager? = LocalGlideRequestManager.current,
    options: GlideRequestOptions = GlideRequestOptions.DEFAULT,
    requestBuilderTransform: GlideRequestBuilderTransform = { it },
    transition: Transition.Factory = DoNotTransition,
    onState: ((RequestState) -> Unit)? = null,
    onSuccess: ((RequestState.Success) -> Unit)? = null,
    onError: ((RequestState.Failure) -> Unit)? = null,
    content: @Composable GlideSubcompositionScope.() -> Unit,
) {
    val effectiveRequestManager = requestManager ?: rememberDefaultGlideRequestManager()
    val requestBuilder =
        remember(model, effectiveRequestManager, options, requestBuilderTransform) {
            requestBuilderTransform(effectiveRequestManager.load(model).apply(options))
        }

    val overrideSize = requestBuilder.overrideSize()
    val (size, finalModifier) = rememberSizeAndModifier(overrideSize, modifier)

    val onStateState = rememberUpdatedState(onState)
    val onSuccessState = rememberUpdatedState(onSuccess)
    val onErrorState = rememberUpdatedState(onError)

    val loadingPainter = requestBuilder.config.placeholderToken as? Painter
    val (failurePainter, hasExplicitFailure) =
        resolveBuilderFailurePainter(
            explicitFailureProvided = false,
            explicitFailurePainter = null,
            requestBuilder = requestBuilder,
            fallbackLoadingPainter = loadingPainter,
        )

    val painter =
        rememberGlidePainterInternal(
            requestBuilder = requestBuilder,
            size = size,
            loadingPainter = loadingPainter,
            failurePainter = failurePainter,
            transitionFactory = transition,
            hasExplicitFailurePlaceholder = hasExplicitFailure,
            onStateState = onStateState,
            onSuccessState = onSuccessState,
            onErrorState = onErrorState,
        )
    val scope = remember(painter) { GlideSubcompositionScopeImpl(painter) }

    Box(modifier = finalModifier) { scope.content() }
}
