package com.bumptech.glide.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateMeasurement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import com.bumptech.glide.core.request.target.CoreTarget
import kotlinx.coroutines.CompletableDeferred

/**
 * Target pixel dimensions used by `:glide-compose` when submitting image requests to `:glide-core`.
 *
 * Both [width] and [height] must satisfy [isValidGlideDimension] (either strictly positive or
 * [CoreTarget.SIZE_ORIGINAL]).
 *
 * @sample com.bumptech.glide.compose.samples.glideSizeOverrideSample
 */
@Immutable
public data class GlideSize(public val width: Int, public val height: Int) {
    init {
        require(width.isValidGlideDimension()) {
            "Invalid GlideSize width: $width (must be > 0 or CoreTarget.SIZE_ORIGINAL)"
        }
        require(height.isValidGlideDimension()) {
            "Invalid GlideSize height: $height (must be > 0 or CoreTarget.SIZE_ORIGINAL)"
        }
    }
}

/**
 * Returns `true` if this dimension is valid for a Glide request (strictly positive or
 * [CoreTarget.SIZE_ORIGINAL]).
 *
 * @sample com.bumptech.glide.compose.samples.glideSizeOverrideSample
 */
public fun Int.isValidGlideDimension(): Boolean = CoreTarget.isValidDimension(this)

/**
 * Represents a [GlideSize] that is either already known synchronously ([ImmediateGlideSize]) or
 * resolved asynchronously during Compose layout ([AsyncGlideSize]).
 *
 * @sample com.bumptech.glide.compose.samples.glideSizeOverrideSample
 */
@Immutable public sealed class ResolvableGlideSize

/**
 * A [ResolvableGlideSize] whose pixel dimensions are known immediately without waiting for layout.
 *
 * @sample com.bumptech.glide.compose.samples.glideSizeOverrideSample
 */
@Immutable public data class ImmediateGlideSize(public val size: GlideSize) : ResolvableGlideSize()

/** A [ResolvableGlideSize] whose pixel dimensions are resolved asynchronously during layout. */
@Immutable
public class AsyncGlideSize(private val getSizeAsync: suspend () -> GlideSize) :
    ResolvableGlideSize() {
    /** Suspends until the layout phase supplies a valid [GlideSize]. */
    public suspend fun getSize(): GlideSize = getSizeAsync()
}

internal class SizeObserver {
    private val size = CompletableDeferred<GlideSize>()

    val isResolved: Boolean
        get() = size.isCompleted

    fun setSize(size: GlideSize) {
        this.size.complete(size)
    }

    suspend fun getSize(): GlideSize = size.await()
}

internal data class SizeAndModifier(val size: ResolvableGlideSize, val modifier: Modifier)

@Composable
internal fun rememberSizeAndModifier(
    overrideSize: GlideSize?,
    modifier: Modifier,
    requestKey: Any? = Unit,
): SizeAndModifier =
    if (overrideSize != null) {
        SizeAndModifier(remember(overrideSize) { ImmediateGlideSize(overrideSize) }, modifier)
    } else {
        // Attach sizeObservingModifier outside remember so modifier updates never allocate a new
        // SizeObserver/AsyncGlideSize and restart GlidePainter loads, while requestKey changes
        // allocate a fresh SizeObserver so updated requests observe current layout constraints.
        val sizeObserver = remember(requestKey) { SizeObserver() }
        val asyncSize = remember(sizeObserver) { AsyncGlideSize(sizeObserver::getSize) }
        SizeAndModifier(asyncSize, modifier.sizeObservingModifier(sizeObserver))
    }

internal fun GlideRequestBuilder.overrideSize(): GlideSize? {
    if (!hasExplicitOverride) {
        return null
    }
    val width = config.overrideWidth
    val height = config.overrideHeight
    return if (width.isValidGlideDimension() && height.isValidGlideDimension()) {
        GlideSize(width, height)
    } else {
        null
    }
}

/**
 * Infers a [GlideSize] from Compose [Constraints], returning `null` if either resolved dimension is
 * invalid (for example `0`-width or `0`-height `FillBounds` constraints before measurement settles)
 * so composition never crashes on zero-sized constraints.
 */
internal fun Constraints.inferredGlideSize(): GlideSize? {
    val width = if (hasBoundedWidth) maxWidth else CoreTarget.SIZE_ORIGINAL
    val height = if (hasBoundedHeight) maxHeight else CoreTarget.SIZE_ORIGINAL
    if (!width.isValidGlideDimension() || !height.isValidGlideDimension()) {
        return null
    }
    return GlideSize(width, height)
}

internal fun Modifier.sizeObservingModifier(sizeObserver: SizeObserver): Modifier =
    this.then(SizeObservingModifierElement(sizeObserver))

internal class SizeObservingModifierElement(private val sizeObserver: SizeObserver) :
    ModifierNodeElement<SizeObservingModifierNode>() {
    override fun create(): SizeObservingModifierNode = SizeObservingModifierNode(sizeObserver)

    override fun update(node: SizeObservingModifierNode) {
        if (node.sizeObserver !== sizeObserver) {
            node.sizeObserver = sizeObserver
            if (node.isAttached) {
                node.invalidateMeasurement()
            }
        }
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "sizeObservingModifier"
        properties["sizeObserver"] = sizeObserver
    }

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is SizeObservingModifierElement && sizeObserver == other.sizeObserver)

    override fun hashCode(): Int = sizeObserver.hashCode()
}

internal class SizeObservingModifierNode(internal var sizeObserver: SizeObserver) :
    Modifier.Node(), LayoutModifierNode {
    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        observeConstraints(constraints)
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }

    override fun IntrinsicMeasureScope.minIntrinsicWidth(
        measurable: IntrinsicMeasurable,
        height: Int,
    ): Int = measurable.minIntrinsicWidth(height)

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(
        measurable: IntrinsicMeasurable,
        height: Int,
    ): Int = measurable.maxIntrinsicWidth(height)

    override fun IntrinsicMeasureScope.minIntrinsicHeight(
        measurable: IntrinsicMeasurable,
        width: Int,
    ): Int = measurable.minIntrinsicHeight(width)

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(
        measurable: IntrinsicMeasurable,
        width: Int,
    ): Int = measurable.maxIntrinsicHeight(width)

    internal fun observeConstraints(constraints: Constraints) {
        if (sizeObserver.isResolved) {
            return
        }
        val inferredSize = constraints.inferredGlideSize()
        if (inferredSize != null) {
            sizeObserver.setSize(inferredSize)
        }
    }
}
