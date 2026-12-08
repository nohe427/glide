package com.bumptech.glide.samples.kmpsvg.svg

private const val DPI_96 = 96f
private const val PT_PER_INCH = 72f
private const val PT_TO_PX = DPI_96 / PT_PER_INCH
private const val PC_TO_PX = 16f
private const val MM_PER_INCH = 25.4f
private const val CM_PER_INCH = 2.54f
private const val MM_TO_PX = DPI_96 / MM_PER_INCH
private const val CM_TO_PX = DPI_96 / CM_PER_INCH
private const val PERCENT_DIVISOR = 100f
private const val TWO_CHAR_UNIT_LEN = 2

/** Viewport/viewBox dimension basis used to resolve percentage lengths on SVG elements. */
internal data class SvgLengthBasis(val width: Float, val height: Float, val diagonal: Float)

/** Parses a strict finite SVG float without accepting JVM `f`/`d` suffixes or `NaN`/`Infinity`. */
internal fun parseStrictFloat(raw: String, fieldName: String): Float {
    val start = skipWhitespaceForward(raw, 0, raw.length)
    val end = skipWhitespaceBackward(raw, start, raw.length)
    return parseStrictFloatToken(raw, start, end, fieldName)
}

/**
 * Parses a strict finite SVG float from the pre-trimmed slice `src[start until end]` without
 * accepting JVM `f`/`d` suffixes or `NaN`/`Infinity`.
 */
internal fun parseStrictFloatToken(src: String, start: Int, end: Int, fieldName: String): Float {
    val numEnd = scanNumberToken(src, startIndex = start, endIndex = end)
    if (numEnd <= start || numEnd != end) {
        throw SvgParseException(
            "Invalid numeric value '${src.substring(start, end)}' for $fieldName"
        )
    }
    val token = if (start == 0 && end == src.length) src else src.substring(start, end)
    val value = token.toFloatOrNull()
    if (value == null || !value.isFinite()) {
        throw SvgParseException("Non-finite numeric value '$token' for $fieldName")
    }
    return value
}

/**
 * Parses an SVG length attribute (`px`, `pt`, `pc`, `in`, `cm`, `mm`, optional `%`, or unitless
 * user units) into pixel/user-unit float coordinates.
 */
internal fun parseSvgLength(
    raw: String,
    fieldName: String,
    allowPercent: Boolean = false,
    percentBase: Float = 0f,
): Float {
    val start = skipWhitespaceForward(raw, 0, raw.length)
    val end = skipWhitespaceBackward(raw, start, raw.length)
    val numEnd = scanNumberToken(raw, startIndex = start, endIndex = end)
    if (numEnd <= start) {
        throw SvgParseException("Invalid length '$raw' for $fieldName")
    }
    val num = parseStrictFloatToken(raw, start, numEnd, fieldName)
    val unitStart = skipWhitespaceForward(raw, numEnd, end)
    val result =
        applyLengthUnit(
            num = num,
            raw = raw,
            unitStart = unitStart,
            unitEnd = end,
            fieldName = fieldName,
            allowPercent = allowPercent,
            percentBase = percentBase,
        )
    if (!result.isFinite()) {
        throw SvgParseException("Non-finite length '$raw' for $fieldName")
    }
    return result
}

@Suppress("LongParameterList")
private fun applyLengthUnit(
    num: Float,
    raw: String,
    unitStart: Int,
    unitEnd: Int,
    fieldName: String,
    allowPercent: Boolean,
    percentBase: Float,
): Float {
    val unitLen = unitEnd - unitStart
    return when {
        unitLen == 0 -> num
        unitLen == 1 && raw[unitStart] == '%' ->
            if (allowPercent) {
                (num / PERCENT_DIVISOR) * percentBase
            } else {
                throw SvgParseException("Percentage length '$raw' unsupported for $fieldName")
            }
        unitLen == TWO_CHAR_UNIT_LEN -> applyTwoCharLengthUnit(num, raw, unitStart, fieldName)
        else -> {
            val unit = raw.substring(unitStart, unitEnd).lowercase()
            throw SvgParseException("Unsupported length unit '$unit' in '$raw' for $fieldName")
        }
    }
}

private fun applyTwoCharLengthUnit(
    num: Float,
    raw: String,
    unitStart: Int,
    fieldName: String,
): Float =
    when {
        raw.regionMatches(unitStart, "px", 0, TWO_CHAR_UNIT_LEN, ignoreCase = true) -> num
        raw.regionMatches(unitStart, "pt", 0, TWO_CHAR_UNIT_LEN, ignoreCase = true) ->
            num * PT_TO_PX
        raw.regionMatches(unitStart, "pc", 0, TWO_CHAR_UNIT_LEN, ignoreCase = true) ->
            num * PC_TO_PX
        raw.regionMatches(unitStart, "in", 0, TWO_CHAR_UNIT_LEN, ignoreCase = true) -> num * DPI_96
        raw.regionMatches(unitStart, "cm", 0, TWO_CHAR_UNIT_LEN, ignoreCase = true) ->
            num * CM_TO_PX
        raw.regionMatches(unitStart, "mm", 0, TWO_CHAR_UNIT_LEN, ignoreCase = true) ->
            num * MM_TO_PX
        else -> {
            val unit = raw.substring(unitStart, unitStart + TWO_CHAR_UNIT_LEN).lowercase()
            throw SvgParseException("Unsupported length unit '$unit' in '$raw' for $fieldName")
        }
    }

/**
 * Scans a strict SVG number starting at [startIndex] up to [endIndex] and returns the exclusive end
 * index, or `-1` if no valid number prefix exists at [startIndex].
 */
internal fun scanNumberToken(src: String, startIndex: Int, endIndex: Int = src.length): Int {
    var i = startIndex
    if (i < endIndex && (src[i] == '+' || src[i] == '-')) {
        i++
    }
    var hasDigits = false
    while (i < endIndex && src[i] in '0'..'9') {
        hasDigits = true
        i++
    }
    if (i < endIndex && src[i] == '.') {
        i++
        while (i < endIndex && src[i] in '0'..'9') {
            hasDigits = true
            i++
        }
    }
    if (!hasDigits) {
        return -1
    }
    if (i < endIndex && (src[i] == 'e' || src[i] == 'E')) {
        i = scanExponentSuffix(src, i, endIndex)
    }
    return i
}

private fun scanExponentSuffix(src: String, eIndex: Int, endIndex: Int): Int {
    var j = eIndex + 1
    if (j < endIndex && (src[j] == '+' || src[j] == '-')) {
        j++
    }
    var hasExpDigits = false
    while (j < endIndex && src[j] in '0'..'9') {
        hasExpDigits = true
        j++
    }
    return if (hasExpDigits) j else eIndex
}

internal fun skipWhitespaceForward(src: String, start: Int, end: Int): Int {
    var i = start
    while (i < end && src[i].isWhitespace()) {
        i++
    }
    return i
}

internal fun skipWhitespaceBackward(src: String, start: Int, end: Int): Int {
    var i = end
    while (i > start && src[i - 1].isWhitespace()) {
        i--
    }
    return i
}
