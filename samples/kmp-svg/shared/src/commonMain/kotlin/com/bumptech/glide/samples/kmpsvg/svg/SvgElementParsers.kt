package com.bumptech.glide.samples.kmpsvg.svg

private const val HALF_DIVISOR = 2f

internal fun buildSvgShapeElement(
    localName: String,
    attributes: Map<String, String>,
    style: SvgStyle,
    transform: SvgMatrix,
    lengthBasis: SvgLengthBasis,
): SvgElement? =
    when (localName) {
        "rect" -> buildRectElement(attributes, style, transform, lengthBasis)
        "circle" -> buildCircleElement(attributes, style, transform, lengthBasis)
        "ellipse" -> buildEllipseElement(attributes, style, transform, lengthBasis)
        "line" -> buildLineElement(attributes, style, transform, lengthBasis)
        "polyline" -> buildPolyElement(attributes, closed = false, style, transform)
        "polygon" -> buildPolyElement(attributes, closed = true, style, transform)
        "path" -> buildPathElement(attributes, style, transform)
        else -> null
    }

private fun buildRectElement(
    attrs: Map<String, String>,
    style: SvgStyle,
    transform: SvgMatrix,
    lengthBasis: SvgLengthBasis,
): SvgElement.Rect {
    val x = optionalLength(attrs["x"], "rect.x", 0f, lengthBasis.width)
    val y = optionalLength(attrs["y"], "rect.y", 0f, lengthBasis.height)
    val width = nonNegativeLength(attrs["width"], "rect.width", lengthBasis.width)
    val height = nonNegativeLength(attrs["height"], "rect.height", lengthBasis.height)
    val rawRx = attrs["rx"]?.let { nonNegativeLength(it, "rect.rx", lengthBasis.width) }
    val rawRy = attrs["ry"]?.let { nonNegativeLength(it, "rect.ry", lengthBasis.height) }
    val rx = minOf(rawRx ?: rawRy ?: 0f, width / HALF_DIVISOR)
    val ry = minOf(rawRy ?: rawRx ?: 0f, height / HALF_DIVISOR)
    return SvgElement.Rect(x, y, width, height, rx, ry, style, transform)
}

private fun buildCircleElement(
    attrs: Map<String, String>,
    style: SvgStyle,
    transform: SvgMatrix,
    lengthBasis: SvgLengthBasis,
): SvgElement.Circle {
    val cx = optionalLength(attrs["cx"], "circle.cx", 0f, lengthBasis.width)
    val cy = optionalLength(attrs["cy"], "circle.cy", 0f, lengthBasis.height)
    val r = nonNegativeLength(attrs["r"], "circle.r", lengthBasis.diagonal)
    return SvgElement.Circle(cx, cy, r, style, transform)
}

private fun buildEllipseElement(
    attrs: Map<String, String>,
    style: SvgStyle,
    transform: SvgMatrix,
    lengthBasis: SvgLengthBasis,
): SvgElement.Ellipse {
    val cx = optionalLength(attrs["cx"], "ellipse.cx", 0f, lengthBasis.width)
    val cy = optionalLength(attrs["cy"], "ellipse.cy", 0f, lengthBasis.height)
    val rx = nonNegativeLength(attrs["rx"], "ellipse.rx", lengthBasis.width)
    val ry = nonNegativeLength(attrs["ry"], "ellipse.ry", lengthBasis.height)
    return SvgElement.Ellipse(cx, cy, rx, ry, style, transform)
}

private fun buildLineElement(
    attrs: Map<String, String>,
    style: SvgStyle,
    transform: SvgMatrix,
    lengthBasis: SvgLengthBasis,
): SvgElement.Line {
    val x1 = optionalLength(attrs["x1"], "line.x1", 0f, lengthBasis.width)
    val y1 = optionalLength(attrs["y1"], "line.y1", 0f, lengthBasis.height)
    val x2 = optionalLength(attrs["x2"], "line.x2", 0f, lengthBasis.width)
    val y2 = optionalLength(attrs["y2"], "line.y2", 0f, lengthBasis.height)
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

private fun optionalLength(
    raw: String?,
    fieldName: String,
    default: Float,
    percentBase: Float,
): Float =
    if (raw == null) {
        default
    } else {
        parseSvgLength(raw, fieldName, allowPercent = true, percentBase = percentBase)
    }

private fun nonNegativeLength(raw: String?, fieldName: String, percentBase: Float): Float {
    val value =
        if (raw == null) {
            0f
        } else {
            parseSvgLength(raw, fieldName, allowPercent = true, percentBase = percentBase)
        }
    if (value < 0f) {
        throw SvgParseException("Negative dimension $value for $fieldName")
    }
    return value
}
