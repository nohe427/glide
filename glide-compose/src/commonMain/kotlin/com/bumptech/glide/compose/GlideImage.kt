@file:Suppress("MatchingDeclarationName")

package com.bumptech.glide.compose

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import com.bumptech.glide.core.PlatformImage

/**
 * Content to display during a particular state of a [GlideImage] request, such as while loading or
 * after failure.
 *
 * Prefer [placeholder] overloads accepting a [Painter] or [Color] when possible, as they trigger
 * fewer recompositions than the `@Composable` variant.
 *
 * @sample com.bumptech.glide.compose.samples.placeholderVariantsSample
 */
@Stable
public sealed class Placeholder {
    internal class OfPainter(internal val painter: Painter?) : Placeholder() {
        override fun equals(other: Any?): Boolean =
            this === other || (other is OfPainter && painter == other.painter)

        override fun hashCode(): Int = painter?.hashCode() ?: 0
    }

    internal class OfComposablePainter(
        private val key: Any? = null,
        internal val resolvePainter: @Composable () -> Painter?,
    ) : Placeholder() {
        override fun equals(other: Any?): Boolean =
            this === other || (key != null && other is OfComposablePainter && key == other.key)

        override fun hashCode(): Int = key?.hashCode() ?: super.hashCode()
    }

    internal class OfComposable(internal val composable: @Composable () -> Unit) : Placeholder() {
        override fun equals(other: Any?): Boolean =
            this === other || (other is OfComposable && composable == other.composable)

        override fun hashCode(): Int = composable.hashCode()
    }

    internal fun maybePainter(): Painter? =
        when (this) {
            is OfPainter -> painter
            is OfComposablePainter,
            is OfComposable -> null
        }

    @Composable
    internal fun resolvePainter(): Painter? =
        when (this) {
            is OfPainter -> painter
            is OfComposablePainter -> resolvePainter.invoke()
            is OfComposable -> null
        }

    internal fun maybeComposable(): (@Composable () -> Unit)? =
        when (this) {
            is OfComposable -> composable
            is OfPainter,
            is OfComposablePainter -> null
        }
}

/**
 * Creates a [Placeholder] backed by a Compose [Painter] (or `null` for an empty placeholder).
 *
 * @sample com.bumptech.glide.compose.samples.placeholderPainterSample
 */
public fun placeholder(painter: Painter?): Placeholder = Placeholder.OfPainter(painter)

/**
 * Creates a solid-[Color] [Placeholder] backed by a [ColorPainter].
 *
 * @sample com.bumptech.glide.compose.samples.placeholderColorSample
 */
public fun placeholder(color: Color): Placeholder = Placeholder.OfPainter(ColorPainter(color))

/**
 * Creates a [Placeholder] backed by an arbitrary [composable] rendered inside a sized [Box].
 *
 * @sample com.bumptech.glide.compose.samples.placeholderComposableSample
 */
public fun placeholder(composable: @Composable () -> Unit): Placeholder =
    Placeholder.OfComposable(composable)

/**
 * Loads [model] via `:glide-core` and displays the resulting image across Android, JVM Desktop,
 * Apple (iOS/macOS), and WasmJs targets.
 *
 * [contentScale] automatically maps [ContentScale.Crop] to [GlideRequestBuilder.centerCrop] and
 * [ContentScale.Fit] / [ContentScale.Inside] to [GlideRequestBuilder.centerInside]. Any automatic
 * scaling option can be overridden by [options] or [requestBuilderTransform] (which applies on top
 * of [options]), while explicit [loading] and [failure] placeholders retain final precedence over
 * static placeholders and preserved thumbnails.
 *
 * Declarative [options] support progressive [GlideRequestOptions.thumbnail] chaining,
 * [GlideRequestOptions.errorRequest] fallbacks, and `null`-model
 * [GlideRequestOptions.fallbackModel] requests backed by `:glide-core`'s request coordinators.
 *
 * Compose-safe state callbacks ([onState], [onSuccess], [onError]) are wrapped with
 * [rememberUpdatedState] and never included in `remember(...)` keys or request equivalence, so
 * changing lambda identities on parent recompositions causes zero load restarts.
 *
 * If [requestManager] is `null`, [GlideImage] uses [LocalGlideRequestManager] if provided, or falls
 * back to a remembered platform-default [GlideRequestManager].
 *
 * If neither [options] nor [requestBuilderTransform] sets an explicit `override(width, height)`,
 * [GlideImage] observes layout [androidx.compose.ui.unit.Constraints] safely (ignoring invalid
 * zero-width or zero-height constraints without crashing).
 *
 * When [LocalInspectionMode] is `true`, [GlideImage] short-circuits before creating any
 * [GlideRequestManager] or [GlidePainter], rendering [loading] (or [failure], or an empty sized
 * container) cleanly without initializing `GlideCore`.
 *
 * @sample com.bumptech.glide.compose.samples.basicGlideImageSample
 * @sample com.bumptech.glide.compose.samples.glideImageWithOptionsAndCallbacksSample
 */
@Composable
@Suppress("LongParameterList")
public fun GlideImage(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.Center,
    contentScale: ContentScale = ContentScale.Fit,
    alpha: Float = DefaultAlpha,
    colorFilter: ColorFilter? = null,
    loading: Placeholder? = null,
    failure: Placeholder? = null,
    transition: Transition.Factory = DoNotTransition,
    requestManager: GlideRequestManager? = LocalGlideRequestManager.current,
    options: GlideRequestOptions = GlideRequestOptions.DEFAULT,
    onState: ((RequestState) -> Unit)? = null,
    onSuccess: ((RequestState.Success) -> Unit)? = null,
    onError: ((RequestState.Failure) -> Unit)? = null,
    requestBuilderTransform: GlideRequestBuilderTransform = { it },
) {
    if (LocalInspectionMode.current) {
        PreviewGlideImage(
            contentDescription = contentDescription,
            modifier = modifier,
            alignment = alignment,
            contentScale = contentScale,
            alpha = alpha,
            colorFilter = colorFilter,
            loading = loading,
            failure = failure,
        )
    } else {
        LiveGlideImage(
            model = model,
            contentDescription = contentDescription,
            modifier = modifier,
            alignment = alignment,
            contentScale = contentScale,
            alpha = alpha,
            colorFilter = colorFilter,
            loading = loading,
            failure = failure,
            transition = transition,
            requestManager = requestManager,
            options = options,
            onState = onState,
            onSuccess = onSuccess,
            onError = onError,
            requestBuilderTransform = requestBuilderTransform,
        )
    }
}

@Composable
@Suppress("LongParameterList")
private fun LiveGlideImage(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier,
    alignment: Alignment,
    contentScale: ContentScale,
    alpha: Float,
    colorFilter: ColorFilter?,
    loading: Placeholder?,
    failure: Placeholder?,
    transition: Transition.Factory,
    requestManager: GlideRequestManager?,
    options: GlideRequestOptions,
    onState: ((RequestState) -> Unit)?,
    onSuccess: ((RequestState.Success) -> Unit)?,
    onError: ((RequestState.Failure) -> Unit)?,
    requestBuilderTransform: GlideRequestBuilderTransform,
) {
    val effectiveRequestManager = requestManager ?: rememberDefaultGlideRequestManager()
    val requestBuilder =
        remember(model, effectiveRequestManager, options, requestBuilderTransform, contentScale) {
            requestBuilderTransform(
                effectiveRequestManager.load(model).applyContentScale(contentScale).apply(options)
            )
        }

    val overrideSize = requestBuilder.overrideSize()
    val (size, finalModifier) = rememberSizeAndModifier(overrideSize, modifier, requestBuilder)

    val effectiveConfig = resolveEffectiveConfig(requestBuilder)
    val loadingPainter =
        when (loading) {
            is Placeholder.OfPainter,
            is Placeholder.OfComposablePainter -> loading.resolvePainter()
            is Placeholder.OfComposable -> null
            null -> effectiveConfig.placeholderToken as? Painter
        }
    val (failurePainter, hasExplicitFailure) =
        resolveFailurePainter(failure, requestBuilder, loadingPainter)

    val onStateState = rememberUpdatedState(onState)
    val onSuccessState = rememberUpdatedState(onSuccess)
    val onErrorState = rememberUpdatedState(onError)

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

    val semanticModifier =
        finalModifier.glideSemantics(
            contentDescription = contentDescription,
            displayedImageState = painter.currentImageHolder,
            requestState = painter.requestStateHolder,
        )

    GlideImageContent(
        painter = painter,
        contentDescription = contentDescription,
        modifier = semanticModifier,
        alignment = alignment,
        contentScale = contentScale,
        alpha = alpha,
        colorFilter = colorFilter,
        loadingComposable = loading?.maybeComposable(),
        failureComposable = failure?.maybeComposable(),
    )
}

@Composable
@Suppress("LongParameterList")
private fun GlideImageContent(
    painter: GlidePainter,
    contentDescription: String?,
    modifier: Modifier,
    alignment: Alignment,
    contentScale: ContentScale,
    alpha: Float,
    colorFilter: ColorFilter?,
    loadingComposable: (@Composable () -> Unit)?,
    failureComposable: (@Composable () -> Unit)?,
) {
    if (
        loadingComposable != null &&
            painter.status.showPlaceholder() &&
            painter.currentImage == null
    ) {
        Box(modifier = modifier, contentAlignment = alignment) { loadingComposable() }
    } else if (failureComposable != null && painter.status == GlidePainterStatus.FAILED) {
        Box(modifier = modifier, contentAlignment = alignment) { failureComposable() }
    } else {
        Image(
            painter = painter,
            contentDescription = contentDescription,
            modifier = modifier,
            alignment = alignment,
            contentScale = contentScale,
            alpha = alpha,
            colorFilter = colorFilter,
        )
    }
}

@Composable
private fun resolveFailurePainter(
    failure: Placeholder?,
    requestBuilder: GlideRequestBuilder,
    fallbackLoadingPainter: Painter?,
): Pair<Painter?, Boolean> =
    when (failure) {
        is Placeholder.OfPainter,
        is Placeholder.OfComposablePainter -> failure.resolvePainter() to true
        is Placeholder.OfComposable -> null to true
        null ->
            resolveBuilderFailurePainter(
                explicitFailureProvided = false,
                explicitFailurePainter = null,
                requestBuilder = requestBuilder,
                fallbackLoadingPainter = fallbackLoadingPainter,
            )
    }

@Composable
@Suppress("LongParameterList")
private fun PreviewGlideImage(
    contentDescription: String?,
    modifier: Modifier,
    alignment: Alignment,
    contentScale: ContentScale,
    alpha: Float,
    colorFilter: ColorFilter?,
    loading: Placeholder?,
    failure: Placeholder?,
) {
    val previewImageState = remember { mutableStateOf<PlatformImage?>(null) }
    val previewRequestState = remember { mutableStateOf<RequestState>(RequestState.Loading) }
    val semanticModifier =
        modifier.glideSemantics(
            contentDescription = contentDescription,
            displayedImageState = previewImageState,
            requestState = previewRequestState,
        )
    when (val previewPlaceholder = resolvePreviewPlaceholder(loading, failure)) {
        is Placeholder.OfComposable ->
            Box(modifier = semanticModifier, contentAlignment = alignment) {
                previewPlaceholder.composable()
            }
        is Placeholder.OfPainter,
        is Placeholder.OfComposablePainter ->
            Image(
                painter = previewPlaceholder.resolvePainter() ?: EmptyPlatformImagePainter(0, 0),
                contentDescription = contentDescription,
                modifier = semanticModifier,
                alignment = alignment,
                contentScale = contentScale,
                alpha = alpha,
                colorFilter = colorFilter,
            )
        null ->
            Image(
                painter = EmptyPlatformImagePainter(0, 0),
                contentDescription = contentDescription,
                modifier = semanticModifier,
                alignment = alignment,
                contentScale = contentScale,
                alpha = alpha,
                colorFilter = colorFilter,
            )
    }
}

internal fun resolvePreviewPlaceholder(loading: Placeholder?, failure: Placeholder?): Placeholder? =
    loading ?: failure

internal fun GlideRequestBuilder.applyContentScale(
    contentScale: ContentScale
): GlideRequestBuilder =
    when (contentScale) {
        ContentScale.Crop -> centerCrop()
        ContentScale.Fit,
        ContentScale.Inside -> centerInside()
        else -> this
    }

private fun GlidePainterStatus.showPlaceholder(): Boolean =
    when (this) {
        GlidePainterStatus.RUNNING,
        GlidePainterStatus.CLEARED -> true
        GlidePainterStatus.SUCCEEDED,
        GlidePainterStatus.FAILED -> false
    }
