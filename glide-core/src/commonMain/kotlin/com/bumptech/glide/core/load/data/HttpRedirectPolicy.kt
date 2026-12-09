package com.bumptech.glide.core.load.data

/**
 * Pure multiplatform HTTP redirect policy enforcing Glide's redirect cap ([MAX_REDIRECTS] = 5),
 * redirect loop detection, and cross-origin sensitive header stripping (`Authorization`,
 * `Proxy-Authorization`, `Cookie`, `Cookie2`, case-insensitive).
 */
public object HttpRedirectPolicy {
    /** Maximum number of HTTP redirects followed before aborting. */
    public const val MAX_REDIRECTS: Int = 5

    private const val SCHEME_SEPARATOR = "://"
    private const val SCHEME_SEPARATOR_LENGTH = 3

    /** Parsed URL origin (`scheme`, lowercase `host`, and effective `port`). */
    public data class ParsedOrigin(
        public val scheme: String,
        public val host: String,
        public val port: Int,
    )

    /** Outcome of evaluating a single HTTP redirect step. */
    public sealed interface RedirectDecision {
        /** Follow the redirect using [headers] (sanitized if cross-origin). */
        public data class Follow(public val headers: Map<String, String>) : RedirectDecision

        /** Abort the redirect chain with a diagnostic [reason]. */
        public data class Abort(public val reason: String) : RedirectDecision
    }

    /**
     * Returns `true` if [headerName] is a credential or cookie header stripped on cross-origin
     * redirects (`Authorization`, `Proxy-Authorization`, `Cookie`, `Cookie2`, case-insensitive).
     */
    public fun isSensitiveHeader(headerName: String): Boolean =
        headerName.equals("Authorization", ignoreCase = true) ||
            headerName.equals("Proxy-Authorization", ignoreCase = true) ||
            headerName.equals("Cookie", ignoreCase = true) ||
            headerName.equals("Cookie2", ignoreCase = true)

    /**
     * Parses the origin (`scheme`, lowercase `host`, and effective `port`) from an absolute URL
     * string, or returns `null` if [url] is malformed or lacks a valid scheme/authority.
     *
     * Handles IPv6 bracketed literals (`http://[::1]:8080/path`), userinfo (`user:pass@host`),
     * case-insensitive schemes/hosts, and default ports (`http` -> `80`, `https` -> `443`).
     */
    @Suppress("ReturnCount")
    public fun parseOrigin(url: String): ParsedOrigin? {
        if (url.isEmpty()) {
            return null
        }
        val schemeEnd = url.indexOf(SCHEME_SEPARATOR)
        if (schemeEnd <= 0) {
            return null
        }
        val scheme = url.substring(0, schemeEnd).lowercase()
        if (!isValidScheme(scheme)) {
            return null
        }

        val authorityStart = schemeEnd + SCHEME_SEPARATOR_LENGTH
        val authorityEnd = findAuthorityEnd(url, authorityStart)
        if (authorityEnd <= authorityStart) {
            return null
        }

        val authority = url.substring(authorityStart, authorityEnd)
        if (authority.any(::isInvalidAuthorityChar)) {
            return null
        }
        val atIndex = authority.lastIndexOf('@')
        val hostPort = if (atIndex >= 0) authority.substring(atIndex + 1) else authority
        if (hostPort.isEmpty()) {
            return null
        }

        return parseHostAndPort(scheme, hostPort)
    }

    /**
     * Returns `true` if [urlA] and [urlB] share the same scheme (case-insensitive), host
     * (case-insensitive), and effective port (`80` for `http`, `443` for `https`).
     */
    public fun isSameOrigin(urlA: String, urlB: String): Boolean {
        val originA = parseOrigin(urlA)
        val originB = parseOrigin(urlB)
        return originA != null && originA == originB
    }

    /**
     * Returns [headers] unchanged for same-origin redirects, or a sanitized copy with sensitive
     * headers removed for cross-origin redirects.
     */
    public fun filterRedirectHeaders(
        currentUrl: String,
        redirectUrl: String,
        headers: Map<String, String>,
    ): Map<String, String> {
        if (headers.isEmpty() || isSameOrigin(currentUrl, redirectUrl)) {
            return headers
        }
        val sanitized = LinkedHashMap<String, String>(headers.size)
        for ((key, value) in headers) {
            if (!isSensitiveHeader(key)) {
                sanitized[key] = value
            }
        }
        return sanitized
    }

    /**
     * Evaluates whether a redirect from [currentUrl] to [redirectUrl] should be followed or
     * aborted.
     *
     * Enforces:
     * 1. Non-blank [redirectUrl].
     * 2. Redirect cap (`redirectCount < MAX_REDIRECTS`).
     * 3. Redirect loop detection (`redirectUrl == currentUrl` or `redirectUrl in visitedUrls`).
     * 4. Cross-origin sensitive header stripping when [stripSensitiveHeadersOnCrossOrigin] is
     *    `true`.
     */
    @Suppress("LongParameterList", "ReturnCount")
    public fun evaluateRedirect(
        currentUrl: String,
        redirectUrl: String,
        redirectCount: Int,
        visitedUrls: Set<String> = emptySet(),
        headers: Map<String, String> = emptyMap(),
        stripSensitiveHeadersOnCrossOrigin: Boolean = true,
    ): RedirectDecision {
        if (redirectUrl.isBlank()) {
            return RedirectDecision.Abort("Received empty or null redirect url")
        }
        if (redirectCount >= MAX_REDIRECTS) {
            return RedirectDecision.Abort("Too many (> $MAX_REDIRECTS) redirects!")
        }
        if (redirectUrl == currentUrl || redirectUrl in visitedUrls) {
            return RedirectDecision.Abort("In re-direct loop")
        }
        val nextHeaders =
            if (stripSensitiveHeadersOnCrossOrigin) {
                filterRedirectHeaders(currentUrl, redirectUrl, headers)
            } else {
                headers
            }
        return RedirectDecision.Follow(nextHeaders)
    }

    /** Returns `true` if [scheme] is `http` or `https` (case-insensitive). */
    internal fun isSupportedHttpScheme(scheme: String): Boolean =
        scheme.equals(SCHEME_HTTP, ignoreCase = true) ||
            scheme.equals(SCHEME_HTTPS, ignoreCase = true)

    /**
     * Validates that [url] uses an `http` or `https` scheme (case-insensitive) with a non-empty
     * host and no authority backslashes, whitespace, control characters, or invalid percent-encoded
     * host/backslash characters.
     *
     * Returns `null` when valid, or a diagnostic error message when invalid.
     */
    @Suppress("ReturnCount")
    internal fun validateHttpUrlError(url: String, errorPrefix: String): String? {
        if (url.isBlank() || hasControlCharsOrWhitespace(url)) {
            return "$errorPrefix: $url"
        }
        val schemeColonIndex = findSchemeDelimiterIndex(url)
        if (schemeColonIndex <= 0) {
            return "$errorPrefix: $url"
        }
        val scheme = url.substring(0, schemeColonIndex)
        if (!isValidScheme(scheme.lowercase())) {
            return "$errorPrefix: $url"
        }
        if (!isSupportedHttpScheme(scheme)) {
            return "Unsupported url scheme: $scheme"
        }
        val origin = parseOrigin(url) ?: return "$errorPrefix: $url"
        val authorityStart = schemeColonIndex + SCHEME_SEPARATOR_LENGTH
        val authorityEnd = findAuthorityEnd(url, authorityStart)
        if (
            origin.host.isEmpty() ||
                authorityEnd <= authorityStart ||
                hasUnsafeAuthority(url, authorityStart, authorityEnd, origin)
        ) {
            return "$errorPrefix: $url"
        }
        return null
    }

    private fun parseHostAndPort(scheme: String, hostPort: String): ParsedOrigin? =
        when {
            hostPort.any(::isInvalidAuthorityChar) -> null
            hostPort[0] == '[' -> parseIpv6HostAndPort(scheme, hostPort)
            else -> parseDomainHostAndPort(scheme, hostPort)
        }
}

private const val SCHEME_HTTP = "http"
private const val SCHEME_HTTPS = "https"
private const val DEFAULT_HTTP_PORT = 80
private const val DEFAULT_HTTPS_PORT = 443
private const val MIN_PORT = 1
private const val MAX_PORT = 65535
private const val PERCENT_ESCAPE_LENGTH = 3
private const val PERCENT_ESCAPE_SUFFIX_LENGTH = 2
private const val PERCENT_ENCODED_BACKSLASH = "%5C"

private fun findSchemeDelimiterIndex(value: String): Int {
    val firstDelimiter =
        value.indexOfFirst { it == ':' || it == '/' || it == '?' || it == '#' || it == '\\' }
    return if (firstDelimiter >= 0 && value[firstDelimiter] == ':') firstDelimiter else -1
}

private fun hasControlCharsOrWhitespace(value: String): Boolean {
    for (i in 0 until value.length) {
        val ch = value[i]
        if (ch <= ' ' || ch in '\u007f'..'\u009f' || ch.isWhitespace()) {
            return true
        }
    }
    return false
}

private fun hasUnsafeAuthority(
    url: String,
    authorityStart: Int,
    authorityEnd: Int,
    origin: HttpRedirectPolicy.ParsedOrigin,
): Boolean =
    (!origin.host.startsWith('[') && origin.host.indexOf('%') >= 0) ||
        containsPercentEncodedBackslash(url, authorityStart, authorityEnd)

private fun containsPercentEncodedBackslash(url: String, start: Int, end: Int): Boolean {
    var i = start
    while (i + PERCENT_ESCAPE_SUFFIX_LENGTH < end) {
        if (
            url.regionMatches(
                i,
                PERCENT_ENCODED_BACKSLASH,
                0,
                PERCENT_ESCAPE_LENGTH,
                ignoreCase = true,
            )
        ) {
            return true
        }
        i++
    }
    return false
}

private fun isValidScheme(scheme: String): Boolean =
    scheme.isNotEmpty() &&
        scheme[0] in 'a'..'z' &&
        scheme.all { ch -> ch in 'a'..'z' || ch in '0'..'9' || ch == '+' || ch == '-' || ch == '.' }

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

@Suppress("ReturnCount")
private fun parseIpv6HostAndPort(
    scheme: String,
    hostPort: String,
): HttpRedirectPolicy.ParsedOrigin? {
    val closeBracket = hostPort.indexOf(']')
    if (closeBracket <= 1 || hostPort.indexOf('[', 1) in 1 until closeBracket) {
        return null
    }
    val defaultPort = defaultPortForScheme(scheme)
    val host = hostPort.substring(0, closeBracket + 1).lowercase()
    val remainder = hostPort.substring(closeBracket + 1)
    val port =
        when {
            remainder.isEmpty() -> defaultPort
            remainder[0] == ':' -> parsePort(remainder.substring(1), defaultPort)
            else -> null
        } ?: return null
    return HttpRedirectPolicy.ParsedOrigin(scheme = scheme, host = host, port = port)
}

@Suppress("ReturnCount")
private fun parseDomainHostAndPort(
    scheme: String,
    hostPort: String,
): HttpRedirectPolicy.ParsedOrigin? {
    val defaultPort = defaultPortForScheme(scheme)
    val colonIndex = hostPort.indexOf(':')
    val host: String
    val port: Int
    if (colonIndex < 0) {
        host = hostPort.lowercase()
        port = defaultPort
    } else {
        if (hostPort.indexOf(':', colonIndex + 1) >= 0) {
            return null
        }
        host = hostPort.substring(0, colonIndex).lowercase()
        port = parsePort(hostPort.substring(colonIndex + 1), defaultPort) ?: return null
    }

    if (host.isEmpty() || host.indexOf('[') >= 0 || host.indexOf(']') >= 0) {
        return null
    }
    return HttpRedirectPolicy.ParsedOrigin(scheme = scheme, host = host, port = port)
}

private fun isInvalidAuthorityChar(ch: Char): Boolean =
    ch == '\\' || ch <= ' ' || ch in '\u007f'..'\u009f' || ch.isWhitespace()

private fun parsePort(portString: String, defaultPort: Int): Int? =
    when {
        portString.isEmpty() -> defaultPort
        !portString.all { it in '0'..'9' } -> null
        else -> portString.toIntOrNull()?.takeIf { it in MIN_PORT..MAX_PORT }
    }

private fun defaultPortForScheme(scheme: String): Int =
    when (scheme) {
        "http" -> DEFAULT_HTTP_PORT
        "https" -> DEFAULT_HTTPS_PORT
        else -> -1
    }
