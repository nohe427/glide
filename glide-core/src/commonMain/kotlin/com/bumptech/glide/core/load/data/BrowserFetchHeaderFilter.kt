package com.bumptech.glide.core.load.data

/**
 * Pure multiplatform filter removing browser-forbidden Fetch API request headers per the WHATWG
 * Fetch Standard (https://fetch.spec.whatwg.org/#forbidden-request-header).
 *
 * Browsers silently drop or reject requests attempting to override protected headers such as
 * `User-Agent`, `Cookie`, `Origin`, `Referer`, `Host`, `Proxy-*`, `Sec-*`, and
 * `Access-Control-Request-*`. Filtering these headers case-insensitively before invoking `fetch()`
 * keeps CORS preflights clean and prevents browser Fetch errors while preserving safe custom
 * headers (such as `Authorization`, `Accept`, `Cache-Control`, and `X-*`).
 */
public object BrowserFetchHeaderFilter {
    private val FORBIDDEN_EXACT_NAMES: Set<String> =
        hashSetOf(
            "accept-charset",
            "accept-encoding",
            "access-control-request-headers",
            "access-control-request-method",
            "connection",
            "content-length",
            "cookie",
            "cookie2",
            "date",
            "dnt",
            "expect",
            "host",
            "keep-alive",
            "origin",
            "referer",
            "set-cookie",
            "te",
            "trailer",
            "transfer-encoding",
            "upgrade",
            "user-agent",
            "via",
        )

    private val FORBIDDEN_PREFIXES: List<String> =
        listOf("proxy-", "sec-", "access-control-request-")

    /**
     * Returns `true` if [name] is blank or matches a browser-forbidden Fetch request header name or
     * prefix (`Proxy-*`, `Sec-*`, `Access-Control-Request-*`), case-insensitively.
     */
    public fun isForbiddenHeaderName(name: String): Boolean {
        val normalized = name.trim().lowercase()
        return normalized.isEmpty() ||
            normalized in FORBIDDEN_EXACT_NAMES ||
            FORBIDDEN_PREFIXES.any { normalized.startsWith(it) }
    }

    /**
     * Returns a copy of [headers] with all browser-forbidden Fetch request headers removed,
     * preserving the insertion order and original header names of safe headers.
     */
    public fun filterHeaders(headers: Map<String, String>): Map<String, String> {
        if (headers.isEmpty()) {
            return emptyMap()
        }
        val filtered = LinkedHashMap<String, String>(headers.size)
        for ((key, value) in headers) {
            if (!isForbiddenHeaderName(key)) {
                filtered[key] = value
            }
        }
        return filtered
    }
}
