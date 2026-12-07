package com.bumptech.glide.samples.kmpsvg.svg

private const val ARGS_ONE = 1
private const val ARGS_TWO = 2
private const val ARGS_THREE = 3
private const val ARGS_SIX = 6
private const val MATRIX_IDX_C = 2
private const val MATRIX_IDX_D = 3
private const val MATRIX_IDX_E = 4
private const val MATRIX_IDX_F = 5

/**
 * Parses an SVG `transform="..."` attribute supporting `translate`, `scale`, `rotate`, `skewX`,
 * `skewY`, and `matrix`.
 */
internal fun parseSvgTransform(raw: String): SvgMatrix {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) {
        return SvgMatrix.IDENTITY
    }
    var result = SvgMatrix.IDENTITY
    var pos = 0
    val len = trimmed.length
    while (pos < len) {
        pos = skipTransformSeparators(trimmed, pos)
        if (pos >= len) {
            break
        }
        val openParen = trimmed.indexOf('(', startIndex = pos)
        if (openParen <= pos) {
            throw SvgParseException("Malformed transform expression in '$raw'")
        }
        val funcName = trimmed.substring(pos, openParen).trim()
        val closeParen = trimmed.indexOf(')', startIndex = openParen + 1)
        if (closeParen < 0) {
            throw SvgParseException("Unclosed transform function '$funcName' in '$raw'")
        }
        val argsText = trimmed.substring(openParen + 1, closeParen)
        val args = parseSvgNumberList(argsText, "transform($funcName)")
        result = result * buildTransformMatrix(funcName, args)
        pos = closeParen + 1
    }
    return result
}

private fun skipTransformSeparators(src: String, startIndex: Int): Int {
    var i = startIndex
    while (i < src.length && (src[i].isWhitespace() || src[i] == ',')) {
        i++
    }
    return i
}

private fun buildTransformMatrix(name: String, args: List<Float>): SvgMatrix =
    when (name) {
        "translate" -> buildTranslateMatrix(args)
        "scale" -> buildScaleMatrix(args)
        "rotate" -> buildRotateMatrix(args)
        "skewX" -> buildSkewMatrix(args, isX = true)
        "skewY" -> buildSkewMatrix(args, isX = false)
        "matrix" -> buildAffineMatrix(args)
        else -> throw SvgParseException("Unsupported transform function: '$name'")
    }

private fun buildTranslateMatrix(args: List<Float>): SvgMatrix =
    when (args.size) {
        ARGS_ONE -> SvgMatrix.translation(args[0], 0f)
        ARGS_TWO -> SvgMatrix.translation(args[0], args[1])
        else -> throw SvgParseException("translate() expects 1 or 2 args, got ${args.size}")
    }

private fun buildScaleMatrix(args: List<Float>): SvgMatrix =
    when (args.size) {
        ARGS_ONE -> SvgMatrix.scaling(args[0], args[0])
        ARGS_TWO -> SvgMatrix.scaling(args[0], args[1])
        else -> throw SvgParseException("scale() expects 1 or 2 args, got ${args.size}")
    }

private fun buildRotateMatrix(args: List<Float>): SvgMatrix =
    when (args.size) {
        ARGS_ONE -> SvgMatrix.rotation(args[0])
        ARGS_THREE -> {
            val angle = args[0]
            val cx = args[1]
            val cy = args[ARGS_TWO]
            SvgMatrix.translation(cx, cy) *
                SvgMatrix.rotation(angle) *
                SvgMatrix.translation(-cx, -cy)
        }
        else -> throw SvgParseException("rotate() expects 1 or 3 args, got ${args.size}")
    }

private fun buildSkewMatrix(args: List<Float>, isX: Boolean): SvgMatrix {
    if (args.size != ARGS_ONE) {
        val fn = if (isX) "skewX" else "skewY"
        throw SvgParseException("$fn() expects 1 arg, got ${args.size}")
    }
    val matrix = if (isX) SvgMatrix.skewX(args[0]) else SvgMatrix.skewY(args[0])
    if (!matrix.b.isFinite() || !matrix.c.isFinite()) {
        throw SvgParseException("Undefined skew angle: ${args[0]}")
    }
    return matrix
}

private fun buildAffineMatrix(args: List<Float>): SvgMatrix {
    if (args.size != ARGS_SIX) {
        throw SvgParseException("matrix() expects 6 args, got ${args.size}")
    }
    return SvgMatrix(
        a = args[0],
        b = args[1],
        c = args[MATRIX_IDX_C],
        d = args[MATRIX_IDX_D],
        e = args[MATRIX_IDX_E],
        f = args[MATRIX_IDX_F],
    )
}
