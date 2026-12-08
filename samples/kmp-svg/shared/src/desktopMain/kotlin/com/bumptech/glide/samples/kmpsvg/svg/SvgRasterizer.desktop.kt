package com.bumptech.glide.samples.kmpsvg.svg

import com.bumptech.glide.core.JvmPlatformImage
import com.bumptech.glide.core.JvmPlatformImageResource
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.engine.CoreResource
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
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
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    val g2d = image.createGraphics()
    try {
        g2d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g2d.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        g2d.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        g2d.translate(viewport.translateX.toDouble(), viewport.translateY.toDouble())
        g2d.scale(viewport.scale.toDouble(), viewport.scale.toDouble())
        drawElements(g2d, document.elements, groupOpacity = 1f)
    } finally {
        g2d.dispose()
    }
    return JvmPlatformImage(image)
}

actual fun wrapPlatformImageResource(image: PlatformImage): CoreResource<PlatformImage> {
    require(image is JvmPlatformImage) { "Expected JvmPlatformImage, got ${image::class}" }
    @Suppress("UNCHECKED_CAST")
    return JvmPlatformImageResource(image) as CoreResource<PlatformImage>
}

actual fun readPathToBufferedSource(path: Path): BufferedSource =
    FileSystem.SYSTEM.source(path).buffer()

private fun drawElements(g2d: Graphics2D, elements: List<SvgElement>, groupOpacity: Float) {
    for (element in elements) {
        if (element is SvgElement.Group) {
            drawGroupElement(g2d, element, groupOpacity)
        } else {
            drawShapeElement(g2d, element, groupOpacity)
        }
    }
}

private fun drawGroupElement(g2d: Graphics2D, group: SvgElement.Group, groupOpacity: Float) {
    val nextOpacity = groupOpacity * group.opacity
    if (!group.visible || nextOpacity <= 0f) {
        return
    }
    val saved = g2d.transform
    try {
        if (!group.transform.isIdentity) {
            g2d.transform(group.transform.toAffineTransform())
        }
        drawElements(g2d, group.children, nextOpacity)
    } finally {
        g2d.transform = saved
    }
}

private fun drawShapeElement(g2d: Graphics2D, element: SvgElement, groupOpacity: Float) {
    val style = elementStyleOf(element)
    val transform = elementTransformOf(element)
    if (!style.visible || style.opacity <= 0f) {
        return
    }
    val shape = buildAwtShape(element, style.fillRule) ?: return
    val allowFill = element !is SvgElement.Line
    val saved = g2d.transform
    try {
        if (!transform.isIdentity) {
            g2d.transform(transform.toAffineTransform())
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
                g2d.color = Color(fillArgb, true)
                g2d.fill(shape)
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
                g2d.color = Color(strokeArgb, true)
                g2d.stroke = buildBasicStroke(style)
                g2d.draw(shape)
            }
        }
    } finally {
        g2d.transform = saved
    }
}

private fun buildBasicStroke(style: SvgStyle): BasicStroke {
    val cap =
        when (style.strokeLineCap) {
            SvgLineCap.BUTT -> BasicStroke.CAP_BUTT
            SvgLineCap.ROUND -> BasicStroke.CAP_ROUND
            SvgLineCap.SQUARE -> BasicStroke.CAP_SQUARE
        }
    val join =
        when (style.strokeLineJoin) {
            SvgLineJoin.MITER -> BasicStroke.JOIN_MITER
            SvgLineJoin.ROUND -> BasicStroke.JOIN_ROUND
            SvgLineJoin.BEVEL -> BasicStroke.JOIN_BEVEL
        }
    return BasicStroke(style.strokeWidth, cap, join, maxOf(1f, style.strokeMiterLimit))
}

private fun SvgMatrix.toAffineTransform(): AffineTransform =
    AffineTransform(
        a.toDouble(),
        b.toDouble(),
        c.toDouble(),
        d.toDouble(),
        e.toDouble(),
        f.toDouble(),
    )
