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

/** Parses a strict finite SVG float without accepting JVM `f`/`d` suffixes or `NaN`/`Infinity`. */
internal fun parseStrictFloat(raw: String, fieldName: String): Float {
    val s = raw.trim()
    val end = scanNumberToken(s, startIndex = 0)
    if (end <= 0 || end != s.length) {
        throw SvgParseException("Invalid numeric value '$raw' for $fieldName")
    }
    val value = s.toFloatOrNull()
    if (value == null || !value.isFinite()) {
        throw SvgParseException("Non-finite numeric value '$raw' for $fieldName")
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
    val trimmed = raw.trim()
    val numEnd = scanNumberToken(trimmed, startIndex = 0)
    if (numEnd <= 0) {
        throw SvgParseException("Invalid length '$raw' for $fieldName")
    }
    val num = parseStrictFloat(trimmed.substring(0, numEnd), fieldName)
    val unit = trimmed.substring(numEnd).trim().lowercase()
    return applyLengthUnit(num, unit, raw, fieldName, allowPercent, percentBase)
}

@Suppress("LongParameterList")
private fun applyLengthUnit(
    num: Float,
    unit: String,
    raw: String,
    fieldName: String,
    allowPercent: Boolean,
    percentBase: Float,
): Float =
    when (unit) {
        "",
        "px" -> num
        "pt" -> num * PT_TO_PX
        "pc" -> num * PC_TO_PX
        "in" -> num * DPI_96
        "cm" -> num * CM_TO_PX
        "mm" -> num * MM_TO_PX
        "%" ->
            if (allowPercent) {
                (num / PERCENT_DIVISOR) * percentBase
            } else {
                throw SvgParseException("Percentage length '$raw' unsupported for $fieldName")
            }
        else -> throw SvgParseException("Unsupported length unit '$unit' in '$raw' for $fieldName")
    }

/**
 * Scans a strict SVG number starting at [startIndex] and returns the exclusive end index, or `-1`
 * if no valid number prefix exists at [startIndex].
 */
internal fun scanNumberToken(src: String, startIndex: Int): Int {
    val len = src.length
    var i = startIndex
    if (i < len && (src[i] == '+' || src[i] == '-')) {
        i++
    }
    var hasDigits = false
    while (i < len && src[i] in '0'..'9') {
        hasDigits = true
        i++
    }
    if (i < len && src[i] == '.') {
        i++
        while (i < len && src[i] in '0'..'9') {
            hasDigits = true
            i++
        }
    }
    if (!hasDigits) {
        return -1
    }
    if (i < len && (src[i] == 'e' || src[i] == 'E')) {
        i = scanExponentSuffix(src, i)
    }
    return i
}

private fun scanExponentSuffix(src: String, eIndex: Int): Int {
    val len = src.length
    var j = eIndex + 1
    if (j < len && (src[j] == '+' || src[j] == '-')) {
        j++
    }
    var hasExpDigits = false
    while (j < len && src[j] in '0'..'9') {
        hasExpDigits = true
        j++
    }
    return if (hasExpDigits) j else eIndex
}
