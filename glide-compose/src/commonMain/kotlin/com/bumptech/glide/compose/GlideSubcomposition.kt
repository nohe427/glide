package com.bumptech.glide.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter

/**
 * Receiver scope passed to [GlideSubcomposition]'s `content` lambda, exposing the current
 * [RequestState] (`Loading`, `Success`, or `Failure`) and the Compose [Painter] backed by
 * `:glide-core`.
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
 * Layout measurement matches [GlideImage]: when [requestBuilderTransform] specifies an explicit
 * `override(width, height)`, the load starts immediately; otherwise [GlideSubcomposition] observes
 * the wrapping [Box]'s layout constraints safely (ignoring zero-width or zero-height constraints
 * without crashing).
 *
 * Lifecycle observation honors [GlideRequestBuilder.clearOnStop] and pauses/resumes
 * [GlideAnimatablePainter]s automatically, releasing underlying engine resources cleanly when
 * disposed.
 */
@Composable
@Suppress("LongParameterList")
public fun GlideSubcomposition(
    model: Any?,
    modifier: Modifier = Modifier,
    requestManager: GlideRequestManager? = LocalGlideRequestManager.current,
    requestBuilderTransform: GlideRequestBuilderTransform = { it },
    transition: Transition.Factory = DoNotTransition,
    content: @Composable GlideSubcompositionScope.() -> Unit,
) {
    val effectiveRequestManager = requestManager ?: rememberDefaultGlideRequestManager()
    val requestBuilder =
        remember(model, effectiveRequestManager, requestBuilderTransform) {
            requestBuilderTransform(effectiveRequestManager.load(model))
        }

    val overrideSize = requestBuilder.overrideSize()
    val (size, finalModifier) = rememberSizeAndModifier(overrideSize, modifier)

    val painter =
        rememberGlidePainterInternal(
            requestBuilder = requestBuilder,
            size = size,
            loadingPainter = null,
            failurePainter = null,
            transitionFactory = transition,
        )
    val scope = remember(painter) { GlideSubcompositionScopeImpl(painter) }

    Box(modifier = finalModifier) { scope.content() }
}
