package com.bumptech.glide.samples.kmpsvg.svg

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.AndroidPlatformImageResource
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.engine.CoreResource
import okio.BufferedSource
import okio.FileSystem
import okio.Path
import okio.buffer

private const val ALPHA_SHIFT = 24

actual fun rasterizeSvgToPlatformImage(
    document: SvgDocument,
    width: Int,
    height: Int,
): PlatformImage {
    SvgSizing.validateRenderDimensions(width, height)
    val viewport = computeViewportTransform(document, width, height)
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    canvas.save()
    try {
        canvas.translate(viewport.translateX, viewport.translateY)
        canvas.scale(viewport.scale, viewport.scale)
        drawElements(
            canvas = canvas,
            elements = document.elements,
            groupOpacity = 1f,
            fillPaint = fillPaint,
            strokePaint = strokePaint,
        )
    } finally {
        canvas.restore()
    }
    return AndroidPlatformImage.BitmapImage(bitmap)
}

actual fun wrapPlatformImageResource(image: PlatformImage): CoreResource<PlatformImage> {
    require(image is AndroidPlatformImage) { "Expected AndroidPlatformImage, got ${image::class}" }
    @Suppress("UNCHECKED_CAST")
    return AndroidPlatformImageResource(image) as CoreResource<PlatformImage>
}

actual fun readPathToBufferedSource(path: Path): BufferedSource =
    FileSystem.SYSTEM.source(path).buffer()

private fun drawElements(
    canvas: Canvas,
    elements: List<SvgElement>,
    groupOpacity: Float,
    fillPaint: Paint,
    strokePaint: Paint,
) {
    for (element in elements) {
        if (element is SvgElement.Group) {
            drawGroupElement(canvas, element, groupOpacity, fillPaint, strokePaint)
        } else {
            drawShapeElement(canvas, element, groupOpacity, fillPaint, strokePaint)
        }
    }
}

private fun drawGroupElement(
    canvas: Canvas,
    group: SvgElement.Group,
    groupOpacity: Float,
    fillPaint: Paint,
    strokePaint: Paint,
) {
    val nextOpacity = groupOpacity * group.opacity
    if (!group.visible || nextOpacity <= 0f) {
        return
    }
    canvas.save()
    try {
        if (!group.transform.isIdentity) {
            canvas.concat(group.transform.toAndroidMatrix())
        }
        drawElements(canvas, group.children, nextOpacity, fillPaint, strokePaint)
    } finally {
        canvas.restore()
    }
}

private fun drawShapeElement(
    canvas: Canvas,
    element: SvgElement,
    groupOpacity: Float,
    fillPaint: Paint,
    strokePaint: Paint,
) {
    val style = elementStyleOf(element)
    val transform = elementTransformOf(element)
    if (!style.visible || style.opacity <= 0f) {
        return
    }
    val path = buildAndroidPath(element, style.fillRule) ?: return
    val allowFill = element !is SvgElement.Line
    canvas.save()
    try {
        if (!transform.isIdentity) {
            canvas.concat(transform.toAndroidMatrix())
        }
        if (allowFill && style.fillColor != null) {
            val fillArgb =
                combineColorWithOpacity(
                    argbColor = style.fillColor,
                    groupOpacity = groupOpacity,
                    elementOpacity = style.opacity,
                    paintOpacity = style.fillOpacity,
                )
            if ((fillArgb ushr ALPHA_SHIFT) != 0) {
                fillPaint.color = fillArgb
                canvas.drawPath(path, fillPaint)
            }
        }
        if (style.strokeColor != null && style.strokeWidth > 0f) {
            val strokeArgb =
                combineColorWithOpacity(
                    style.strokeColor,
                    groupOpacity,
                    style.opacity,
                    style.strokeOpacity,
                )
            if ((strokeArgb ushr ALPHA_SHIFT) != 0) {
                configureStrokePaint(strokePaint, style, strokeArgb)
                canvas.drawPath(path, strokePaint)
            }
        }
    } finally {
        canvas.restore()
    }
}

private fun configureStrokePaint(paint: Paint, style: SvgStyle, strokeArgb: Int) {
    paint.color = strokeArgb
    paint.strokeWidth = style.strokeWidth
    paint.strokeMiter = style.strokeMiterLimit
    paint.strokeCap =
        when (style.strokeLineCap) {
            SvgLineCap.BUTT -> Paint.Cap.BUTT
            SvgLineCap.ROUND -> Paint.Cap.ROUND
            SvgLineCap.SQUARE -> Paint.Cap.SQUARE
        }
    paint.strokeJoin =
        when (style.strokeLineJoin) {
            SvgLineJoin.MITER -> Paint.Join.MITER
            SvgLineJoin.ROUND -> Paint.Join.ROUND
            SvgLineJoin.BEVEL -> Paint.Join.BEVEL
        }
}

private fun SvgMatrix.toAndroidMatrix(): Matrix =
    Matrix().apply { setValues(floatArrayOf(a, c, e, b, d, f, 0f, 0f, 1f)) }
