package com.bumptech.glide.samples.kmpsvg.svg

private const val SVG_LOCAL_NAME = "svg"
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
    if (!canStartTagNameAt(prefix, pos)) {
        return false
    }
    val nameStart = pos + 1
    var idx = nameStart + 1
    var colonIdx = -1
    while (idx < prefix.length && isQNameChar(prefix[idx])) {
        if (prefix[idx] == ':' && colonIdx < 0) {
            colonIdx = idx
        }
        idx++
    }
    val hasValidDelimiter =
        idx >= prefix.length ||
            prefix[idx].isWhitespace() ||
            prefix[idx] == '>' ||
            prefix[idx] == '/'
    val hasValidColon = colonIdx != idx - 1
    val localStart = if (colonIdx >= 0) colonIdx + 1 else nameStart
    return hasValidDelimiter &&
        hasValidColon &&
        idx - localStart == SVG_LOCAL_NAME.length &&
        prefix.regionMatches(
            thisOffset = localStart,
            other = SVG_LOCAL_NAME,
            otherOffset = 0,
            length = SVG_LOCAL_NAME.length,
            ignoreCase = false,
        )
}

private fun canStartTagNameAt(prefix: String, pos: Int): Boolean {
    val nameStart = pos + 1
    if (pos >= prefix.length || prefix[pos] != '<' || nameStart >= prefix.length) {
        return false
    }
    val ch = prefix[nameStart]
    return ch.isLetter() || ch == '_'
}

private fun isQNameChar(ch: Char): Boolean =
    ch.isLetterOrDigit() || ch == '_' || ch == ':' || ch == '-' || ch == '.'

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
    skipPreviewCommentOrPi(src, pos)
        ?: if (src.startsWith("<!DOCTYPE", pos)) {
            skipPreviewDoctype(src, pos + "<!DOCTYPE".length)
        } else {
            null
        }

private fun skipPreviewCommentOrPi(src: String, pos: Int): Int? =
    when {
        src.startsWith("<!--", pos) ->
            src.indexOf("-->", pos + COMMENT_OPEN_LEN).takeIf { it >= 0 }?.plus(COMMENT_CLOSE_LEN)
        src.startsWith("<?", pos) ->
            src.indexOf("?>", pos + PI_OPEN_LEN).takeIf { it >= 0 }?.plus(PI_CLOSE_LEN)
        else -> null
    }

private fun advanceDoctypeTag(src: String, pos: Int): Int =
    when {
        src.startsWith("<!--", pos) || src.startsWith("<?", pos) ->
            skipPreviewCommentOrPi(src, pos) ?: -1
        else -> pos + 1
    }

private fun skipPreviewDoctype(src: String, startPos: Int): Int? {
    var pos = startPos
    var brackets = 0
    var quote: Char? = null
    var result: Int? = null
    while (pos in 0 until src.length && result == null) {
        val ch = src[pos]
        if (quote != null) {
            pos++
            if (ch == quote) {
                quote = null
            }
        } else if (ch == '<') {
            pos = advanceDoctypeTag(src, pos)
        } else {
            pos++
            when (ch) {
                '"',
                '\'' -> quote = ch
                '[' -> brackets++
                ']' -> brackets = (brackets - 1).coerceAtLeast(0)
                '>' -> if (brackets == 0) result = pos
            }
        }
    }
    return result
}
