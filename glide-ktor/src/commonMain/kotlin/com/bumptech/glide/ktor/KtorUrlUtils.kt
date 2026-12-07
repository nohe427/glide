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
    @Suppress("ReturnCount", "TooGenericExceptionCaught")
    fun normalizeUrl(rawUrl: String): String {
        if (hasBackslashInAuthority(rawUrl) || HttpRedirectPolicy.parseOrigin(rawUrl) == null) {
            return rawUrl
        }
        val parsed =
            try {
                Url(rawUrl)
            } catch (_: Exception) {
                return rawUrl
            }
        val scheme = parsed.protocol.name.lowercase()
        val host = normalizeHost(parsed.host)
        val portSuffix = if (parsed.port != parsed.protocol.defaultPort) ":${parsed.port}" else ""
        val userInfo = buildUserInfo(parsed)
        val pathAndQuery = parsed.encodedPathAndQuery
        val fragment = if (parsed.fragment.isNotEmpty()) "#${parsed.fragment}" else ""
        return "$scheme://$userInfo$host$portSuffix$pathAndQuery$fragment"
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
    @Suppress("ReturnCount", "TooGenericExceptionCaught")
    fun parseKtorOrigin(rawUrl: String): HttpRedirectPolicy.ParsedOrigin? {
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
        val ktorOrigin = parseKtorOrigin(parsed) ?: return null
        return if (ktorOrigin == policyOrigin) ktorOrigin else null
    }

    /**
     * Returns `true` if [urlA] and [urlB] share the same validated `(scheme, host, port)` origin
     * according to both [HttpRedirectPolicy.parseOrigin] and Ktor's [Url] parser.
     */
    fun isSameOrigin(urlA: String, urlB: String): Boolean {
        val originA = parseKtorOrigin(urlA)
        val originB = parseKtorOrigin(urlB)
        return originA != null && originA == originB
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
            else -> {
                val merged = LinkedHashMap<String, String>(defaultHeaders.size + urlHeaders.size)
                val overriddenNames = HashSet<String>(urlHeaders.size)
                for (name in urlHeaders.keys) {
                    overriddenNames.add(name.trim().lowercase())
                }
                for ((name, value) in defaultHeaders) {
                    if (name.trim().lowercase() !in overriddenNames) {
                        merged[name] = value
                    }
                }
                for ((name, value) in urlHeaders) {
                    merged[name] = value
                }
                merged
            }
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
        val resolved = resolveRelativeReference(currentUrl, trimmed, location, statusCode)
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

    private fun resolveBaseAuthorityEnd(
        currentUrl: String,
        rawLocation: String,
        statusCode: Int,
    ): Int {
        val baseOrigin = parseValidatedHttpPolicyOrigin(currentUrl)
        val schemeEnd = currentUrl.indexOf(SCHEME_SEPARATOR)
        val authorityStart = schemeEnd + SCHEME_SEPARATOR_LENGTH
        val authorityEnd = if (schemeEnd > 0) findAuthorityEnd(currentUrl, authorityStart) else -1
        if (baseOrigin == null || authorityEnd <= authorityStart) {
            throw CoreHttpException("Bad redirect url: $rawLocation", statusCode)
        }
        return authorityEnd
    }

    private fun resolveRelativeReference(
        currentUrl: String,
        reference: String,
        rawLocation: String,
        statusCode: Int,
    ): String {
        val authorityEnd = resolveBaseAuthorityEnd(currentUrl, rawLocation, statusCode)
        val authorityPrefix = currentUrl.substring(0, authorityEnd)
        val baseRest = currentUrl.substring(authorityEnd)
        val baseNoFragment = baseRest.substringBefore('#')
        val baseQueryIndex = baseNoFragment.indexOf('?')
        val basePath =
            if (baseQueryIndex >= 0) baseNoFragment.substring(0, baseQueryIndex) else baseNoFragment
        val baseQuery = if (baseQueryIndex >= 0) baseNoFragment.substring(baseQueryIndex) else null

        val refFragmentIndex = reference.indexOf('#')
        val refNoFragment =
            if (refFragmentIndex >= 0) reference.substring(0, refFragmentIndex) else reference
        val refFragment = if (refFragmentIndex >= 0) reference.substring(refFragmentIndex) else null

        val refQueryIndex = refNoFragment.indexOf('?')
        val refPath =
            if (refQueryIndex >= 0) refNoFragment.substring(0, refQueryIndex) else refNoFragment
        val refQuery = if (refQueryIndex >= 0) refNoFragment.substring(refQueryIndex) else null

        val resolvedPath: String
        val resolvedQuery: String?
        if (refPath.isEmpty()) {
            resolvedPath = basePath.ifEmpty { "/" }
            resolvedQuery = refQuery ?: baseQuery
        } else {
            val mergedPath =
                if (refPath.startsWith("/")) {
                    refPath
                } else {
                    mergeRelativePath(basePath, refPath)
                }
            resolvedPath = removeDotSegments(mergedPath)
            resolvedQuery = refQuery
        }

        return buildString {
            append(authorityPrefix)
            append(resolvedPath)
            if (resolvedQuery != null) {
                append(resolvedQuery)
            }
            if (refFragment != null) {
                append(refFragment)
            }
        }
    }
}

private const val SCHEME_SEPARATOR = "://"
private const val SCHEME_SEPARATOR_LENGTH = 3

private fun mergeRelativePath(basePath: String, relativePath: String): String {
    if (basePath.isEmpty()) {
        return "/$relativePath"
    }
    val lastSlash = basePath.lastIndexOf('/')
    return if (lastSlash >= 0) {
        basePath.substring(0, lastSlash + 1) + relativePath
    } else {
        "/$relativePath"
    }
}

/** RFC 3986 Section 5.2.4 dot-segment normalization for absolute paths. */
private fun removeDotSegments(path: String): String {
    val segments = ArrayDeque<String>()
    val rawSegments = path.split('/')
    val trailingSlash =
        path.endsWith("/") ||
            path.endsWith("/.") ||
            path.endsWith("/..") ||
            path == "." ||
            path == ".."
    for (segment in rawSegments) {
        when (segment) {
            "",
            "." -> Unit
            ".." -> if (segments.isNotEmpty()) segments.removeLast()
            else -> segments.addLast(segment)
        }
    }
    return buildString {
        append('/')
        val iterator = segments.iterator()
        while (iterator.hasNext()) {
            append(iterator.next())
            if (iterator.hasNext()) {
                append('/')
            }
        }
        if (trailingSlash && length > 1) {
            append('/')
        }
    }
}

private fun parseValidatedHttpPolicyOrigin(rawUrl: String): HttpRedirectPolicy.ParsedOrigin? {
    val hasControlChars = rawUrl.any { ch -> ch < ' ' || ch in '\u007f'..'\u009f' }
    if (hasControlChars || hasBackslashInAuthority(rawUrl)) {
        return null
    }
    return HttpRedirectPolicy.parseOrigin(rawUrl)?.takeIf {
        it.scheme == "http" || it.scheme == "https"
    }
}

private fun normalizeHost(rawHost: String): String {
    val lowered = rawHost.lowercase()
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

private fun buildUserInfo(parsed: Url): String {
    val user = parsed.encodedUser ?: return ""
    val pass = parsed.encodedPassword
    return if (pass != null) "$user:$pass@" else "$user@"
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
