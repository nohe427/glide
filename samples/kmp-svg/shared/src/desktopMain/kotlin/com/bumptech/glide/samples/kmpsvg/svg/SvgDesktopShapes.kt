package com.bumptech.glide.samples.kmpsvg.svg

import java.awt.Shape
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.geom.Path2D
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D

private const val DIAMETER_MULTIPLIER = 2f

internal fun buildAwtShape(element: SvgElement, fillRule: SvgFillRule): Shape? =
    when (element) {
        is SvgElement.Rect -> buildRectShape(element)
        is SvgElement.Circle -> buildCircleShape(element)
        is SvgElement.Ellipse -> buildEllipseShape(element)
        is SvgElement.Line -> Line2D.Float(element.x1, element.y1, element.x2, element.y2)
        is SvgElement.Polyline -> buildPolyShape(element, fillRule)
        is SvgElement.Path -> buildVectorShape(element.commands, fillRule)
        is SvgElement.Group -> null
    }

private fun buildRectShape(rect: SvgElement.Rect): Shape? {
    if (rect.width <= 0f || rect.height <= 0f) {
        return null
    }
    return if (rect.rx > 0f || rect.ry > 0f) {
        RoundRectangle2D.Float(
            rect.x,
            rect.y,
            rect.width,
            rect.height,
            rect.rx * DIAMETER_MULTIPLIER,
            rect.ry * DIAMETER_MULTIPLIER,
        )
    } else {
        Rectangle2D.Float(rect.x, rect.y, rect.width, rect.height)
    }
}

private fun buildCircleShape(circle: SvgElement.Circle): Shape? {
    if (circle.r <= 0f) {
        return null
    }
    val diameter = circle.r * DIAMETER_MULTIPLIER
    return Ellipse2D.Float(circle.cx - circle.r, circle.cy - circle.r, diameter, diameter)
}

private fun buildEllipseShape(ellipse: SvgElement.Ellipse): Shape? =
    if (ellipse.rx <= 0f || ellipse.ry <= 0f) {
        null
    } else {
        Ellipse2D.Float(
            ellipse.cx - ellipse.rx,
            ellipse.cy - ellipse.ry,
            ellipse.rx * DIAMETER_MULTIPLIER,
            ellipse.ry * DIAMETER_MULTIPLIER,
        )
    }

private fun buildPolyShape(poly: SvgElement.Polyline, fillRule: SvgFillRule): Shape? {
    if (poly.points.size < 2) {
        return null
    }
    return Path2D.Float(toAwtWindingRule(fillRule)).apply {
        moveTo(poly.points[0], poly.points[1])
        var i = 2
        while (i + 1 < poly.points.size) {
            lineTo(poly.points[i], poly.points[i + 1])
            i += 2
        }
        if (poly.closed) {
            closePath()
        }
    }
}

private fun buildVectorShape(commands: List<SvgPathCommand>, fillRule: SvgFillRule): Shape? {
    if (commands.isEmpty()) {
        return null
    }
    val path = Path2D.Float(toAwtWindingRule(fillRule))
    for (cmd in commands) {
        when (cmd) {
            is SvgPathCommand.MoveTo -> path.moveTo(cmd.x, cmd.y)
            is SvgPathCommand.LineTo -> path.lineTo(cmd.x, cmd.y)
            is SvgPathCommand.CubicTo -> path.curveTo(cmd.x1, cmd.y1, cmd.x2, cmd.y2, cmd.x, cmd.y)
            is SvgPathCommand.QuadTo -> path.quadTo(cmd.x1, cmd.y1, cmd.x, cmd.y)
            SvgPathCommand.Close -> path.closePath()
        }
    }
    return path
}

private fun toAwtWindingRule(fillRule: SvgFillRule): Int =
    when (fillRule) {
        SvgFillRule.NON_ZERO -> Path2D.WIND_NON_ZERO
        SvgFillRule.EVEN_ODD -> Path2D.WIND_EVEN_ODD
    }
