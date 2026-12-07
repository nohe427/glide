package com.bumptech.glide.samples.kmpsvg.svg

import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.engine.CoreResource
import kotlin.math.roundToInt
import okio.BufferedSource
import okio.Path

private const val HALF_DIVISOR = 2f
private const val ALPHA_SHIFT = 24
private const val BYTE_MASK = 0xFF
private const val MAX_ALPHA = 255
private const val RGB_MASK = 0x00FFFFFF

/** Rasterizes [document] into a platform-native [PlatformImage] at [width] x [height] pixels. */
expect fun rasterizeSvgToPlatformImage(
    document: SvgDocument,
    width: Int,
    height: Int,
): PlatformImage

/**
 * Wraps [image] in its platform-appropriate [CoreResource] (`AndroidPlatformImageResource` on
 * Android, `JvmPlatformImageResource` on Desktop JVM).
 */
expect fun wrapPlatformImageResource(image: PlatformImage): CoreResource<PlatformImage>

/** Opens [path] for reading using the platform's local filesystem. */
expect fun readPathToBufferedSource(path: Path): BufferedSource

internal data class SvgViewportTransform(
    val scale: Float,
    val translateX: Float,
    val translateY: Float,
)

internal fun computeViewportTransform(
    document: SvgDocument,
    width: Int,
    height: Int,
): SvgViewportTransform {
    require(width > 0 && height > 0) {
        "Target SVG raster dimensions must be positive, got ${width}x$height"
    }
    val vb = document.viewBox
    val minX = vb?.minX ?: 0f
    val minY = vb?.minY ?: 0f
    val srcW = vb?.width ?: document.intrinsicWidth
    val srcH = vb?.height ?: document.intrinsicHeight
    val scale = minOf(width.toFloat() / srcW, height.toFloat() / srcH)
    val translateX = (width.toFloat() - srcW * scale) / HALF_DIVISOR - minX * scale
    val translateY = (height.toFloat() - srcH * scale) / HALF_DIVISOR - minY * scale
    return SvgViewportTransform(scale = scale, translateX = translateX, translateY = translateY)
}

internal fun combineColorWithOpacity(
    argbColor: Int,
    groupOpacity: Float,
    elementOpacity: Float,
    paintOpacity: Float,
): Int {
    val baseAlpha = (argbColor ushr ALPHA_SHIFT) and BYTE_MASK
    val factor = (groupOpacity * elementOpacity * paintOpacity).coerceIn(0f, 1f)
    val finalAlpha = (baseAlpha * factor).roundToInt().coerceIn(0, MAX_ALPHA)
    return (argbColor and RGB_MASK) or (finalAlpha shl ALPHA_SHIFT)
}

internal fun elementStyleOf(element: SvgElement): SvgStyle =
    when (element) {
        is SvgElement.Rect -> element.style
        is SvgElement.Circle -> element.style
        is SvgElement.Ellipse -> element.style
        is SvgElement.Line -> element.style
        is SvgElement.Polyline -> element.style
        is SvgElement.Path -> element.style
        is SvgElement.Group -> SvgStyle()
    }

internal fun elementTransformOf(element: SvgElement): SvgMatrix =
    when (element) {
        is SvgElement.Rect -> element.transform
        is SvgElement.Circle -> element.transform
        is SvgElement.Ellipse -> element.transform
        is SvgElement.Line -> element.transform
        is SvgElement.Polyline -> element.transform
        is SvgElement.Path -> element.transform
        is SvgElement.Group -> element.transform
    }
