package com.bumptech.glide.samples.kmpsvg.svg

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

private const val DEFAULT_COLOR_BLACK = 0xFF000000.toInt()
private const val DEFAULT_MITER_LIMIT = 4f
private const val DEGREES_TO_RADIANS = PI / 180.0

/** Exception thrown when an SVG document, attribute, style, or path payload is invalid. */
class SvgParseException(message: String, cause: Throwable? = null) :
    RuntimeException(message, cause)

/** Parsed SVG `viewBox` coordinate space `(minX, minY, width, height)`. */
data class SvgViewBox(val minX: Float, val minY: Float, val width: Float, val height: Float)

/** SVG `fill-rule` winding algorithm. */
enum class SvgFillRule {
    NON_ZERO,
    EVEN_ODD,
}

/** SVG `stroke-linecap` style. */
enum class SvgLineCap {
    BUTT,
    ROUND,
    SQUARE,
}

/** SVG `stroke-linejoin` style. */
enum class SvgLineJoin {
    MITER,
    ROUND,
    BEVEL,
}

/**
 * Pure-KMP 2D affine matrix matching the SVG `matrix(a, b, c, d, e, f)` column-major convention:
 * `x' = a * x + c * y + e`, `y' = b * x + d * y + f`.
 */
data class SvgMatrix(
    val a: Float = 1f,
    val b: Float = 0f,
    val c: Float = 0f,
    val d: Float = 1f,
    val e: Float = 0f,
    val f: Float = 0f,
) {
    /** Returns `true` when this matrix is the identity transform. */
    val isIdentity: Boolean
        get() = a == 1f && b == 0f && c == 0f && d == 1f && e == 0f && f == 0f

    /** Concatenates `this * other` in SVG left-to-right transform order. */
    operator fun times(other: SvgMatrix): SvgMatrix =
        SvgMatrix(
            a = a * other.a + c * other.b,
            b = b * other.a + d * other.b,
            c = a * other.c + c * other.d,
            d = b * other.c + d * other.d,
            e = a * other.e + c * other.f + e,
            f = b * other.e + d * other.f + f,
        )

    companion object {
        val IDENTITY: SvgMatrix = SvgMatrix()

        fun translation(tx: Float, ty: Float): SvgMatrix = SvgMatrix(e = tx, f = ty)

        fun scaling(sx: Float, sy: Float): SvgMatrix = SvgMatrix(a = sx, d = sy)

        fun rotation(angleDegrees: Float): SvgMatrix {
            val rad = angleDegrees.toDouble() * DEGREES_TO_RADIANS
            val cosVal = cos(rad).toFloat()
            val sinVal = sin(rad).toFloat()
            return SvgMatrix(a = cosVal, b = sinVal, c = -sinVal, d = cosVal)
        }

        fun skewX(angleDegrees: Float): SvgMatrix {
            val tanVal = tan(angleDegrees.toDouble() * DEGREES_TO_RADIANS).toFloat()
            return SvgMatrix(c = tanVal)
        }

        fun skewY(angleDegrees: Float): SvgMatrix {
            val tanVal = tan(angleDegrees.toDouble() * DEGREES_TO_RADIANS).toFloat()
            return SvgMatrix(b = tanVal)
        }
    }
}

/** Resolved presentation styles for a drawable SVG element. */
data class SvgStyle(
    val opacity: Float = 1f,
    val fillColor: Int? = DEFAULT_COLOR_BLACK,
    val fillOpacity: Float = 1f,
    val fillRule: SvgFillRule = SvgFillRule.NON_ZERO,
    val strokeColor: Int? = null,
    val strokeWidth: Float = 1f,
    val strokeOpacity: Float = 1f,
    val strokeLineCap: SvgLineCap = SvgLineCap.BUTT,
    val strokeLineJoin: SvgLineJoin = SvgLineJoin.MITER,
    val strokeMiterLimit: Float = DEFAULT_MITER_LIMIT,
    val visible: Boolean = true,
)

internal data class ResolvedStyleResult(val style: SvgStyle, val displayVisible: Boolean)

/** Normalized vector path segment emitted by [SvgPathParser]. */
sealed interface SvgPathCommand {
    data class MoveTo(val x: Float, val y: Float) : SvgPathCommand

    data class LineTo(val x: Float, val y: Float) : SvgPathCommand

    data class CubicTo(
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
        val x: Float,
        val y: Float,
    ) : SvgPathCommand

    data class QuadTo(val x1: Float, val y1: Float, val x: Float, val y: Float) : SvgPathCommand

    data object Close : SvgPathCommand
}

/** Node in the parsed SVG vector AST. */
sealed interface SvgElement {
    data class Group(
        val transform: SvgMatrix,
        val opacity: Float,
        val visible: Boolean,
        val children: List<SvgElement>,
    ) : SvgElement

    data class Rect(
        val x: Float,
        val y: Float,
        val width: Float,
        val height: Float,
        val rx: Float,
        val ry: Float,
        val style: SvgStyle,
        val transform: SvgMatrix,
    ) : SvgElement

    data class Circle(
        val cx: Float,
        val cy: Float,
        val r: Float,
        val style: SvgStyle,
        val transform: SvgMatrix,
    ) : SvgElement

    data class Ellipse(
        val cx: Float,
        val cy: Float,
        val rx: Float,
        val ry: Float,
        val style: SvgStyle,
        val transform: SvgMatrix,
    ) : SvgElement

    data class Line(
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
        val style: SvgStyle,
        val transform: SvgMatrix,
    ) : SvgElement

    data class Polyline(
        val points: List<Float>,
        val closed: Boolean,
        val style: SvgStyle,
        val transform: SvgMatrix,
    ) : SvgElement

    data class Path(
        val commands: List<SvgPathCommand>,
        val style: SvgStyle,
        val transform: SvgMatrix,
    ) : SvgElement
}

/**
 * Parsed immutable SVG document AST carrying intrinsic viewport metadata and resolved target
 * rasterization dimensions ([renderWidth] x [renderHeight]).
 */
data class SvgDocument(
    val intrinsicWidth: Float,
    val intrinsicHeight: Float,
    val viewBox: SvgViewBox?,
    val elements: List<SvgElement> = emptyList(),
    val renderWidth: Int = SvgSizing.defaultRenderWidth(intrinsicWidth, intrinsicHeight),
    val renderHeight: Int = SvgSizing.defaultRenderHeight(intrinsicWidth, intrinsicHeight),
) {
    init {
        SvgSizing.validateRenderDimensions(renderWidth, renderHeight)
    }

    /** Returns a copy of this [SvgDocument] configured to rasterize at [width] x [height]. */
    fun withRenderSize(width: Int, height: Int): SvgDocument {
        SvgSizing.validateRenderDimensions(width, height)
        return copy(renderWidth = width, renderHeight = height)
    }
}
