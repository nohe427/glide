package com.bumptech.glide.compose.resources

import com.bumptech.glide.core.CoreRegistry

internal fun interface ComposeResourceUriReader {
    suspend fun readUriBytes(uri: String): ByteArray
}

internal expect fun createDefaultComposeResourceUriReader(): ComposeResourceUriReader

internal expect fun supportsHttpComposeResourceFallback(): Boolean

internal expect fun isPlatformSupportedComposeResourceUri(uri: String): Boolean

internal expect fun registerXmlVectorSourceDecoder(registry: CoreRegistry)

internal object ComposeResourceUriPatterns {
    const val ANDROID_ASSET_PREFIX: String = "file:///android_asset/"
    const val FILE_URI_PREFIX: String = "file:/"
    const val JAR_FILE_URI_PREFIX: String = "jar:file:"
    const val HTTP_PREFIX: String = "http://"
    const val HTTPS_PREFIX: String = "https://"
    const val COMPOSE_RESOURCES_PREFIX: String = "composeResources/"
    const val RELATIVE_COMPOSE_RESOURCES_PREFIX: String = "./composeResources/"
    const val ROOT_COMPOSE_RESOURCES_PREFIX: String = "/composeResources/"
    const val COMPOSE_RESOURCES_PATH_SEGMENT: String = "/composeResources/"

    private const val JAR_PREFIX_LENGTH = "jar:".length
    private const val JAR_ENTRY_SEPARATOR = "!/"

    fun stripQueryAndFragment(uri: String): String = uri.substringBefore('#').substringBefore('?')

    private fun trimLeadingStart(uri: String): Int {
        var start = 0
        while (start < uri.length && uri[start] <= ' ') start++
        return start
    }

    fun cleanUriBounds(uri: String): Long {
        val start = trimLeadingStart(uri)
        var end = uri.length
        while (end > start && uri[end - 1] <= ' ') end--
        val q = uri.indexOf('?', start)
        if (q in start until end) end = q
        val h = uri.indexOf('#', start)
        if (h in start until end) end = h
        return (start.toLong() shl INT_BITS) or end.toLong()
    }

    fun extractAndroidAssetPath(uri: String): String? {
        val bounds = cleanUriBounds(uri)
        val start = (bounds ushr INT_BITS).toInt()
        val end = bounds.toInt()
        val relStart = start + ANDROID_ASSET_PREFIX.length
        val valid =
            end > relStart &&
                uri.startsWith(ANDROID_ASSET_PREFIX, startIndex = start, ignoreCase = true)
        val safety =
            if (valid) isSafeEncodedSlice(uri, relStart, end, maxLeadingSlashes = 0) else -1
        return when {
            safety < 0 -> null
            safety == 0 -> uri.substring(relStart, end)
            else -> decodePercentEncodedSlice(uri, relStart, end)
        }
    }

    fun isAndroidAssetUri(uri: String): Boolean {
        val start = trimLeadingStart(uri)
        val relStart = start + ANDROID_ASSET_PREFIX.length
        val hasPrefix =
            uri.length > relStart &&
                (uri[start + ANDROID_ASSET_HOST_INDEX].code or ASCII_LOWER_BIT) == 'a'.code &&
                (uri.startsWith(ANDROID_ASSET_PREFIX, startIndex = start) ||
                    uri.startsWith(ANDROID_ASSET_PREFIX, startIndex = start, ignoreCase = true))
        var result = false
        if (hasPrefix) {
            val end = cleanUriBounds(uri).toInt()
            result = end > relStart && isSafeEncodedSlice(uri, relStart, end, 0) >= 0
        }
        return result
    }

    fun isRelativeComposeResourcePath(uri: String): Boolean {
        val start = trimLeadingStart(uri)
        val hasPrefix =
            uri.startsWith(COMPOSE_RESOURCES_PREFIX, startIndex = start) ||
                uri.startsWith(RELATIVE_COMPOSE_RESOURCES_PREFIX, startIndex = start)
        var result = false
        if (hasPrefix) {
            val end = cleanUriBounds(uri).toInt()
            val len = end - start
            val validPrefixLen =
                len >= COMPOSE_RESOURCES_PREFIX.length &&
                    (uri.startsWith(COMPOSE_RESOURCES_PREFIX, startIndex = start) ||
                        (len >= RELATIVE_COMPOSE_RESOURCES_PREFIX.length &&
                            uri.startsWith(RELATIVE_COMPOSE_RESOURCES_PREFIX, startIndex = start)))
            result =
                validPrefixLen &&
                    isSafeEncodedSlice(uri, start, end, maxLeadingSlashes = MAX_LEADING_SLASHES) >=
                        0
        }
        return result
    }

    fun isComposeFileUri(uri: String): Boolean {
        val start = trimLeadingStart(uri)
        val rawStart = extractLocalFileRawStart(uri, start, uri.length)
        var result = false
        if (rawStart >= 0) {
            val end = cleanUriBounds(uri).toInt()
            val safety =
                if (rawStart < end) {
                    isSafeEncodedSlice(uri, rawStart, end, maxLeadingSlashes = 1)
                } else {
                    -1
                }
            result = safety >= 0 && hasComposeSegmentInSlice(uri, rawStart, end, safety)
        }
        return result
    }

    fun isComposeJarUri(uri: String): Boolean {
        val start = trimLeadingStart(uri)
        val hasPrefix =
            uri.length - start > JAR_FILE_URI_PREFIX.length &&
                (uri.startsWith(JAR_FILE_URI_PREFIX, startIndex = start) ||
                    uri.startsWith(JAR_FILE_URI_PREFIX, startIndex = start, ignoreCase = true))
        var result = false
        if (hasPrefix) {
            val end = cleanUriBounds(uri).toInt()
            val sepIndex =
                uri.indexOf(JAR_ENTRY_SEPARATOR, startIndex = start + JAR_FILE_URI_PREFIX.length)
            val rawStart =
                if (sepIndex in (start + JAR_FILE_URI_PREFIX.length) until end) {
                    extractLocalFileRawStart(uri, start + JAR_PREFIX_LENGTH, sepIndex)
                } else {
                    -1
                }
            val entryStart = sepIndex + JAR_ENTRY_SEPARATOR.length
            val entrySafety =
                if (rawStart in 0 until sepIndex && entryStart < end) {
                    validateJarSlices(uri, rawStart, sepIndex, entryStart, end)
                } else {
                    -1
                }
            result =
                entrySafety >= 0 &&
                    hasComposeSegmentInSlice(
                        uri,
                        entryStart,
                        end,
                        entrySafety,
                        allowEntryPrefix = true,
                    )
        }
        return result
    }

    fun isHttpUri(uri: String): Boolean {
        val start = trimLeadingStart(uri)
        var result = false
        if (start < uri.length && (uri[start] == 'h' || uri[start] == 'H')) {
            val end = cleanUriBounds(uri).toInt()
            val trimmedLen = end - start
            result =
                (trimmedLen >= HTTP_PREFIX.length &&
                    uri.startsWith(HTTP_PREFIX, startIndex = start, ignoreCase = true)) ||
                    (trimmedLen >= HTTPS_PREFIX.length &&
                        uri.startsWith(HTTPS_PREFIX, startIndex = start, ignoreCase = true))
        }
        return result
    }

    fun isHttpComposeResourceUri(uri: String): Boolean {
        val start = trimLeadingStart(uri)
        var result = false
        if (start < uri.length && (uri[start] == 'h' || uri[start] == 'H')) {
            val end = cleanUriBounds(uri).toInt()
            val len = end - start
            val schemeLength =
                when {
                    len >= HTTP_PREFIX.length &&
                        uri.startsWith(HTTP_PREFIX, startIndex = start, ignoreCase = true) ->
                        HTTP_PREFIX.length
                    len >= HTTPS_PREFIX.length &&
                        uri.startsWith(HTTPS_PREFIX, startIndex = start, ignoreCase = true) ->
                        HTTPS_PREFIX.length
                    else -> -1
                }
            val pathStart =
                if (schemeLength > 0) uri.indexOf('/', startIndex = start + schemeLength) else -1
            val safety =
                if (pathStart in (start + schemeLength + 1) until end) {
                    isSafeEncodedSlice(uri, pathStart, end, maxLeadingSlashes = MAX_LEADING_SLASHES)
                } else {
                    -1
                }
            result = safety >= 0 && hasComposeSegmentInSlice(uri, pathStart, end, safety)
        }
        return result
    }

    fun extractLocalPathFromFileUri(fileUri: String): String? {
        val start = trimLeadingStart(fileUri)
        val rawStart = extractLocalFileRawStart(fileUri, start, fileUri.length)
        val end = if (rawStart >= 0) cleanUriBounds(fileUri).toInt() else -1
        val safety =
            if (rawStart in 0 until end) {
                isSafeEncodedSlice(fileUri, rawStart, end, maxLeadingSlashes = 1)
            } else {
                -1
            }
        var result: String? = null
        if (safety >= 0) {
            val resolved =
                if (safety == 0) {
                    fileUri.substring(rawStart, end)
                } else {
                    decodePercentEncodedSlice(fileUri, rawStart, end)
                }
            val isWin =
                resolved.length >= WINDOWS_DRIVE_MIN_LENGTH &&
                    resolved[0] == '/' &&
                    (resolved[1].code or ASCII_LOWER_BIT) in 'a'.code..'z'.code &&
                    resolved[2] == ':'
            result = if (isWin) resolved.substring(1) else resolved
        }
        return result
    }
}

private const val INT_BITS = 32
private const val ASCII_LOWER_BIT = 0x20
private const val ANDROID_ASSET_HOST_INDEX = 8
private const val SEG_OTHER = 3
private const val MAX_LEADING_SLASHES = Int.MAX_VALUE
private const val WINDOWS_DRIVE_MIN_LENGTH = 3
private const val PERCENT_TOKEN_LENGTH = 3
private const val HEX_NIBBLE_BITS = 4
private const val HEX_ALPHA_OFFSET = 10
private const val UTF8_MULTIBYTE_THRESHOLD = 0x80

private fun extractLocalFileRawStart(s: String, start: Int, end: Int): Int {
    val len = end - start
    if (
        len < ComposeResourceUriPatterns.FILE_URI_PREFIX.length ||
            (s[start] != 'f' && s[start] != 'F')
    ) {
        return -1
    }
    val rawOffset =
        when {
            s.startsWith(FILE_TRIPLE_SLASH_PREFIX, start) -> FILE_TRIPLE_SLASH_PREFIX.length - 1
            s.startsWith(FILE_LOCALHOST_PREFIX, start) -> FILE_LOCALHOST_PREFIX.length - 1
            s.startsWith(FILE_DOUBLE_SLASH_PREFIX, start) -> -1
            s.startsWith(FILE_LOCALHOST_PREFIX, start, ignoreCase = true) ->
                FILE_LOCALHOST_PREFIX.length - 1
            s.startsWith(FILE_TRIPLE_SLASH_PREFIX, start, ignoreCase = true) ->
                FILE_TRIPLE_SLASH_PREFIX.length - 1
            s.startsWith(ComposeResourceUriPatterns.FILE_URI_PREFIX, start, ignoreCase = true) &&
                !s.startsWith(FILE_DOUBLE_SLASH_PREFIX, start, ignoreCase = true) ->
                ComposeResourceUriPatterns.FILE_URI_PREFIX.length - 1
            else -> -1
        }
    return if (rawOffset > 0 && len > rawOffset) start + rawOffset else -1
}

private const val FILE_LOCALHOST_PREFIX = "file://localhost/"
private const val FILE_TRIPLE_SLASH_PREFIX = "file:///"
private const val FILE_DOUBLE_SLASH_PREFIX = "file://"

private fun validateJarSlices(
    uri: String,
    rawStart: Int,
    sepIndex: Int,
    entryStart: Int,
    end: Int,
): Int {
    val whole = isSafeEncodedSlice(uri, rawStart, end, maxLeadingSlashes = 1)
    var entrySafety =
        if (whole == 0 && uri[entryStart] != '/' && uri[sepIndex - 1] != '.') 0 else -1
    if (entrySafety < 0 && whole >= 0) {
        val fileOk = isSafeEncodedSlice(uri, rawStart, sepIndex, maxLeadingSlashes = 1) >= 0
        if (fileOk) entrySafety = isSafeEncodedSlice(uri, entryStart, end, maxLeadingSlashes = 0)
    }
    return entrySafety
}

internal fun isSafeEncodedSlice(s: String, start: Int, end: Int, maxLeadingSlashes: Int): Int {
    val badRaw =
        (s.indexOf('\\', start) in start until end) ||
            (s.indexOf('\u0000', start) in start until end)
    if (badRaw) return -1
    var ls = 0
    while (ls <= maxLeadingSlashes && start + ls < end && s[start + ls] == '/') ls++
    var state = if (ls > maxLeadingSlashes) -1 else 0
    if (state == 0) {
        if (s.indexOf("..", start) in start until end) {
            state = 2
        } else {
            var p = s.indexOf('%', start)
            while (p in start until end && state < 2) {
                state =
                    when (parsePercentByteAt(s, p, end)) {
                        0,
                        '\\'.code,
                        '.'.code,
                        '/'.code -> 2
                        else -> 1
                    }
                p = s.indexOf('%', p + 1)
            }
        }
    }
    return if (state == 2) isSafePercentSliceSlow(s, start, end, maxLeadingSlashes) else state
}

private fun isSafePercentSliceSlow(s: String, start: Int, end: Int, maxLeadingSlashes: Int): Int {
    var unsafe = false
    var atStart = true
    var leadingSlashes = 0
    var segState = 0
    var hasPercent = false
    var i = start
    while (i < end && !unsafe) {
        var ch = s[i]
        var step = 1
        if (ch == '%') {
            hasPercent = true
            val decoded = parsePercentByteAt(s, i, end)
            if (decoded >= 0) {
                ch = decoded.toChar()
                step = PERCENT_TOKEN_LENGTH
            }
        }
        if (ch == '/') {
            if (atStart) {
                leadingSlashes++
                unsafe = leadingSlashes > maxLeadingSlashes
            } else {
                unsafe = segState == 2
            }
            segState = 0
        } else {
            atStart = false
            unsafe = ch == '\\' || ch == '\u0000'
            segState = if (ch == '.' && segState < 2) segState + 1 else SEG_OTHER
        }
        i += step
    }
    return if (unsafe || segState == 2) -1 else if (hasPercent) 1 else 0
}

private fun hasComposeSegmentInSlice(
    s: String,
    start: Int,
    end: Int,
    safety: Int,
    allowEntryPrefix: Boolean = false,
): Boolean {
    val seg = ComposeResourceUriPatterns.COMPOSE_RESOURCES_PATH_SEGMENT
    val prefix = ComposeResourceUriPatterns.COMPOSE_RESOURCES_PREFIX
    val segIdx = s.indexOf(seg, startIndex = start)
    val literalHit =
        (segIdx >= start && segIdx + seg.length <= end) ||
            (allowEntryPrefix &&
                end - start >= prefix.length &&
                s.startsWith(prefix, startIndex = start))
    val decodedHit =
        !literalHit &&
            safety > 0 &&
            s.indexOf("composeResources", startIndex = start) in start until end &&
            decodePercentEncodedSlice(s, start, end).let { decoded ->
                decoded.contains(seg) || (allowEntryPrefix && decoded.startsWith(prefix))
            }
    return literalHit || decodedHit
}

internal fun decodePercentEncodedSlice(input: String, start: Int, end: Int): String {
    val firstPercent = input.indexOf('%', startIndex = start)
    if (firstPercent !in start until end) {
        return input.substring(start, end)
    }
    val out = StringBuilder(end - start)
    var utf8Buf: ByteArray? = null
    var utf8Count = 0
    var plainStart = start
    var i = firstPercent
    while (i in start until end) {
        val b = parsePercentByteAt(input, i, end)
        if (plainStart < i) {
            if (utf8Count > 0) {
                out.append(utf8Buf!!.decodeToString(0, utf8Count, false))
                utf8Count = 0
            }
            out.append(input, plainStart, i)
            plainStart = i
        }
        if (b >= UTF8_MULTIBYTE_THRESHOLD) {
            val buf = utf8Buf ?: ByteArray(end - i).also { utf8Buf = it }
            buf[utf8Count++] = b.toByte()
            i += PERCENT_TOKEN_LENGTH
            plainStart = i
        } else if (b >= 0) {
            if (utf8Count > 0) {
                out.append(utf8Buf!!.decodeToString(0, utf8Count, false))
                utf8Count = 0
            }
            out.append(b.toChar())
            i += PERCENT_TOKEN_LENGTH
            plainStart = i
        } else {
            i++
        }
        i = input.indexOf('%', i)
    }
    if (utf8Count > 0) {
        out.append(utf8Buf!!.decodeToString(0, utf8Count, false))
    }
    if (plainStart < end) out.append(input, plainStart, end)
    return out.toString()
}

private fun parsePercentByteAt(s: String, index: Int, end: Int): Int {
    var result = -1
    if (index + 2 < end && s[index] == '%') {
        var acc = 0
        var ok = true
        for (offset in 1..2) {
            val ch = s[index + offset]
            val nibble =
                when (ch) {
                    in '0'..'9' -> ch - '0'
                    in 'a'..'f' -> ch - 'a' + HEX_ALPHA_OFFSET
                    in 'A'..'F' -> ch - 'A' + HEX_ALPHA_OFFSET
                    else -> -1
                }
            if (nibble < 0) ok = false else acc = (acc shl HEX_NIBBLE_BITS) or nibble
        }
        if (ok) result = acc
    }
    return result
}
