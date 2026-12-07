package com.bumptech.glide.samples.kmpsvg.svg

import android.graphics.Path as AndroidPath
import android.graphics.RectF

internal fun buildAndroidPath(element: SvgElement, fillRule: SvgFillRule): AndroidPath? {
    val path =
        when (element) {
            is SvgElement.Rect -> buildRectPath(element)
            is SvgElement.Circle -> buildCirclePath(element)
            is SvgElement.Ellipse -> buildEllipsePath(element)
            is SvgElement.Line -> buildLinePath(element)
            is SvgElement.Polyline -> buildPolyPath(element)
            is SvgElement.Path -> buildVectorPath(element.commands)
            is SvgElement.Group -> null
        }
    path?.fillType =
        when (fillRule) {
            SvgFillRule.NON_ZERO -> AndroidPath.FillType.WINDING
            SvgFillRule.EVEN_ODD -> AndroidPath.FillType.EVEN_ODD
        }
    return path
}

private fun buildRectPath(rect: SvgElement.Rect): AndroidPath? {
    if (rect.width <= 0f || rect.height <= 0f) {
        return null
    }
    val bounds = RectF(rect.x, rect.y, rect.x + rect.width, rect.y + rect.height)
    return AndroidPath().apply {
        if (rect.rx > 0f || rect.ry > 0f) {
            addRoundRect(bounds, rect.rx, rect.ry, AndroidPath.Direction.CW)
        } else {
            addRect(bounds, AndroidPath.Direction.CW)
        }
    }
}

private fun buildCirclePath(circle: SvgElement.Circle): AndroidPath? =
    if (circle.r <= 0f) {
        null
    } else {
        AndroidPath().apply { addCircle(circle.cx, circle.cy, circle.r, AndroidPath.Direction.CW) }
    }

private fun buildEllipsePath(ellipse: SvgElement.Ellipse): AndroidPath? =
    if (ellipse.rx <= 0f || ellipse.ry <= 0f) {
        null
    } else {
        AndroidPath().apply {
            val rect =
                RectF(
                    ellipse.cx - ellipse.rx,
                    ellipse.cy - ellipse.ry,
                    ellipse.cx + ellipse.rx,
                    ellipse.cy + ellipse.ry,
                )
            addOval(rect, AndroidPath.Direction.CW)
        }
    }

private fun buildLinePath(line: SvgElement.Line): AndroidPath =
    AndroidPath().apply {
        moveTo(line.x1, line.y1)
        lineTo(line.x2, line.y2)
    }

private fun buildPolyPath(poly: SvgElement.Polyline): AndroidPath? {
    if (poly.points.size < 2) {
        return null
    }
    return AndroidPath().apply {
        moveTo(poly.points[0], poly.points[1])
        var i = 2
        while (i + 1 < poly.points.size) {
            lineTo(poly.points[i], poly.points[i + 1])
            i += 2
        }
        if (poly.closed) {
            close()
        }
    }
}

private fun buildVectorPath(commands: List<SvgPathCommand>): AndroidPath? {
    if (commands.isEmpty()) {
        return null
    }
    val path = AndroidPath()
    for (cmd in commands) {
        when (cmd) {
            is SvgPathCommand.MoveTo -> path.moveTo(cmd.x, cmd.y)
            is SvgPathCommand.LineTo -> path.lineTo(cmd.x, cmd.y)
            is SvgPathCommand.CubicTo -> path.cubicTo(cmd.x1, cmd.y1, cmd.x2, cmd.y2, cmd.x, cmd.y)
            is SvgPathCommand.QuadTo -> path.quadTo(cmd.x1, cmd.y1, cmd.x, cmd.y)
            SvgPathCommand.Close -> path.close()
        }
    }
    return path
}
