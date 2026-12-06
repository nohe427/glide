@file:Suppress("MatchingDeclarationName")

package com.bumptech.glide.compose

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode

/**
 * Content to display during a particular state of a [GlideImage] request, such as while loading or
 * after failure.
 *
 * Prefer [placeholder] overloads accepting a [Painter] or [Color] when possible, as they trigger
 * fewer recompositions than the `@Composable` variant.
 */
@Stable
public sealed class Placeholder {
    internal class OfPainter(internal val painter: Painter?) : Placeholder() {
        override fun equals(other: Any?): Boolean =
            this === other || (other is OfPainter && painter == other.painter)

        override fun hashCode(): Int = painter?.hashCode() ?: 0
    }

    internal class OfComposable(internal val composable: @Composable () -> Unit) : Placeholder()

    internal fun maybePainter(): Painter? =
        when (this) {
            is OfPainter -> painter
            is OfComposable -> null
        }

    internal fun maybeComposable(): (@Composable () -> Unit)? =
        when (this) {
            is OfComposable -> composable
            is OfPainter -> null
        }
}

/** Creates a [Placeholder] backed by a Compose [Painter] (or `null` for an empty placeholder). */
public fun placeholder(painter: Painter?): Placeholder = Placeholder.OfPainter(painter)

/** Creates a solid-[Color] [Placeholder] backed by a [ColorPainter]. */
public fun placeholder(color: Color): Placeholder = Placeholder.OfPainter(ColorPainter(color))

/** Creates a [Placeholder] backed by an arbitrary [composable] rendered inside a sized [Box]. */
public fun placeholder(composable: @Composable () -> Unit): Placeholder =
    Placeholder.OfComposable(composable)

/**
 * Loads [model] via `:glide-core` and displays the resulting image across Android, JVM Desktop,
 * Apple (iOS/macOS), and WasmJs targets.
 *
 * [contentScale] automatically maps [ContentScale.Crop] to [GlideRequestBuilder.centerCrop] and
 * [ContentScale.Fit] / [ContentScale.Inside] to [GlideRequestBuilder.centerInside]. Any automatic
 * scaling option can be overridden inside [requestBuilderTransform] (or disabled with
 * [GlideRequestBuilder.dontTransform]).
 *
 * If [requestManager] is `null`, [GlideImage] uses [LocalGlideRequestManager] if provided, or falls
 * back to a remembered platform-default [GlideRequestManager].
 *
 * If [requestBuilderTransform] does not set an explicit `override(width, height)`, [GlideImage]
 * observes layout [androidx.compose.ui.unit.Constraints] safely (ignoring invalid zero-width or
 * zero-height constraints without crashing).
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
    requestManager: GlideRequestManager? = LocalGlideRequestManager.current,
    requestBuilderTransform: (GlideRequestBuilder) -> GlideRequestBuilder = { it },
) {
    if (LocalInspectionMode.current && loading is Placeholder.OfPainter) {
        val previewPainter = loading.painter ?: EmptyPlatformImagePainter(0, 0)
        Image(
            painter = previewPainter,
            contentDescription = contentDescription,
            modifier = modifier,
            alignment = alignment,
            contentScale = contentScale,
            alpha = alpha,
            colorFilter = colorFilter,
        )
        return
    }

    val effectiveRequestManager = requestManager ?: rememberDefaultGlideRequestManager()
    val requestBuilder =
        remember(model, effectiveRequestManager, requestBuilderTransform, contentScale) {
            requestBuilderTransform(
                effectiveRequestManager.load(model).applyContentScale(contentScale)
            )
        }

    val overrideSize = requestBuilder.overrideSize()
    val (size, finalModifier) = rememberSizeAndModifier(overrideSize, modifier)

    val loadingPainter = loading?.maybePainter()
    val failurePainter =
        when (failure) {
            null -> loadingPainter
            is Placeholder.OfPainter -> failure.painter
            is Placeholder.OfComposable -> null
        }

    val painter =
        rememberGlidePainterInternal(
            requestBuilder = requestBuilder,
            size = size,
            loadingPainter = loadingPainter,
            failurePainter = failurePainter,
        )

    val loadingComposable = loading?.maybeComposable()
    val failureComposable = failure?.maybeComposable()

    if (loadingComposable != null && painter.status.showPlaceholder()) {
        Box(modifier = finalModifier) { loadingComposable() }
    } else if (failureComposable != null && painter.status == GlidePainterStatus.FAILED) {
        Box(modifier = finalModifier) { failureComposable() }
    } else {
        Image(
            painter = painter,
            contentDescription = contentDescription,
            modifier = finalModifier,
            alignment = alignment,
            contentScale = contentScale,
            alpha = alpha,
            colorFilter = colorFilter,
        )
    }
}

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

private data class SizeAndModifier(val size: ResolvableGlideSize, val modifier: Modifier)

@Composable
private fun rememberSizeAndModifier(overrideSize: GlideSize?, modifier: Modifier): SizeAndModifier =
    remember(overrideSize, modifier) {
        if (overrideSize != null) {
            SizeAndModifier(ImmediateGlideSize(overrideSize), modifier)
        } else {
            val sizeObserver = SizeObserver()
            SizeAndModifier(
                AsyncGlideSize(sizeObserver::getSize),
                modifier.sizeObservingModifier(sizeObserver),
            )
        }
    }
