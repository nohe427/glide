package com.bumptech.glide.ktor

import com.bumptech.glide.core.load.CoreHttpException
import com.bumptech.glide.core.load.data.HttpRedirectPolicy
import io.ktor.http.Url

/** Pure multiplatform URL canonicalization, RFC 3986 redirect resolution, and header utilities. */
internal object KtorUrlUtils {
    private const val SCHEME_SEPARATOR = "://"
    private const val SCHEME_SEPARATOR_LENGTH = 3

    /**
     * Canonicalizes [rawUrl] for request coalescing and redirect loop comparison by lowercasing the
     * scheme and host and stripping default ports (`http:80`, `https:443`), while preserving path,
     * query, userinfo, and fragment verbatim.
     */
    @Suppress("TooGenericExceptionCaught")
    fun normalizeUrl(rawUrl: String): String {
        val parsed =
            try {
                Url(rawUrl)
            } catch (_: Exception) {
                return rawUrl
            }
        val scheme = parsed.protocol.name.lowercase()
        val rawHost = parsed.host.lowercase()
        val host =
            if (rawHost.contains(':') && !rawHost.startsWith('[')) {
                "[$rawHost]"
            } else {
                rawHost
            }
        val portSuffix = if (parsed.port != parsed.protocol.defaultPort) ":${parsed.port}" else ""
        val userInfo = buildUserInfo(parsed)
        val pathAndQuery = parsed.encodedPathAndQuery
        val fragment = if (parsed.fragment.isNotEmpty()) "#${parsed.fragment}" else ""
        return "$scheme://$userInfo$host$portSuffix$pathAndQuery$fragment"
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
     * Validates that [rawUrl] is an absolute `http` or `https` URL parseable by both
     * [HttpRedirectPolicy.parseOrigin] and Ktor's [Url].
     */
    @Suppress("TooGenericExceptionCaught")
    fun validateHttpUrl(rawUrl: String, diagnosticLocation: String, statusCode: Int): String {
        val origin = HttpRedirectPolicy.parseOrigin(rawUrl)
        if (origin == null || (origin.scheme != "http" && origin.scheme != "https")) {
            throw CoreHttpException("Bad redirect url: $diagnosticLocation", statusCode)
        }
        try {
            Url(rawUrl)
        } catch (e: Exception) {
            throw CoreHttpException("Bad redirect url: $diagnosticLocation", statusCode, e)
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
                HttpRedirectPolicy.parseOrigin(currentUrl)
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

    private fun resolveRelativeReference(
        currentUrl: String,
        reference: String,
        rawLocation: String,
        statusCode: Int,
    ): String {
        val schemeEnd = currentUrl.indexOf(SCHEME_SEPARATOR)
        if (schemeEnd <= 0) {
            throw CoreHttpException("Bad redirect url: $rawLocation", statusCode)
        }
        val authorityStart = schemeEnd + SCHEME_SEPARATOR_LENGTH
        val authorityEnd = findAuthorityEnd(currentUrl, authorityStart)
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
    for (i in start until url.length) {
        val ch = url[i]
        if (ch == '/' || ch == '?' || ch == '#') {
            return i
        }
    }
    return url.length
}

private fun isValidScheme(scheme: String): Boolean =
    scheme.isNotEmpty() &&
        scheme[0] in 'a'..'z' &&
        scheme.all { ch -> ch in 'a'..'z' || ch in '0'..'9' || ch == '+' || ch == '-' || ch == '.' }
