package com.bumptech.glide.samples.kmpsvg.svg

/**
 * Resolves effective [SvgStyle] for an element given [parentInherited] properties, presentation
 * [attributes], and optional CSS `style="..."` declarations (which override presentation
 * attributes).
 */
internal fun resolveElementStyle(
    parentInherited: SvgStyle,
    attributes: Map<String, String>,
): ResolvedStyleResult {
    var state = parentInherited.copy(opacity = 1f)
    var displayVisible = true

    for ((name, value) in attributes) {
        val outcome = applyStyleProperty(state, displayVisible, name, value)
        state = outcome.style
        displayVisible = outcome.displayVisible
    }

    val cssStyle = attributes["style"]
    if (cssStyle != null) {
        for ((prop, value) in parseCssDeclarations(cssStyle)) {
            val outcome = applyStyleProperty(state, displayVisible, prop, value)
            state = outcome.style
            displayVisible = outcome.displayVisible
        }
    }

    return ResolvedStyleResult(style = state, displayVisible = displayVisible)
}

private fun parseCssDeclarations(styleAttr: String): List<Pair<String, String>> {
    val result = ArrayList<Pair<String, String>>()
    for (entry in styleAttr.split(';')) {
        val trimmed = entry.trim()
        if (trimmed.isEmpty()) {
            continue
        }
        val colonIndex = trimmed.indexOf(':')
        if (colonIndex <= 0) {
            throw SvgParseException("Malformed CSS style declaration: '$trimmed'")
        }
        val key = trimmed.substring(0, colonIndex).trim().lowercase()
        val value = trimmed.substring(colonIndex + 1).trim()
        if (value.isEmpty()) {
            throw SvgParseException("Empty CSS value for property '$key'")
        }
        result.add(key to value)
    }
    return result
}

@Suppress("CyclomaticComplexMethod")
private fun applyStyleProperty(
    current: SvgStyle,
    displayVisible: Boolean,
    name: String,
    rawValue: String,
): ResolvedStyleResult {
    val trimmed = rawValue.trim()
    if (trimmed.equals("inherit", ignoreCase = true)) {
        return ResolvedStyleResult(current, displayVisible)
    }
    val updatedStyle =
        when (name.lowercase()) {
            "opacity" ->
                current.copy(opacity = parseStrictFloat(trimmed, "opacity").coerceIn(0f, 1f))
            "fill" -> current.copy(fillColor = parseSvgColor(trimmed))
            "fill-opacity" ->
                current.copy(
                    fillOpacity = parseStrictFloat(trimmed, "fill-opacity").coerceIn(0f, 1f)
                )
            "fill-rule" -> current.copy(fillRule = parseFillRule(trimmed))
            "stroke" -> current.copy(strokeColor = parseSvgColor(trimmed))
            "stroke-width" -> current.copy(strokeWidth = parseStrokeWidth(trimmed))
            "stroke-opacity" ->
                current.copy(
                    strokeOpacity = parseStrictFloat(trimmed, "stroke-opacity").coerceIn(0f, 1f)
                )
            "stroke-linecap" -> current.copy(strokeLineCap = parseLineCap(trimmed))
            "stroke-linejoin" -> current.copy(strokeLineJoin = parseLineJoin(trimmed))
            "stroke-miterlimit" -> current.copy(strokeMiterLimit = parseMiterLimit(trimmed))
            "visibility" -> current.copy(visible = parseVisibility(trimmed))
            else -> current
        }
    val nextDisplay =
        if (name.equals("display", ignoreCase = true)) {
            !trimmed.equals("none", ignoreCase = true)
        } else {
            displayVisible
        }
    return ResolvedStyleResult(updatedStyle, nextDisplay)
}

private fun parseStrokeWidth(raw: String): Float {
    val width = parseSvgLength(raw, "stroke-width")
    if (width < 0f) {
        throw SvgParseException("Negative stroke-width: $width")
    }
    return width
}

private fun parseMiterLimit(raw: String): Float {
    val limit = parseStrictFloat(raw, "stroke-miterlimit")
    if (limit < 1f) {
        throw SvgParseException("stroke-miterlimit must be >= 1, got $limit")
    }
    return limit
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
