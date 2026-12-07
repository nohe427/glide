package com.bumptech.glide.samples.kmpsvg.svg

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

private const val TWO_PI = 2.0 * PI
private const val HALF_PI = PI / 2.0
private const val DEGREES_TO_RAD = PI / 180.0
private const val CUBIC_ARC_ALPHA_NUM = 4.0
private const val CUBIC_ARC_ALPHA_DEN = 3.0
private const val CUBIC_ARC_ANGLE_DIV = 4.0
private const val HALF_FACTOR = 0.5

/** Converts an SVG elliptical arc command into normalized cubic/line segments in [out]. */
@Suppress("LongParameterList")
internal fun appendEllipticalArcSegments(
    x0: Float,
    y0: Float,
    rxRaw: Float,
    ryRaw: Float,
    xAxisRotationDeg: Float,
    largeArc: Boolean,
    sweep: Boolean,
    x: Float,
    y: Float,
    out: MutableList<SvgPathCommand>,
) {
    if (x0 == x && y0 == y) {
        return
    }
    if (rxRaw == 0f || ryRaw == 0f) {
        out.add(SvgPathCommand.LineTo(x, y))
        return
    }
    val params =
        computeArcCenterParams(
            x0 = x0.toDouble(),
            y0 = y0.toDouble(),
            rxInit = abs(rxRaw.toDouble()),
            ryInit = abs(ryRaw.toDouble()),
            phi = xAxisRotationDeg.toDouble() * DEGREES_TO_RAD,
            largeArc = largeArc,
            sweep = sweep,
            x = x.toDouble(),
            y = y.toDouble(),
        )
    emitArcCubicSegments(params, x, y, out)
}

private class ArcCenterParams(
    val cx: Double,
    val cy: Double,
    val rx: Double,
    val ry: Double,
    val cosPhi: Double,
    val sinPhi: Double,
    val theta1: Double,
    val dTheta: Double,
)

@Suppress("LongParameterList")
private fun computeArcCenterParams(
    x0: Double,
    y0: Double,
    rxInit: Double,
    ryInit: Double,
    phi: Double,
    largeArc: Boolean,
    sweep: Boolean,
    x: Double,
    y: Double,
): ArcCenterParams {
    val cosPhi = cos(phi)
    val sinPhi = sin(phi)
    val dx2 = (x0 - x) * HALF_FACTOR
    val dy2 = (y0 - y) * HALF_FACTOR
    val x1p = cosPhi * dx2 + sinPhi * dy2
    val y1p = -sinPhi * dx2 + cosPhi * dy2

    var rx = rxInit
    var ry = ryInit
    val lambda = (x1p * x1p) / (rx * rx) + (y1p * y1p) / (ry * ry)
    if (lambda > 1.0) {
        val scale = sqrt(lambda)
        rx *= scale
        ry *= scale
    }

    val rxSq = rx * rx
    val rySq = ry * ry
    val x1pSq = x1p * x1p
    val y1pSq = y1p * y1p
    val numerator = max(0.0, rxSq * rySq - rxSq * y1pSq - rySq * x1pSq)
    val denominator = rxSq * y1pSq + rySq * x1pSq
    val sign = if (largeArc == sweep) -1.0 else 1.0
    val coef = if (denominator == 0.0) 0.0 else sign * sqrt(numerator / denominator)
    val cxp = coef * (rx * y1p / ry)
    val cyp = coef * -(ry * x1p / rx)
    val cx = cosPhi * cxp - sinPhi * cyp + (x0 + x) * HALF_FACTOR
    val cy = sinPhi * cxp + cosPhi * cyp + (y0 + y) * HALF_FACTOR

    val ux = (x1p - cxp) / rx
    val uy = (y1p - cyp) / ry
    val vx = (-x1p - cxp) / rx
    val vy = (-y1p - cyp) / ry
    val theta1 = vectorAngle(1.0, 0.0, ux, uy)
    var dTheta = vectorAngle(ux, uy, vx, vy)
    if (!sweep && dTheta > 0.0) {
        dTheta -= TWO_PI
    } else if (sweep && dTheta < 0.0) {
        dTheta += TWO_PI
    }
    return ArcCenterParams(cx, cy, rx, ry, cosPhi, sinPhi, theta1, dTheta)
}

private fun emitArcCubicSegments(
    params: ArcCenterParams,
    endX: Float,
    endY: Float,
    out: MutableList<SvgPathCommand>,
) {
    val segmentCount = ceil(abs(params.dTheta) / HALF_PI).toInt().coerceAtLeast(1)
    val delta = params.dTheta / segmentCount
    val alpha = (CUBIC_ARC_ALPHA_NUM / CUBIC_ARC_ALPHA_DEN) * tan(delta / CUBIC_ARC_ANGLE_DIV)
    for (i in 0 until segmentCount) {
        val t1 = params.theta1 + i * delta
        val t2 = t1 + delta
        val cosT1 = cos(t1)
        val sinT1 = sin(t1)
        val cosT2 = cos(t2)
        val sinT2 = sin(t2)
        val p1x = cosT1 - alpha * sinT1
        val p1y = sinT1 + alpha * cosT1
        val p2x = cosT2 + alpha * sinT2
        val p2y = sinT2 - alpha * cosT2
        val finalX = if (i == segmentCount - 1) endX else mapArcX(params, cosT2, sinT2)
        val finalY = if (i == segmentCount - 1) endY else mapArcY(params, cosT2, sinT2)
        out.add(
            SvgPathCommand.CubicTo(
                x1 = mapArcX(params, p1x, p1y),
                y1 = mapArcY(params, p1x, p1y),
                x2 = mapArcX(params, p2x, p2y),
                y2 = mapArcY(params, p2x, p2y),
                x = finalX,
                y = finalY,
            )
        )
    }
}

private fun vectorAngle(ux: Double, uy: Double, vx: Double, vy: Double): Double {
    val dot = ux * vx + uy * vy
    val len = sqrt((ux * ux + uy * uy) * (vx * vx + vy * vy))
    if (len == 0.0) {
        return 0.0
    }
    val cosVal = (dot / len).coerceIn(-1.0, 1.0)
    val sign = if (ux * vy - uy * vx < 0.0) -1.0 else 1.0
    return sign * acos(cosVal)
}

private fun mapArcX(p: ArcCenterParams, px: Double, py: Double): Float =
    (p.cx + p.cosPhi * p.rx * px - p.sinPhi * p.ry * py).toFloat()

private fun mapArcY(p: ArcCenterParams, px: Double, py: Double): Float =
    (p.cy + p.sinPhi * p.rx * px + p.cosPhi * p.ry * py).toFloat()
