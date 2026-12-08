@file:OptIn(InternalGlideApi::class)
@file:Suppress("WildcardImport")

package com.bumptech.glide.integration.compose

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.*
import androidx.compose.ui.node.*
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.integration.ktx.InternalGlideApi
import com.bumptech.glide.integration.ktx.Size
import com.bumptech.glide.integration.ktx.isValidGlideDimension
import com.bumptech.glide.request.target.Target
import kotlinx.coroutines.CompletableDeferred

internal class SizeObserver {
    private val size = CompletableDeferred<Size>()

    val isResolved: Boolean
        get() = size.isCompleted

    fun setSize(size: Size) {
        this.size.complete(size)
    }

    suspend fun getSize(): Size {
        return size.await()
    }
}

internal fun RequestBuilder<out Any?>.overrideSize(): Size? =
    if (isOverrideSizeSet()) {
        Size(overrideWidth, overrideHeight)
    } else {
        null
    }

internal fun RequestBuilder<out Any?>.isOverrideSizeSet(): Boolean =
    overrideWidth.isValidGlideDimension() && overrideHeight.isValidGlideDimension()

internal fun Constraints.inferredGlideSize(): Size? {
    val width = if (hasBoundedWidth) maxWidth else Target.SIZE_ORIGINAL
    val height = if (hasBoundedHeight) maxHeight else Target.SIZE_ORIGINAL
    if (!width.isValidGlideDimension() || !height.isValidGlideDimension()) {
        return null
    }
    return Size(width, height)
}

internal fun Modifier.sizeObservingModifier(sizeObserver: SizeObserver): Modifier =
    this.then(SizeObservingModifierElement(sizeObserver))

internal class SizeObservingModifierElement(internal val sizeObserver: SizeObserver) :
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
        if (!sizeObserver.isResolved) {
            val inferredSize = constraints.inferredGlideSize()
            if (inferredSize != null) {
                sizeObserver.setSize(inferredSize)
            }
        }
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
}
