package com.bumptech.glide.samples.kmpsvg.svg

private const val SVG_TAG_PREFIX_LENGTH = 4
private const val COMMENT_OPEN_LEN = 4
private const val COMMENT_CLOSE_LEN = 3
private const val PI_OPEN_LEN = 2
private const val PI_CLOSE_LEN = 2

internal fun checkLooksLikeSvgPrefix(prefix: String): Boolean {
    if (prefix.isEmpty()) {
        return false
    }
    val start = if (prefix.startsWith("\uFEFF")) 1 else 0
    val pos = skipPreviewProlog(prefix, start)
    return pos != null && isSvgOpenTokenAt(prefix, pos)
}

private fun isSvgOpenTokenAt(prefix: String, pos: Int): Boolean {
    if (pos + SVG_TAG_PREFIX_LENGTH > prefix.length || !prefix.startsWith("<svg", pos)) {
        return false
    }
    val nextIdx = pos + SVG_TAG_PREFIX_LENGTH
    return nextIdx >= prefix.length ||
        prefix[nextIdx].isWhitespace() ||
        prefix[nextIdx] == '>' ||
        prefix[nextIdx] == '/'
}

private fun skipPreviewProlog(src: String, startPos: Int): Int? {
    var pos = startPos
    var result: Int? = null
    var done = false
    while (pos < src.length && !done) {
        while (pos < src.length && src[pos].isWhitespace()) {
            pos++
        }
        if (pos >= src.length || src[pos] != '<') {
            done = true
        } else {
            val next = nextPreviewPrologEnd(src, pos)
            if (next == null) {
                result = if (isElementStart(src, pos)) pos else null
                done = true
            } else {
                pos = next
            }
        }
    }
    return result
}

private fun isElementStart(src: String, pos: Int): Boolean =
    !src.startsWith("<!--", pos) && !src.startsWith("<?", pos) && !src.startsWith("<!DOCTYPE", pos)

private fun nextPreviewPrologEnd(src: String, pos: Int): Int? =
    when {
        src.startsWith("<!--", pos) ->
            src.indexOf("-->", pos + COMMENT_OPEN_LEN).takeIf { it >= 0 }?.plus(COMMENT_CLOSE_LEN)
        src.startsWith("<?", pos) ->
            src.indexOf("?>", pos + PI_OPEN_LEN).takeIf { it >= 0 }?.plus(PI_CLOSE_LEN)
        src.startsWith("<!DOCTYPE", pos) -> skipPreviewDoctype(src, pos + "<!DOCTYPE".length)
        else -> null
    }

private fun skipPreviewDoctype(src: String, startPos: Int): Int? {
    var pos = startPos
    var brackets = 0
    var quote: Char? = null
    var result: Int? = null
    while (pos < src.length && result == null) {
        val ch = src[pos++]
        if (quote != null) {
            if (ch == quote) quote = null
        } else if (ch == '"' || ch == '\'') {
            quote = ch
        } else if (ch == '[') {
            brackets++
        } else if (ch == ']') {
            brackets = (brackets - 1).coerceAtLeast(0)
        } else if (ch == '>' && brackets == 0) {
            result = pos
        }
    }
    return result
}
