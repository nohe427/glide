package com.bumptech.glide.samples.kmpsvg.svg

/** Cursor for scanning numbers and compact arc flags from SVG path/list strings. */
internal class SvgTokenCursor(val src: String) {
    var pos: Int = 0
        private set

    fun atEnd(): Boolean = pos >= src.length

    fun peekChar(): Char = src[pos]

    fun advance() {
        pos++
    }

    fun skipWhitespace() {
        while (pos < src.length && src[pos].isWhitespace()) {
            pos++
        }
    }

    fun consumeSeparator(allowComma: Boolean, fieldName: String) {
        var commaCount = 0
        while (pos < src.length && (src[pos].isWhitespace() || src[pos] == ',')) {
            if (src[pos] == ',') {
                commaCount++
            }
            pos++
        }
        if (commaCount > 1 || (!allowComma && commaCount > 0)) {
            throw SvgParseException("Unexpected comma in $fieldName at index $pos: '$src'")
        }
    }

    fun readFloat(fieldName: String): Float {
        val end = scanNumberToken(src, pos)
        if (end <= pos) {
            throw SvgParseException("Expected numeric token at index $pos for $fieldName: '$src'")
        }
        val token = src.substring(pos, end)
        pos = end
        return parseStrictFloat(token, fieldName)
    }

    fun readFlag(): Boolean {
        consumeSeparator(allowComma = true, fieldName = "path arc flag")
        if (pos >= src.length || (src[pos] != '0' && src[pos] != '1')) {
            throw SvgParseException("Expected arc flag '0' or '1' at index $pos in '$src'")
        }
        val flag = src[pos] == '1'
        pos++
        return flag
    }
}

internal class SvgPathBuildState {
    val commands = ArrayList<SvgPathCommand>()
    var curX = 0f
    var curY = 0f
    var startX = 0f
    var startY = 0f
    var lastCubicCtrlX = 0f
    var lastCubicCtrlY = 0f
    var hasLastCubic = false
    var lastQuadCtrlX = 0f
    var lastQuadCtrlY = 0f
    var hasLastQuad = false
    var hasSeenMove = false

    fun resetCurveControls() {
        hasLastCubic = false
        hasLastQuad = false
    }

    @Suppress("LongParameterList")
    fun recordCubic(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float) {
        curX = x
        curY = y
        lastCubicCtrlX = x2
        lastCubicCtrlY = y2
        hasLastCubic = true
        hasLastQuad = false
        commands.add(SvgPathCommand.CubicTo(x1, y1, x2, y2, x, y))
    }

    fun recordQuad(x1: Float, y1: Float, x: Float, y: Float) {
        curX = x
        curY = y
        lastQuadCtrlX = x1
        lastQuadCtrlY = y1
        hasLastQuad = true
        hasLastCubic = false
        commands.add(SvgPathCommand.QuadTo(x1, y1, x, y))
    }

    fun closeSubpath() {
        curX = startX
        curY = startY
        resetCurveControls()
        commands.add(SvgPathCommand.Close)
    }
}

/** Parses a whitespace/comma-separated list of finite SVG numbers (used by `viewBox`/`points`). */
internal fun parseSvgNumberList(raw: String, fieldName: String): List<Float> {
    val result = ArrayList<Float>()
    val cursor = SvgTokenCursor(raw)
    cursor.skipWhitespace()
    while (!cursor.atEnd()) {
        if (result.isNotEmpty()) {
            cursor.consumeSeparator(allowComma = true, fieldName = fieldName)
            if (cursor.atEnd()) {
                throw SvgParseException("Trailing comma in $fieldName: '$raw'")
            }
        }
        result.add(cursor.readFloat(fieldName))
        cursor.skipWhitespace()
    }
    return result
}

/**
 * Parses an SVG `<path d="...">` string into normalized [SvgPathCommand]s, expanding relative
 * coordinates, `H/h`, `V/v`, smooth `S/s`/`T/t` reflections, implicit repeated coordinate tuples,
 * compact negative/decimal tokens, and elliptical arcs (`A/a`).
 */
internal fun parseSvgPathData(d: String): List<SvgPathCommand> {
    val cursor = SvgTokenCursor(d)
    val state = SvgPathBuildState()
    cursor.skipWhitespace()
    var implicitCmd: Char? = null
    while (!cursor.atEnd()) {
        val ch = cursor.peekChar()
        if (ch.isLetter()) {
            cursor.advance()
            if (!state.hasSeenMove && ch != 'M' && ch != 'm') {
                throw SvgParseException("SVG path must start with M/m, got '$ch' in '$d'")
            }
            dispatchPathCommand(ch, allowLeadingComma = false, cursor = cursor, state = state)
            implicitCmd = nextImplicitCommand(ch)
        } else {
            val cmd =
                implicitCmd
                    ?: throw SvgParseException(
                        "Unexpected path token '$ch' at index ${cursor.pos} in '$d'"
                    )
            dispatchPathCommand(cmd, allowLeadingComma = true, cursor = cursor, state = state)
        }
        cursor.skipWhitespace()
    }
    return state.commands
}

private fun nextImplicitCommand(cmd: Char): Char? =
    when (cmd) {
        'M' -> 'L'
        'm' -> 'l'
        'Z',
        'z' -> null
        else -> cmd
    }
