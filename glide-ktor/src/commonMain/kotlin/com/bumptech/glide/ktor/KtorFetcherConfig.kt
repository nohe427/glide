package com.bumptech.glide.ktor

import com.bumptech.glide.core.load.data.HttpRedirectPolicy

/**
 * Immutable configuration for [KtorFetcher], [KtorUrlLoader], and [installKtor].
 *
 * @property maxRedirects Maximum number of HTTP 3xx redirects followed before aborting with a
 *   [com.bumptech.glide.core.load.CoreHttpException]. Defaults to
 *   [HttpRedirectPolicy.MAX_REDIRECTS] (`5`). Must be non-negative.
 * @property stripSensitiveHeadersOnCrossOriginRedirects When `true` (default), strips
 *   `Authorization`, `Proxy-Authorization`, `Cookie`, and `Cookie2` (case-insensitive) whenever a
 *   3xx redirect crosses origins (`scheme`, lowercase `host`, or effective `port`), while
 *   preserving all headers on same-origin redirects.
 * @property coalesceRequests When `true` (default), concurrent in-flight requests with the same
 *   canonical URL and effective request headers share a single HTTP request via [RequestCoalescer].
 * @property closeClientOnShutdown When `true`, [com.bumptech.glide.core.GlideCore.shutdown] closes
 *   the caller-supplied Ktor [io.ktor.client.HttpClient]. Defaults to `false` so shared application
 *   clients remain owned by the caller.
 * @property defaultHeaders Additional default HTTP headers applied to every request. Per-URL
 *   headers from [com.bumptech.glide.core.load.model.CoreGlideUrl.getHeaders] take precedence over
 *   matching header names in [defaultHeaders] (compared case-insensitively).
 * @property requestTimeoutMillis Optional overall timeout in milliseconds for a single fetch
 *   (including redirect hops). When `null` (default), the underlying Ktor client/engine timeouts
 *   apply. When specified, must be strictly positive (`> 0`).
 */
public data class KtorFetcherConfig(
    public val maxRedirects: Int = HttpRedirectPolicy.MAX_REDIRECTS,
    public val stripSensitiveHeadersOnCrossOriginRedirects: Boolean = true,
    public val coalesceRequests: Boolean = true,
    public val closeClientOnShutdown: Boolean = false,
    public val defaultHeaders: Map<String, String> = emptyMap(),
    public val requestTimeoutMillis: Long? = null,
) {
    init {
        require(maxRedirects >= 0) { "maxRedirects must be >= 0, was $maxRedirects" }
        require(requestTimeoutMillis == null || requestTimeoutMillis > 0L) {
            "requestTimeoutMillis must be > 0 when specified, was $requestTimeoutMillis"
        }
    }
}
