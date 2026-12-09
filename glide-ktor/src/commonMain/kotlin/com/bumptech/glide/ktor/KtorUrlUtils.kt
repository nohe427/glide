package com.bumptech.glide.ktor

import com.bumptech.glide.core.load.CoreHttpException
import com.bumptech.glide.core.load.data.HttpRedirectPolicy
import io.ktor.http.Url

/** Pure multiplatform URL canonicalization, RFC 3986 redirect resolution, and header utilities. */
internal object KtorUrlUtils {
    /**
     * Canonicalizes [rawUrl] for request coalescing and redirect loop comparison by lowercasing the
     * scheme and host and stripping default ports (`http:80`, `https:443`), while preserving path,
     * query, userinfo, and fragment verbatim.
     */
    @Suppress("ReturnCount")
    fun normalizeUrl(rawUrl: String): String {
        val info = FastHttpUrlSupport.packFastHttpAuthority(rawUrl)
        if (
            info >= 0L &&
                FastHttpUrlSupport.isCleanFastPathSuffix(
                    rawUrl,
                    FastHttpUrlSupport.unpackAuthorityEnd(info),
                )
        ) {
            return if ((info and FLAG_NEEDS_REWRITE) == 0L) {
                rawUrl
            } else {
                FastHttpUrlSupport.buildNormalizedFastHttpUrl(rawUrl, info)
            }
        }
        return FastHttpUrlSupport.normalizeUrlSlow(rawUrl)
    }

    /**
     * Extracts the normalized `(scheme, host, port)` origin from Ktor's parsed [url], or returns
     * `null` if [url] has an empty host.
     */
    fun parseKtorOrigin(url: Url): HttpRedirectPolicy.ParsedOrigin? {
        val host = normalizeHost(url.host)
        if (host.isEmpty()) {
            return null
        }
        return HttpRedirectPolicy.ParsedOrigin(
            scheme = url.protocol.name.lowercase(),
            host = host,
            port = url.port,
        )
    }

    /**
     * Parses [rawUrl]'s `(scheme, host, port)` origin only when the authority contains no
     * backslashes and both [HttpRedirectPolicy.parseOrigin] and Ktor's [Url] parser agree on the
     * resulting origin.
     */
    @Suppress("ReturnCount")
    fun parseKtorOrigin(rawUrl: String): HttpRedirectPolicy.ParsedOrigin? {
        val info = FastHttpUrlSupport.packFastHttpAuthority(rawUrl)
        if (FastHttpUrlSupport.hasCleanFastOrigin(rawUrl, info)) {
            val isHttps = (info and FLAG_HTTPS) != 0L
            val hostStart = if (isHttps) HTTPS_PREFIX_LEN else HTTP_PREFIX_LEN
            val hostEnd = FastHttpUrlSupport.unpackHostEnd(info)
            val rawHost = rawUrl.substring(hostStart, hostEnd)
            val host = if ((info and FLAG_HAS_UPPERCASE) != 0L) rawHost.lowercase() else rawHost
            return HttpRedirectPolicy.ParsedOrigin(
                scheme = if (isHttps) SCHEME_HTTPS else SCHEME_HTTP,
                host = host,
                port = (info and PORT_MASK).toInt(),
            )
        }
        return FastHttpUrlSupport.parseKtorOriginSlow(rawUrl)
    }

    /**
     * Returns `true` if [urlA] and [urlB] share the same validated `(scheme, host, port)` origin
     * according to both [HttpRedirectPolicy.parseOrigin] and Ktor's [Url] parser.
     */
    @Suppress("ReturnCount")
    fun isSameOrigin(urlA: String, urlB: String): Boolean {
        val infoA = FastHttpUrlSupport.packFastHttpAuthority(urlA)
        val infoB = FastHttpUrlSupport.packFastHttpAuthority(urlB)
        if (
            FastHttpUrlSupport.hasCleanFastOrigin(urlA, infoA) &&
                FastHttpUrlSupport.hasCleanFastOrigin(urlB, infoB)
        ) {
            val isHttpsA = (infoA and FLAG_HTTPS) != 0L
            val isHttpsB = (infoB and FLAG_HTTPS) != 0L
            if (
                isHttpsA != isHttpsB ||
                    (infoA and PORT_MASK).toInt() != (infoB and PORT_MASK).toInt()
            ) {
                return false
            }
            val hostStart = if (isHttpsA) HTTPS_PREFIX_LEN else HTTP_PREFIX_LEN
            val hostLenA = FastHttpUrlSupport.unpackHostEnd(infoA) - hostStart
            val hostLenB = FastHttpUrlSupport.unpackHostEnd(infoB) - hostStart
            return hostLenA == hostLenB &&
                urlA.regionMatches(hostStart, urlB, hostStart, hostLenA, ignoreCase = true)
        }
        val originA = parseKtorOrigin(urlA)
        val originB = parseKtorOrigin(urlB)
        return originA != null && originA == originB
    }

    /**
     * Returns [name] trimmed and lowercased, returning [name] directly with zero allocations when
     * it is already trimmed lowercase ASCII.
     */
    internal fun normalizeHeaderName(name: String): String {
        for (i in 0 until name.length) {
            val ch = name[i]
            if (ch !in '!'..'~' || ch in 'A'..'Z') {
                return name.trim().lowercase()
            }
        }
        return name
    }

    /**
     * Merges [defaultHeaders] and [urlHeaders], letting [urlHeaders] override matching header names
     * in [defaultHeaders] case-insensitively while preserving deterministic ordering.
     */
    fun mergeHeaders(
        defaultHeaders: Map<String, String>,
        urlHeaders: Map<String, String>,
    ): Map<String, String> =
        when {
            defaultHeaders.isEmpty() -> urlHeaders
            urlHeaders.isEmpty() -> defaultHeaders
            urlHeaders.size <= SMALL_HEADER_MAP_THRESHOLD ->
                FastHeaderMergeSupport.mergeLinear(defaultHeaders, urlHeaders)
            else -> FastHeaderMergeSupport.mergeHashed(defaultHeaders, urlHeaders)
        }

    /**
     * Validates that [rawUrl] is an absolute `http` or `https` URL whose authority contains no
     * backslashes or control characters and whose parsed origin matches between
     * [HttpRedirectPolicy.parseOrigin] and Ktor's [Url].
     */
    @Suppress("ThrowsCount", "TooGenericExceptionCaught")
    fun validateHttpUrl(rawUrl: String, diagnosticLocation: String, statusCode: Int): String {
        val policyOrigin =
            parseValidatedHttpPolicyOrigin(rawUrl)
                ?: throw CoreHttpException("Bad redirect url: $diagnosticLocation", statusCode)
        val parsed =
            try {
                Url(rawUrl)
            } catch (e: Exception) {
                throw CoreHttpException("Bad redirect url: $diagnosticLocation", statusCode, e)
            }
        if (parseKtorOrigin(parsed) != policyOrigin) {
            throw CoreHttpException("Bad redirect url: $diagnosticLocation", statusCode)
        }
        return rawUrl
    }

    /**
     * Resolves an HTTP `Location` header value [location] against [currentUrl] according to RFC
     * 3986, rejecting blank, whitespace-containing, malformed, or non-`http`/`https` targets.
     */
    @Suppress("ReturnCount", "ThrowsCount")
    fun resolveRedirectUrl(currentUrl: String, location: String?, statusCode: Int): String {
        if (location.isNullOrBlank()) {
            throw CoreHttpException("Received empty or null redirect url", statusCode)
        }
        val trimmed = location.trim()
        if (trimmed.any { it <= ' ' }) {
            throw CoreHttpException("Bad redirect url: $location", statusCode)
        }

        val schemeColonIndex = findSchemeDelimiterIndex(trimmed)
        if (schemeColonIndex == 0) {
            throw CoreHttpException("Bad redirect url: $location", statusCode)
        }
        if (schemeColonIndex > 0) {
            return resolveAbsoluteRedirect(trimmed, schemeColonIndex, location, statusCode)
        }
        if (trimmed.startsWith("//")) {
            val baseOrigin =
                parseValidatedHttpPolicyOrigin(currentUrl)
                    ?: throw CoreHttpException("Bad redirect url: $location", statusCode)
            val candidate = "${baseOrigin.scheme}:$trimmed"
            return validateHttpUrl(candidate, location, statusCode)
        }
        val resolved =
            RelativeRedirectSupport.resolveRelativeReference(
                currentUrl,
                trimmed,
                location,
                statusCode,
            )
        return validateHttpUrl(resolved, location, statusCode)
    }

    private fun resolveAbsoluteRedirect(
        trimmed: String,
        schemeColonIndex: Int,
        rawLocation: String,
        statusCode: Int,
    ): String {
        val scheme = trimmed.substring(0, schemeColonIndex).lowercase()
        val hasAuthority =
            trimmed.length >= schemeColonIndex + SCHEME_SEPARATOR_LENGTH &&
                trimmed.regionMatches(
                    schemeColonIndex,
                    SCHEME_SEPARATOR,
                    0,
                    SCHEME_SEPARATOR_LENGTH,
                )
        if (!isValidScheme(scheme) || !hasAuthority) {
            throw CoreHttpException("Bad redirect url: $rawLocation", statusCode)
        }
        if (scheme != "http" && scheme != "https") {
            throw CoreHttpException("Unsupported redirect scheme: $scheme", statusCode)
        }
        return validateHttpUrl(trimmed, rawLocation, statusCode)
    }

    /**
     * Normalizes dot segments in [path] according to RFC 3986 Section 5.2.4 while preserving
     * interior empty segments (`//`).
     */
    internal fun removeDotSegments(path: String): String {
        if (!Rfc3986DotSegments.hasDotSegment(path, 0, path.length)) {
            return path
        }
        return buildString(path.length) {
            Rfc3986DotSegments.appendRemoveDotSegments(this, path, 0, path.length)
        }
    }
}

private const val SCHEME_SEPARATOR = "://"
private const val SCHEME_SEPARATOR_LENGTH = 3
private const val SCHEME_HTTP = "http"
private const val SCHEME_HTTPS = "https"
private const val HTTP_SCHEME_LEN = 4
private const val HTTPS_SCHEME_LEN = 5
private const val HTTP_PREFIX_LEN = HTTP_SCHEME_LEN + SCHEME_SEPARATOR_LENGTH
private const val HTTPS_PREFIX_LEN = HTTPS_SCHEME_LEN + SCHEME_SEPARATOR_LENGTH
private const val DEFAULT_HTTP_PORT = 80
private const val DEFAULT_HTTPS_PORT = 443
private const val MAX_PORT = 65535
private const val DECIMAL_BASE = 10
private const val MAX_FAST_URL_LENGTH = 0xFFFFF
private const val SMALL_HEADER_MAP_THRESHOLD = 4
private const val SLASH_DOUBLE_DOT_LEN = 3
private const val DOUBLE_DOT_PREFIX_LEN = 3
private const val ASCII_CASE_OFFSET = 32
private const val ASCII_BOUND = '\u007f'
private const val PORT_MASK = 0xFFFFL
private const val LEN_MASK = 0xFFFFFL
private const val HOST_END_SHIFT = 16
private const val AUTHORITY_END_SHIFT = 36
private const val FLAG_HTTPS = 1L shl 56
private const val FLAG_HAS_UPPERCASE = 1L shl 57
private const val FLAG_NEEDS_REWRITE = 1L shl 58

private object FastHttpUrlSupport {
    fun unpackHostEnd(info: Long): Int = ((info ushr HOST_END_SHIFT) and LEN_MASK).toInt()

    fun unpackAuthorityEnd(info: Long): Int = ((info ushr AUTHORITY_END_SHIFT) and LEN_MASK).toInt()

    fun hasCleanFastOrigin(url: String, info: Long): Boolean =
        info >= 0L && url.indexOf('%', unpackAuthorityEnd(info)) < 0

    @Suppress("ReturnCount")
    fun packFastHttpAuthority(url: String): Long {
        val authorityStart = detectFastHttpSchemePrefixLength(url)
        if (authorityStart < 0) {
            return -1L
        }
        val isHttps = authorityStart == HTTPS_PREFIX_LEN
        val authorityEnd = FastUrlCharSupport.findFastAuthorityEnd(url, authorityStart)
        if (authorityEnd <= authorityStart) {
            return -1L
        }
        val colonIndex = FastUrlCharSupport.findColonIndex(url, authorityStart, authorityEnd)
        val hostEnd = if (colonIndex >= 0) colonIndex else authorityEnd
        if (hostEnd == authorityStart) {
            return -1L
        }
        val defaultPort = if (isHttps) DEFAULT_HTTPS_PORT else DEFAULT_HTTP_PORT
        val effectivePort =
            if (colonIndex >= 0) {
                FastUrlCharSupport.parsePositiveFastPort(url, colonIndex + 1, authorityEnd)
            } else {
                defaultPort
            }
        if (effectivePort < 0) {
            return -1L
        }
        val hasUppercase =
            FastUrlCharSupport.hasUppercase(
                url,
                0,
                if (isHttps) HTTPS_SCHEME_LEN else HTTP_SCHEME_LEN,
            ) || FastUrlCharSupport.hasUppercase(url, authorityStart, hostEnd)
        val needsRewrite = hasUppercase || (colonIndex >= 0 && effectivePort == defaultPort)
        return packAuthorityBits(
            effectivePort = effectivePort,
            hostEnd = hostEnd,
            authorityEnd = authorityEnd,
            isHttps = isHttps,
            hasUppercase = hasUppercase,
            needsRewrite = needsRewrite,
        )
    }

    @Suppress("LongParameterList")
    private fun packAuthorityBits(
        effectivePort: Int,
        hostEnd: Int,
        authorityEnd: Int,
        isHttps: Boolean,
        hasUppercase: Boolean,
        needsRewrite: Boolean,
    ): Long {
        var packed =
            effectivePort.toLong() or
                (hostEnd.toLong() shl HOST_END_SHIFT) or
                (authorityEnd.toLong() shl AUTHORITY_END_SHIFT)
        if (isHttps) packed = packed or FLAG_HTTPS
        if (hasUppercase) packed = packed or FLAG_HAS_UPPERCASE
        if (needsRewrite) packed = packed or FLAG_NEEDS_REWRITE
        return packed
    }

    @Suppress("ReturnCount")
    fun isCleanFastPathSuffix(url: String, authorityEnd: Int): Boolean {
        val len = url.length
        if (authorityEnd == len) {
            return true
        }
        for (i in authorityEnd until len) {
            val ch = url[i]
            if (ch !in '!'..'~' || FastUrlCharSupport.isKtorRewrittenUrlChar(ch)) {
                return false
            }
            if (ch == '#' && i == len - 1) {
                return false
            }
            if (ch == '?' && i + 1 < len && url[i + 1] == '#') {
                return false
            }
        }
        return true
    }

    fun buildNormalizedFastHttpUrl(rawUrl: String, info: Long): String {
        val isHttps = (info and FLAG_HTTPS) != 0L
        val hostStart = if (isHttps) HTTPS_PREFIX_LEN else HTTP_PREFIX_LEN
        val hostEnd = unpackHostEnd(info)
        val authorityEnd = unpackAuthorityEnd(info)
        val port = (info and PORT_MASK).toInt()
        val defaultPort = if (isHttps) DEFAULT_HTTPS_PORT else DEFAULT_HTTP_PORT
        val keepPort = hostEnd < authorityEnd && port != defaultPort
        return buildString(rawUrl.length) {
            append(if (isHttps) SCHEME_HTTPS else SCHEME_HTTP)
            append(SCHEME_SEPARATOR)
            for (i in hostStart until hostEnd) {
                append(FastUrlCharSupport.asciiLower(rawUrl[i]))
            }
            if (keepPort) {
                append(rawUrl, hostEnd, authorityEnd)
            }
            append(rawUrl, authorityEnd, rawUrl.length)
        }
    }

    @Suppress("ReturnCount", "TooGenericExceptionCaught")
    fun normalizeUrlSlow(rawUrl: String): String {
        if (hasBackslashInAuthority(rawUrl) || HttpRedirectPolicy.parseOrigin(rawUrl) == null) {
            return rawUrl
        }
        val parsed =
            try {
                Url(rawUrl)
            } catch (_: Exception) {
                return rawUrl
            }
        val scheme = normalizeAsciiLower(parsed.protocol.name)
        val host = normalizeHost(parsed.host)
        val urlString = parsed.toString()
        val hashIndex = urlString.indexOf('#')
        val queryBound = if (hashIndex >= 0) hashIndex else urlString.length
        val questionIndex = urlString.indexOf('?')
        val hasQuery = questionIndex in 0 until queryBound
        return buildString(rawUrl.length) {
            append(scheme)
            append(SCHEME_SEPARATOR)
            appendUserInfo(this, parsed)
            append(host)
            if (parsed.port != parsed.protocol.defaultPort) {
                append(':')
                append(parsed.port)
            }
            append(parsed.encodedPath)
            if (hasQuery) {
                append(urlString, questionIndex, queryBound)
            } else if (parsed.trailingQuery) {
                append('?')
            }
            if (parsed.fragment.isNotEmpty()) {
                append('#')
                append(parsed.fragment)
            }
        }
    }

    @Suppress("ReturnCount", "TooGenericExceptionCaught")
    fun parseKtorOriginSlow(rawUrl: String): HttpRedirectPolicy.ParsedOrigin? {
        if (hasBackslashInAuthority(rawUrl)) {
            return null
        }
        val policyOrigin = HttpRedirectPolicy.parseOrigin(rawUrl) ?: return null
        val parsed =
            try {
                Url(rawUrl)
            } catch (_: Exception) {
                return null
            }
        val ktorOrigin = KtorUrlUtils.parseKtorOrigin(parsed) ?: return null
        return if (ktorOrigin == policyOrigin) ktorOrigin else null
    }

    private fun detectFastHttpSchemePrefixLength(url: String): Int {
        val len = url.length
        var prefixLen = -1
        if (
            len > HTTP_PREFIX_LEN &&
                len <= MAX_FAST_URL_LENGTH &&
                FastUrlCharSupport.matchesHttpPrefix(url)
        ) {
            prefixLen =
                when {
                    FastUrlCharSupport.isSchemeSeparatorAt(url, HTTP_SCHEME_LEN) -> HTTP_PREFIX_LEN
                    len > HTTPS_PREFIX_LEN &&
                        FastUrlCharSupport.isAsciiCharEqualIgnoreCase(url[HTTP_SCHEME_LEN], 's') &&
                        FastUrlCharSupport.isSchemeSeparatorAt(url, HTTPS_SCHEME_LEN) ->
                        HTTPS_PREFIX_LEN
                    else -> -1
                }
        }
        return prefixLen
    }
}

private object FastUrlCharSupport {
    fun asciiLower(ch: Char): Char =
        if (ch in 'A'..'Z') (ch.code + ASCII_CASE_OFFSET).toChar() else ch

    fun isAsciiCharEqualIgnoreCase(a: Char, lowerTarget: Char): Boolean =
        a == lowerTarget || (a in 'A'..'Z' && (a.code + ASCII_CASE_OFFSET).toChar() == lowerTarget)

    fun matchesHttpPrefix(url: String): Boolean {
        for (i in 0 until HTTP_SCHEME_LEN) {
            if (!isAsciiCharEqualIgnoreCase(url[i], SCHEME_HTTP[i])) {
                return false
            }
        }
        return true
    }

    fun hasUppercase(url: String, start: Int, end: Int): Boolean {
        for (i in start until end) {
            if (url[i] in 'A'..'Z') {
                return true
            }
        }
        return false
    }

    @Suppress("ReturnCount")
    fun findFastAuthorityEnd(url: String, start: Int): Int {
        var index = start
        val len = url.length
        while (index < len) {
            val ch = url[index]
            if (ch == '/' || ch == '?' || ch == '#') {
                return index
            }
            if (isDisallowedAuthorityChar(ch)) {
                return -1
            }
            index++
        }
        return len
    }

    fun findColonIndex(url: String, start: Int, end: Int): Int {
        for (i in start until end) {
            if (url[i] == ':') {
                return i
            }
        }
        return -1
    }

    fun isSchemeSeparatorAt(url: String, index: Int): Boolean =
        url[index] == ':' && url[index + 1] == '/' && url[index + 2] == '/'

    fun isDisallowedAuthorityChar(ch: Char): Boolean =
        ch <= ' ' ||
            ch >= ASCII_BOUND ||
            when (ch) {
                '\\',
                '@',
                '[',
                ']' -> true
                else -> false
            }

    @Suppress("ReturnCount")
    fun parsePositiveFastPort(url: String, start: Int, end: Int): Int {
        if (start >= end || url[start] == '0') {
            return -1
        }
        var port = 0
        for (i in start until end) {
            val ch = url[i]
            if (ch !in '0'..'9') {
                return -1
            }
            port = port * DECIMAL_BASE + (ch - '0')
            if (port > MAX_PORT) {
                return -1
            }
        }
        return port
    }

    fun isKtorRewrittenUrlChar(ch: Char): Boolean =
        when (ch) {
            '"',
            '%',
            '<',
            '>',
            '[',
            '\\',
            ']',
            '^',
            '`',
            '{',
            '|',
            '}' -> true
            else -> false
        }
}

private object FastHeaderMergeSupport {
    fun mergeLinear(
        defaultHeaders: Map<String, String>,
        urlHeaders: Map<String, String>,
    ): Map<String, String> {
        val merged = LinkedHashMap<String, String>(defaultHeaders.size + urlHeaders.size)
        for ((name, value) in defaultHeaders) {
            if (!containsHeaderIgnoreCase(urlHeaders, name)) {
                merged[name] = value
            }
        }
        for ((name, value) in urlHeaders) {
            merged[name] = value
        }
        return merged
    }

    fun mergeHashed(
        defaultHeaders: Map<String, String>,
        urlHeaders: Map<String, String>,
    ): Map<String, String> {
        val merged = LinkedHashMap<String, String>(defaultHeaders.size + urlHeaders.size)
        val overriddenNames = HashSet<String>(urlHeaders.size)
        for (name in urlHeaders.keys) {
            overriddenNames.add(KtorUrlUtils.normalizeHeaderName(name))
        }
        for ((name, value) in defaultHeaders) {
            if (KtorUrlUtils.normalizeHeaderName(name) !in overriddenNames) {
                merged[name] = value
            }
        }
        for ((name, value) in urlHeaders) {
            merged[name] = value
        }
        return merged
    }

    private fun containsHeaderIgnoreCase(
        headers: Map<String, String>,
        targetName: String,
    ): Boolean =
        headers.containsKey(targetName) ||
            headers.keys.any { candidate -> equalsTrimmedIgnoreCase(targetName, candidate) }

    @Suppress("ReturnCount")
    private fun equalsTrimmedIgnoreCase(a: String, b: String): Boolean {
        if (a == b) {
            return true
        }
        val aStart = trimmedStart(a)
        val aEnd = trimmedEnd(a, aStart)
        val bStart = trimmedStart(b)
        val bEnd = trimmedEnd(b, bStart)
        val len = aEnd - aStart
        return len == bEnd - bStart && slicesEqualIgnoreCase(a, aStart, b, bStart, len)
    }

    private fun trimmedStart(s: String): Int {
        var start = 0
        while (start < s.length && s[start].isWhitespace()) start++
        return start
    }

    private fun trimmedEnd(s: String, start: Int): Int {
        var end = s.length
        while (end > start && s[end - 1].isWhitespace()) end--
        return end
    }

    @Suppress("ReturnCount")
    private fun slicesEqualIgnoreCase(
        a: String,
        aStart: Int,
        b: String,
        bStart: Int,
        len: Int,
    ): Boolean {
        for (i in 0 until len) {
            val ca = a[aStart + i]
            val cb = b[bStart + i]
            if (ca != cb) {
                if (ca >= ASCII_BOUND || cb >= ASCII_BOUND) {
                    return a.substring(aStart, aStart + len).lowercase() ==
                        b.substring(bStart, bStart + len).lowercase()
                }
                if (FastUrlCharSupport.asciiLower(ca) != FastUrlCharSupport.asciiLower(cb)) {
                    return false
                }
            }
        }
        return true
    }
}

private object RelativeRedirectSupport {
    fun resolveRelativeReference(
        currentUrl: String,
        reference: String,
        rawLocation: String,
        statusCode: Int,
    ): String {
        val authorityEnd = resolveBaseAuthorityEnd(currentUrl, rawLocation, statusCode)
        val baseHashIndex = currentUrl.indexOf('#', authorityEnd)
        val baseNoFragEnd = if (baseHashIndex >= 0) baseHashIndex else currentUrl.length
        val baseQueryIndex = indexOfCharInRange(currentUrl, '?', authorityEnd, baseNoFragEnd)
        val basePathEnd = if (baseQueryIndex >= 0) baseQueryIndex else baseNoFragEnd

        val refHashIndex = reference.indexOf('#')
        val refNoFragEnd = if (refHashIndex >= 0) refHashIndex else reference.length
        val refQueryIndex = indexOfCharInRange(reference, '?', 0, refNoFragEnd)
        val refPathEnd = if (refQueryIndex >= 0) refQueryIndex else refNoFragEnd

        if (refPathEnd == 0) {
            return buildString(authorityEnd + (basePathEnd - authorityEnd) + reference.length + 1) {
                append(currentUrl, 0, authorityEnd)
                if (basePathEnd > authorityEnd) {
                    append(currentUrl, authorityEnd, basePathEnd)
                } else {
                    append('/')
                }
                if (refQueryIndex >= 0) {
                    append(reference, refQueryIndex, refNoFragEnd)
                } else if (baseQueryIndex >= 0) {
                    append(currentUrl, baseQueryIndex, baseNoFragEnd)
                }
                if (refHashIndex >= 0) {
                    append(reference, refHashIndex, reference.length)
                }
            }
        }

        return buildResolvedRelativePathUrl(
            currentUrl = currentUrl,
            authorityEnd = authorityEnd,
            basePathEnd = basePathEnd,
            reference = reference,
            refPathEnd = refPathEnd,
            refQueryIndex = refQueryIndex,
            refNoFragEnd = refNoFragEnd,
            refHashIndex = refHashIndex,
        )
    }

    private fun resolveBaseAuthorityEnd(
        currentUrl: String,
        rawLocation: String,
        statusCode: Int,
    ): Int {
        val fastInfo = FastHttpUrlSupport.packFastHttpAuthority(currentUrl)
        if (fastInfo >= 0L) {
            val authorityEnd = FastHttpUrlSupport.unpackAuthorityEnd(fastInfo)
            if (!hasControlChars(currentUrl, authorityEnd)) {
                return authorityEnd
            }
            throw CoreHttpException("Bad redirect url: $rawLocation", statusCode)
        }
        val baseOrigin = parseValidatedHttpPolicyOrigin(currentUrl)
        val schemeEnd = currentUrl.indexOf(SCHEME_SEPARATOR)
        val authorityStart = schemeEnd + SCHEME_SEPARATOR_LENGTH
        val authorityEnd = if (schemeEnd > 0) findAuthorityEnd(currentUrl, authorityStart) else -1
        if (baseOrigin == null || authorityEnd <= authorityStart) {
            throw CoreHttpException("Bad redirect url: $rawLocation", statusCode)
        }
        return authorityEnd
    }

    @Suppress("LongParameterList")
    private fun buildResolvedRelativePathUrl(
        currentUrl: String,
        authorityEnd: Int,
        basePathEnd: Int,
        reference: String,
        refPathEnd: Int,
        refQueryIndex: Int,
        refNoFragEnd: Int,
        refHashIndex: Int,
    ): String {
        val estimatedLength = authorityEnd + (basePathEnd - authorityEnd) + reference.length + 1
        return buildString(estimatedLength) {
            append(currentUrl, 0, authorityEnd)
            if (reference[0] == '/') {
                if (Rfc3986DotSegments.hasDotSegment(reference, 0, refPathEnd)) {
                    Rfc3986DotSegments.appendRemoveDotSegments(this, reference, 0, refPathEnd)
                } else {
                    append(reference, 0, refPathEnd)
                }
            } else {
                appendMergedRelativePath(
                    output = this,
                    currentUrl = currentUrl,
                    authorityEnd = authorityEnd,
                    basePathEnd = basePathEnd,
                    reference = reference,
                    refPathEnd = refPathEnd,
                )
            }
            if (refQueryIndex >= 0) {
                append(reference, refQueryIndex, refNoFragEnd)
            }
            if (refHashIndex >= 0) {
                append(reference, refHashIndex, reference.length)
            }
        }
    }

    @Suppress("LongParameterList")
    private fun appendMergedRelativePath(
        output: StringBuilder,
        currentUrl: String,
        authorityEnd: Int,
        basePathEnd: Int,
        reference: String,
        refPathEnd: Int,
    ) {
        val basePrefixEnd = findRelativeBasePrefixEnd(currentUrl, authorityEnd, basePathEnd)
        val baseHasDots =
            basePrefixEnd > authorityEnd &&
                Rfc3986DotSegments.hasDotSegment(currentUrl, authorityEnd, basePrefixEnd)
        if (!baseHasDots && !Rfc3986DotSegments.hasDotSegment(reference, 0, refPathEnd)) {
            if (basePrefixEnd > authorityEnd) {
                output.append(currentUrl, authorityEnd, basePrefixEnd)
            } else {
                output.append('/')
            }
            output.append(reference, 0, refPathEnd)
            return
        }
        val merged =
            buildMergedRelativePath(
                currentUrl = currentUrl,
                authorityEnd = authorityEnd,
                basePrefixEnd = basePrefixEnd,
                reference = reference,
                refPathEnd = refPathEnd,
            )
        Rfc3986DotSegments.appendRemoveDotSegments(output, merged, 0, merged.length)
    }

    private fun indexOfCharInRange(value: String, target: Char, start: Int, end: Int): Int {
        val index = value.indexOf(target, start)
        return if (index in start until end) index else -1
    }

    private fun findRelativeBasePrefixEnd(
        currentUrl: String,
        authorityEnd: Int,
        basePathEnd: Int,
    ): Int {
        for (i in basePathEnd - 1 downTo authorityEnd) {
            if (currentUrl[i] == '/') {
                return i + 1
            }
        }
        return authorityEnd
    }

    private fun buildMergedRelativePath(
        currentUrl: String,
        authorityEnd: Int,
        basePrefixEnd: Int,
        reference: String,
        refPathEnd: Int,
    ): String =
        buildString((basePrefixEnd - authorityEnd).coerceAtLeast(1) + refPathEnd) {
            if (basePrefixEnd > authorityEnd) {
                append(currentUrl, authorityEnd, basePrefixEnd)
            } else {
                append('/')
            }
            append(reference, 0, refPathEnd)
        }
}

/** RFC 3986 Section 5.2.4 dot-segment normalization preserving interior empty segments. */
private object Rfc3986DotSegments {
    fun hasDotSegment(path: String, start: Int, end: Int): Boolean {
        var dotIndex = path.indexOf('.', start)
        while (dotIndex in 0 until end) {
            if (isDotSegmentAt(path, dotIndex, start, end)) {
                return true
            }
            dotIndex = path.indexOf('.', dotIndex + 1)
        }
        return false
    }

    fun appendRemoveDotSegments(output: StringBuilder, path: String, start: Int, end: Int) {
        val pathStart = output.length
        var pos = start
        while (pos < end) {
            val nextPos = tryConsumeDotSegment(output, pathStart, path, pos, end)
            if (nextPos >= 0) {
                pos = nextPos
            } else {
                val scanStart = if (path[pos] == '/') pos + 1 else pos
                val segEnd = findNextSlash(path, scanStart, end)
                output.append(path, pos, segEnd)
                pos = segEnd
            }
        }
    }

    private fun isDotSegmentAt(path: String, dotIndex: Int, start: Int, end: Int): Boolean {
        if (dotIndex > start && path[dotIndex - 1] != '/') {
            return false
        }
        val next = dotIndex + 1
        return when {
            next == end || path[next] == '/' -> true
            path[next] == '.' -> dotIndex + 2 == end || path[dotIndex + 2] == '/'
            else -> false
        }
    }

    @Suppress("ReturnCount")
    private fun tryConsumeDotSegment(
        output: StringBuilder,
        pathStart: Int,
        path: String,
        pos: Int,
        end: Int,
    ): Int {
        val ch = path[pos]
        if (ch == '.') {
            return tryConsumeLeadingDotSegment(path, pos, end)
        }
        if (ch != '/' || pos + 1 >= end || path[pos + 1] != '.') {
            return -1
        }
        val afterDot = pos + 2
        if (afterDot == end) {
            output.append('/')
            return end
        }
        if (path[afterDot] == '/') {
            return afterDot
        }
        if (path[afterDot] == '.') {
            val afterDoubleDot = pos + SLASH_DOUBLE_DOT_LEN
            if (afterDoubleDot == end) {
                popLastOutputSegment(output, pathStart)
                output.append('/')
                return end
            }
            if (path[afterDoubleDot] == '/') {
                popLastOutputSegment(output, pathStart)
                return afterDoubleDot
            }
        }
        return -1
    }

    @Suppress("ReturnCount")
    private fun tryConsumeLeadingDotSegment(path: String, pos: Int, end: Int): Int {
        if (pos + 1 == end) {
            return end
        }
        if (path[pos + 1] == '/') {
            return pos + 2
        }
        if (path[pos + 1] == '.') {
            if (pos + 2 == end) {
                return end
            }
            if (path[pos + 2] == '/') {
                return pos + DOUBLE_DOT_PREFIX_LEN
            }
        }
        return -1
    }

    private fun popLastOutputSegment(output: StringBuilder, pathStart: Int) {
        var cut = output.length - 1
        while (cut >= pathStart && output[cut] != '/') {
            cut--
        }
        val newLen = if (cut >= pathStart) cut else pathStart
        output.deleteRange(newLen, output.length)
    }

    private fun findNextSlash(s: String, start: Int, end: Int): Int {
        val slash = s.indexOf('/', start)
        return if (slash in start until end) slash else end
    }
}

private fun hasControlChars(value: String, startIndex: Int = 0): Boolean {
    for (i in startIndex until value.length) {
        val ch = value[i]
        if (ch < ' ' || ch in '\u007f'..'\u009f') {
            return true
        }
    }
    return false
}

private fun parseValidatedHttpPolicyOrigin(rawUrl: String): HttpRedirectPolicy.ParsedOrigin? {
    if (hasControlChars(rawUrl) || hasBackslashInAuthority(rawUrl)) {
        return null
    }
    return HttpRedirectPolicy.parseOrigin(rawUrl)?.takeIf {
        it.scheme == "http" || it.scheme == "https"
    }
}

private fun normalizeAsciiLower(value: String): String =
    if (FastUrlCharSupport.hasUppercase(value, 0, value.length)) value.lowercase() else value

private fun normalizeHost(rawHost: String): String {
    val lowered = normalizeAsciiLower(rawHost)
    return if (lowered.contains(':') && !lowered.startsWith('[')) {
        "[$lowered]"
    } else {
        lowered
    }
}

private fun hasBackslashInAuthority(url: String): Boolean {
    val schemeEnd = url.indexOf(SCHEME_SEPARATOR)
    if (schemeEnd <= 0) {
        return false
    }
    val authorityStart = schemeEnd + SCHEME_SEPARATOR_LENGTH
    return findAuthorityEnd(url, authorityStart) < 0
}

private fun appendUserInfo(out: StringBuilder, parsed: Url) {
    val user = parsed.encodedUser ?: return
    out.append(user)
    val pass = parsed.encodedPassword
    if (pass != null) {
        out.append(':')
        out.append(pass)
    }
    out.append('@')
}

private fun findSchemeDelimiterIndex(value: String): Int {
    val firstDelimiter = value.indexOfFirst { it == ':' || it == '/' || it == '?' || it == '#' }
    return if (firstDelimiter >= 0 && value[firstDelimiter] == ':') firstDelimiter else -1
}

private fun findAuthorityEnd(url: String, start: Int): Int {
    var index = start
    var end = url.length
    while (index < url.length && end == url.length) {
        when (url[index]) {
            '/',
            '?',
            '#' -> end = index
            '\\' -> end = -1
            else -> index++
        }
    }
    return end
}

private fun isValidScheme(scheme: String): Boolean =
    scheme.isNotEmpty() &&
        scheme[0] in 'a'..'z' &&
        scheme.all { ch -> ch in 'a'..'z' || ch in '0'..'9' || ch == '+' || ch == '-' || ch == '.' }
