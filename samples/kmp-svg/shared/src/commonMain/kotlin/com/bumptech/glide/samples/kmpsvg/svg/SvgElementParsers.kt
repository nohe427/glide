package com.bumptech.glide.samples.kmpsvg.svg

private const val HALF_DIVISOR = 2f

internal fun buildSvgShapeElement(
    localName: String,
    attributes: Map<String, String>,
    style: SvgStyle,
    transform: SvgMatrix,
): SvgElement? =
    when (localName) {
        "rect" -> buildRectElement(attributes, style, transform)
        "circle" -> buildCircleElement(attributes, style, transform)
        "ellipse" -> buildEllipseElement(attributes, style, transform)
        "line" -> buildLineElement(attributes, style, transform)
        "polyline" -> buildPolyElement(attributes, closed = false, style, transform)
        "polygon" -> buildPolyElement(attributes, closed = true, style, transform)
        "path" -> buildPathElement(attributes, style, transform)
        else -> null
    }

private fun buildRectElement(
    attrs: Map<String, String>,
    style: SvgStyle,
    transform: SvgMatrix,
): SvgElement.Rect {
    val x = optionalLength(attrs["x"], "rect.x", 0f)
    val y = optionalLength(attrs["y"], "rect.y", 0f)
    val width = nonNegativeLength(attrs["width"], "rect.width")
    val height = nonNegativeLength(attrs["height"], "rect.height")
    val rawRx = attrs["rx"]?.let { nonNegativeLength(it, "rect.rx") }
    val rawRy = attrs["ry"]?.let { nonNegativeLength(it, "rect.ry") }
    val rx = minOf(rawRx ?: rawRy ?: 0f, width / HALF_DIVISOR)
    val ry = minOf(rawRy ?: rawRx ?: 0f, height / HALF_DIVISOR)
    return SvgElement.Rect(x, y, width, height, rx, ry, style, transform)
}

private fun buildCircleElement(
    attrs: Map<String, String>,
    style: SvgStyle,
    transform: SvgMatrix,
): SvgElement.Circle {
    val cx = optionalLength(attrs["cx"], "circle.cx", 0f)
    val cy = optionalLength(attrs["cy"], "circle.cy", 0f)
    val r = nonNegativeLength(attrs["r"], "circle.r")
    return SvgElement.Circle(cx, cy, r, style, transform)
}

private fun buildEllipseElement(
    attrs: Map<String, String>,
    style: SvgStyle,
    transform: SvgMatrix,
): SvgElement.Ellipse {
    val cx = optionalLength(attrs["cx"], "ellipse.cx", 0f)
    val cy = optionalLength(attrs["cy"], "ellipse.cy", 0f)
    val rx = nonNegativeLength(attrs["rx"], "ellipse.rx")
    val ry = nonNegativeLength(attrs["ry"], "ellipse.ry")
    return SvgElement.Ellipse(cx, cy, rx, ry, style, transform)
}

private fun buildLineElement(
    attrs: Map<String, String>,
    style: SvgStyle,
    transform: SvgMatrix,
): SvgElement.Line {
    val x1 = optionalLength(attrs["x1"], "line.x1", 0f)
    val y1 = optionalLength(attrs["y1"], "line.y1", 0f)
    val x2 = optionalLength(attrs["x2"], "line.x2", 0f)
    val y2 = optionalLength(attrs["y2"], "line.y2", 0f)
    return SvgElement.Line(x1, y1, x2, y2, style, transform)
}

private fun buildPolyElement(
    attrs: Map<String, String>,
    closed: Boolean,
    style: SvgStyle,
    transform: SvgMatrix,
): SvgElement.Polyline {
    val tag = if (closed) "polygon" else "polyline"
    val rawPoints = attrs["points"]
    val points =
        if (rawPoints.isNullOrBlank()) {
            emptyList()
        } else {
            parseSvgNumberList(rawPoints, "$tag.points")
        }
    if (points.size % 2 != 0) {
        throw SvgParseException("<$tag> points attribute must have even coordinate count")
    }
    return SvgElement.Polyline(points, closed, style, transform)
}

private fun buildPathElement(
    attrs: Map<String, String>,
    style: SvgStyle,
    transform: SvgMatrix,
): SvgElement.Path {
    val rawD = attrs["d"]
    val commands =
        if (rawD.isNullOrBlank()) {
            emptyList()
        } else {
            parseSvgPathData(rawD)
        }
    return SvgElement.Path(commands, style, transform)
}

private fun optionalLength(raw: String?, fieldName: String, default: Float): Float =
    if (raw == null) default else parseSvgLength(raw, fieldName)

private fun nonNegativeLength(raw: String?, fieldName: String): Float {
    val value = if (raw == null) 0f else parseSvgLength(raw, fieldName)
    if (value < 0f) {
        throw SvgParseException("Negative dimension $value for $fieldName")
    }
    return value
}
