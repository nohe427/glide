package com.bumptech.glide.samples.kmpsvg.svg

import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val DIMENSION_PACK_SHIFT = 32
private const val DIMENSION_PACK_MASK = 0xFFFFFFFFL

/**
 * Aspect-preserving SVG viewport sizing helper supporting
 * [com.bumptech.glide.core.request.target.CoreTarget.SIZE_ORIGINAL] (`<= 0`) and explicit
 * `override(width, height)` bounding boxes, bounded to safe raster dimensions.
 */
object SvgSizing {
    /** Maximum width or height in pixels permitted for SVG rasterization. */
    const val MAX_RENDER_EDGE_PX: Int = 4096

    /** Maximum total ARGB pixel count (`16,777,216` px = 64 MiB ARGB_8888) for rasterization. */
    const val MAX_RENDER_PIXELS: Long = 16_777_216L

    /**
     * Resolves concrete positive pixel dimensions `(width, height)` for [document] given
     * [requestedWidth] and [requestedHeight], preserving [document]'s intrinsic aspect ratio and
     * downscaling oversized dimensions within [MAX_RENDER_EDGE_PX] and [MAX_RENDER_PIXELS].
     */
    fun resolveDimensions(
        document: SvgDocument,
        requestedWidth: Int,
        requestedHeight: Int,
    ): Pair<Int, Int> {
        val srcW = document.intrinsicWidth.toDouble()
        val srcH = document.intrinsicHeight.toDouble()
        require(isPositiveFinite(srcW) && isPositiveFinite(srcH)) {
            "Document intrinsic dimensions must be positive and finite: ${srcW}x$srcH"
        }
        return when {
            requestedWidth <= 0 && requestedHeight <= 0 -> fitDimensionsToBudget(srcW, srcH)
            requestedWidth > 0 && requestedHeight <= 0 -> {
                val scale = requestedWidth.toDouble() / srcW
                fitDimensionsToBudget(requestedWidth.toDouble(), srcH * scale)
            }
            requestedWidth <= 0 && requestedHeight > 0 -> {
                val scale = requestedHeight.toDouble() / srcH
                fitDimensionsToBudget(srcW * scale, requestedHeight.toDouble())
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
            val targetH = (srcH * widthScale).coerceAtMost(maxHeight.toDouble())
            fitDimensionsToBudget(maxWidth.toDouble(), targetH)
        } else {
            val targetW = (srcW * heightScale).coerceAtMost(maxWidth.toDouble())
            fitDimensionsToBudget(targetW, maxHeight.toDouble())
        }
    }

    internal fun defaultRenderWidth(intrinsicWidth: Float, intrinsicHeight: Float): Int =
        unpackWidth(defaultRenderSizePacked(intrinsicWidth, intrinsicHeight))

    internal fun defaultRenderHeight(intrinsicWidth: Float, intrinsicHeight: Float): Int =
        unpackHeight(defaultRenderSizePacked(intrinsicWidth, intrinsicHeight))

    internal fun validateRenderDimensions(width: Int, height: Int) {
        require(width > 0 && height > 0) {
            "SVG render dimensions must be positive, got ${width}x$height"
        }
        require(width <= MAX_RENDER_EDGE_PX && height <= MAX_RENDER_EDGE_PX) {
            "SVG render dimensions ${width}x$height exceed max edge $MAX_RENDER_EDGE_PX"
        }
        val pixelCount = width.toLong() * height.toLong()
        require(pixelCount <= MAX_RENDER_PIXELS) {
            "SVG render pixel count $pixelCount exceeds pixel budget $MAX_RENDER_PIXELS"
        }
    }
}

private fun fitDimensionsToBudget(targetWidth: Double, targetHeight: Double): Pair<Int, Int> {
    val packed = fitPackedDimensionsToBudget(targetWidth, targetHeight)
    return unpackWidth(packed) to unpackHeight(packed)
}

private fun defaultRenderSizePacked(intrinsicWidth: Float, intrinsicHeight: Float): Long {
    val srcW = intrinsicWidth.toDouble()
    val srcH = intrinsicHeight.toDouble()
    return if (isPositiveFinite(srcW) && isPositiveFinite(srcH)) {
        fitPackedDimensionsToBudget(srcW, srcH)
    } else {
        packDimensions(1, 1)
    }
}

private fun isPositiveFinite(value: Double): Boolean = value > 0.0 && value.isFinite()

private fun fitPackedDimensionsToBudget(targetWidth: Double, targetHeight: Double): Long {
    require(isPositiveFinite(targetWidth) && isPositiveFinite(targetHeight)) {
        "SVG target dimensions must be positive and finite: ${targetWidth}x$targetHeight"
    }
    val maxEdge = SvgSizing.MAX_RENDER_EDGE_PX.toDouble()
    if (targetWidth <= maxEdge && targetHeight <= maxEdge) {
        val roundedW = targetWidth.roundToInt().coerceAtLeast(1)
        val roundedH = targetHeight.roundToInt().coerceAtLeast(1)
        if (
            roundedW <= SvgSizing.MAX_RENDER_EDGE_PX &&
                roundedH <= SvgSizing.MAX_RENDER_EDGE_PX &&
                roundedW.toLong() * roundedH.toLong() <= SvgSizing.MAX_RENDER_PIXELS
        ) {
            return packDimensions(roundedW, roundedH)
        }
    }
    val maxSide = maxOf(targetWidth, targetHeight)
    val edgeScale = if (maxSide > maxEdge) maxEdge / maxSide else 1.0
    var scaledW = targetWidth * edgeScale
    var scaledH = targetHeight * edgeScale
    val pixelCount = scaledW * scaledH
    if (pixelCount > SvgSizing.MAX_RENDER_PIXELS.toDouble()) {
        val areaScale = sqrt(SvgSizing.MAX_RENDER_PIXELS.toDouble() / pixelCount)
        scaledW *= areaScale
        scaledH *= areaScale
    }
    var width = scaledW.roundToInt().coerceIn(1, SvgSizing.MAX_RENDER_EDGE_PX)
    var height = scaledH.roundToInt().coerceIn(1, SvgSizing.MAX_RENDER_EDGE_PX)
    if (width.toLong() * height.toLong() > SvgSizing.MAX_RENDER_PIXELS) {
        if (width >= height) {
            width = (SvgSizing.MAX_RENDER_PIXELS / height.toLong()).toInt().coerceAtLeast(1)
        } else {
            height = (SvgSizing.MAX_RENDER_PIXELS / width.toLong()).toInt().coerceAtLeast(1)
        }
    }
    return packDimensions(width, height)
}

private fun packDimensions(width: Int, height: Int): Long =
    (width.toLong() shl DIMENSION_PACK_SHIFT) or (height.toLong() and DIMENSION_PACK_MASK)

private fun unpackWidth(packed: Long): Int = (packed ushr DIMENSION_PACK_SHIFT).toInt()

private fun unpackHeight(packed: Long): Int = (packed and DIMENSION_PACK_MASK).toInt()
