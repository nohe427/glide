package com.bumptech.glide.samples.kmpsvg.svg

private val SUPPORTED_STYLE_PROPERTIES =
    setOf(
        "opacity",
        "fill",
        "fill-opacity",
        "fill-rule",
        "stroke",
        "stroke-width",
        "stroke-opacity",
        "stroke-linecap",
        "stroke-linejoin",
        "stroke-miterlimit",
        "visibility",
    )

/**
 * Resolves effective [SvgStyle] for an element given [parentInherited] properties,
 * [parentDisplayVisible] state, presentation [attributes], optional CSS `style="..."` declarations
 * (which override presentation attributes), and [percentDiagonal] for percentage `stroke-width`
 * values.
 */
internal fun resolveElementStyle(
    parentInherited: SvgStyle,
    attributes: Map<String, String>,
    parentDisplayVisible: Boolean = true,
    percentDiagonal: Float = 0f,
): ResolvedStyleResult {
    var state = parentInherited.copy(opacity = 1f)
    var displayVisible = true

    for ((name, value) in attributes) {
        if (name.equals("display", ignoreCase = true)) {
            displayVisible = parseDisplayVisible(value, parentDisplayVisible)
        } else {
            state = applyStyleDeclaration(state, parentInherited, name, value, percentDiagonal)
        }
    }

    val cssStyle = attributes["style"]
    if (cssStyle != null) {
        return applyCssDeclarations(
            cssStyle = cssStyle,
            initialState = state,
            initialDisplayVisible = displayVisible,
            parentContext = ResolvedStyleResult(parentInherited, parentDisplayVisible),
            percentDiagonal = percentDiagonal,
        )
    }

    return ResolvedStyleResult(style = state, displayVisible = displayVisible)
}

private fun applyCssDeclarations(
    cssStyle: String,
    initialState: SvgStyle,
    initialDisplayVisible: Boolean,
    parentContext: ResolvedStyleResult,
    percentDiagonal: Float,
): ResolvedStyleResult {
    var state = initialState
    var displayVisible = initialDisplayVisible
    var pos = 0
    val len = cssStyle.length
    while (pos < len) {
        val semi = cssStyle.indexOf(';', pos)
        val entryEnd = if (semi < 0) len else semi
        val entryStart = skipWhitespaceForward(cssStyle, pos, entryEnd)
        val trimmedEnd = skipWhitespaceBackward(cssStyle, entryStart, entryEnd)
        if (entryStart < trimmedEnd) {
            val colonIndex = cssStyle.indexOf(':', entryStart)
            val keyEnd =
                if (colonIndex in (entryStart + 1) until trimmedEnd) {
                    skipWhitespaceBackward(cssStyle, entryStart, colonIndex)
                } else {
                    entryStart
                }
            if (keyEnd <= entryStart) {
                val bad = cssStyle.substring(entryStart, trimmedEnd)
                throw SvgParseException("Malformed CSS style declaration: '$bad'")
            }
            val valStart = skipWhitespaceForward(cssStyle, colonIndex + 1, trimmedEnd)
            val key = cssStyle.substring(entryStart, keyEnd)
            if (valStart >= trimmedEnd) {
                throw SvgParseException("Empty CSS value for property '${key.lowercase()}'")
            }
            val value = cssStyle.substring(valStart, trimmedEnd)
            if (key.equals("display", ignoreCase = true)) {
                displayVisible = parseDisplayVisible(value, parentContext.displayVisible)
            } else {
                state =
                    applyStyleDeclaration(state, parentContext.style, key, value, percentDiagonal)
            }
        }
        pos = entryEnd + 1
    }
    return ResolvedStyleResult(style = state, displayVisible = displayVisible)
}

private fun parseDisplayVisible(rawValue: String, parentDisplayVisible: Boolean): Boolean {
    val trimmed = rawValue.trim()
    return when {
        trimmed.equals("inherit", ignoreCase = true) -> parentDisplayVisible
        trimmed.equals("none", ignoreCase = true) -> false
        else -> true
    }
}

@Suppress("CyclomaticComplexMethod")
private fun applyStyleDeclaration(
    current: SvgStyle,
    parentStyle: SvgStyle,
    name: String,
    rawValue: String,
    percentDiagonal: Float,
): SvgStyle {
    val lowerName = name.lowercase()
    val supported = lowerName in SUPPORTED_STYLE_PROPERTIES
    val trimmed = if (supported) rawValue.trim() else ""
    return when {
        !supported -> current
        trimmed.equals("inherit", ignoreCase = true) ->
            inheritStyleProperty(current, parentStyle, lowerName)
        else ->
            when (lowerName) {
                "opacity" ->
                    current.copy(opacity = parseStrictFloat(trimmed, "opacity").coerceIn(0f, 1f))
                "fill" -> current.copy(fillColor = parseSvgColor(trimmed))
                "fill-opacity" ->
                    current.copy(
                        fillOpacity = parseStrictFloat(trimmed, "fill-opacity").coerceIn(0f, 1f)
                    )
                "fill-rule" -> current.copy(fillRule = parseFillRule(trimmed))
                "stroke" -> current.copy(strokeColor = parseSvgColor(trimmed))
                "stroke-width" ->
                    current.copy(strokeWidth = parseStrokeWidth(trimmed, percentDiagonal))
                "stroke-opacity" ->
                    current.copy(
                        strokeOpacity = parseStrictFloat(trimmed, "stroke-opacity").coerceIn(0f, 1f)
                    )
                "stroke-linecap" -> current.copy(strokeLineCap = parseLineCap(trimmed))
                "stroke-linejoin" -> current.copy(strokeLineJoin = parseLineJoin(trimmed))
                "stroke-miterlimit" -> {
                    val limit = parseStrictFloat(trimmed, "stroke-miterlimit")
                    if (limit < 1f) {
                        throw SvgParseException("stroke-miterlimit must be >= 1, got $limit")
                    }
                    current.copy(strokeMiterLimit = limit)
                }
                "visibility" -> current.copy(visible = parseVisibility(trimmed))
                else -> current
            }
    }
}

@Suppress("CyclomaticComplexMethod")
private fun inheritStyleProperty(
    current: SvgStyle,
    parentStyle: SvgStyle,
    lowerName: String,
): SvgStyle =
    when (lowerName) {
        "opacity" -> current.copy(opacity = parentStyle.opacity)
        "fill" -> current.copy(fillColor = parentStyle.fillColor)
        "fill-opacity" -> current.copy(fillOpacity = parentStyle.fillOpacity)
        "fill-rule" -> current.copy(fillRule = parentStyle.fillRule)
        "stroke" -> current.copy(strokeColor = parentStyle.strokeColor)
        "stroke-width" -> current.copy(strokeWidth = parentStyle.strokeWidth)
        "stroke-opacity" -> current.copy(strokeOpacity = parentStyle.strokeOpacity)
        "stroke-linecap" -> current.copy(strokeLineCap = parentStyle.strokeLineCap)
        "stroke-linejoin" -> current.copy(strokeLineJoin = parentStyle.strokeLineJoin)
        "stroke-miterlimit" -> current.copy(strokeMiterLimit = parentStyle.strokeMiterLimit)
        "visibility" -> current.copy(visible = parentStyle.visible)
        else -> current
    }

private fun parseStrokeWidth(raw: String, percentDiagonal: Float): Float {
    val width =
        parseSvgLength(
            raw = raw,
            fieldName = "stroke-width",
            allowPercent = percentDiagonal > 0f,
            percentBase = percentDiagonal,
        )
    if (width < 0f) {
        throw SvgParseException("Negative stroke-width: $width")
    }
    return width
}

private fun parseFillRule(raw: String): SvgFillRule =
    when (raw.lowercase()) {
        "nonzero" -> SvgFillRule.NON_ZERO
        "evenodd" -> SvgFillRule.EVEN_ODD
        else -> throw SvgParseException("Invalid fill-rule: '$raw'")
    }

private fun parseLineCap(raw: String): SvgLineCap =
    when (raw.lowercase()) {
        "butt" -> SvgLineCap.BUTT
        "round" -> SvgLineCap.ROUND
        "square" -> SvgLineCap.SQUARE
        else -> throw SvgParseException("Invalid stroke-linecap: '$raw'")
    }

private fun parseLineJoin(raw: String): SvgLineJoin =
    when (raw.lowercase()) {
        "miter" -> SvgLineJoin.MITER
        "round" -> SvgLineJoin.ROUND
        "bevel" -> SvgLineJoin.BEVEL
        else -> throw SvgParseException("Invalid stroke-linejoin: '$raw'")
    }

private fun parseVisibility(raw: String): Boolean =
    when (raw.lowercase()) {
        "visible" -> true
        "hidden",
        "collapse" -> false
        else -> throw SvgParseException("Invalid visibility value: '$raw'")
    }
