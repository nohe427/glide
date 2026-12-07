package com.bumptech.glide.samples.kmpsvg.svg

import kotlin.math.roundToInt

/**
 * Aspect-preserving SVG viewport sizing helper supporting
 * [com.bumptech.glide.core.request.target.CoreTarget.SIZE_ORIGINAL] (`<= 0`) and explicit
 * `override(width, height)` bounding boxes.
 */
object SvgSizing {
    /**
     * Resolves concrete positive pixel dimensions `(width, height)` for [document] given
     * [requestedWidth] and [requestedHeight], preserving [document]'s intrinsic aspect ratio.
     */
    fun resolveDimensions(
        document: SvgDocument,
        requestedWidth: Int,
        requestedHeight: Int,
    ): Pair<Int, Int> {
        val srcW = document.intrinsicWidth.toDouble()
        val srcH = document.intrinsicHeight.toDouble()
        require(srcW > 0.0 && srcH > 0.0 && srcW.isFinite() && srcH.isFinite()) {
            "Document intrinsic dimensions must be positive and finite: ${srcW}x$srcH"
        }
        return when {
            requestedWidth <= 0 && requestedHeight <= 0 ->
                srcW.roundToInt().coerceAtLeast(1) to srcH.roundToInt().coerceAtLeast(1)
            requestedWidth > 0 && requestedHeight <= 0 -> {
                val scale = requestedWidth.toDouble() / srcW
                requestedWidth to (srcH * scale).roundToInt().coerceAtLeast(1)
            }
            requestedWidth <= 0 && requestedHeight > 0 -> {
                val scale = requestedHeight.toDouble() / srcH
                (srcW * scale).roundToInt().coerceAtLeast(1) to requestedHeight
            }
            else -> resolveBoundedDimensions(srcW, srcH, requestedWidth, requestedHeight)
        }
    }

    private fun resolveBoundedDimensions(
        srcW: Double,
        srcH: Double,
        maxWidth: Int,
        maxHeight: Int,
    ): Pair<Int, Int> {
        val widthScale = maxWidth.toDouble() / srcW
        val heightScale = maxHeight.toDouble() / srcH
        return if (widthScale <= heightScale) {
            val h = (srcH * widthScale).roundToInt().coerceIn(1, maxHeight)
            maxWidth to h
        } else {
            val w = (srcW * heightScale).roundToInt().coerceIn(1, maxWidth)
            w to maxHeight
        }
    }
}
