@file:Suppress("MatchingDeclarationName")

package com.bumptech.glide.samples.kmpgiphy.data

import androidx.compose.runtime.Composable
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.load.data.HttpRedirectPolicy
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.HttpClientEngineCapability
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.Url
import io.ktor.utils.io.InternalAPI
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import okio.FileSystem
import okio.IOException

private const val HTTPS_SCHEME = "https"
private const val SCHEME_SEPARATOR = "://"
private const val SCHEME_SEPARATOR_LENGTH = 3
private const val PERCENT_ESCAPE_LENGTH = 3
private const val PERCENT_ESCAPE_SUFFIX_LENGTH = 2
private const val PERCENT_ENCODED_BACKSLASH = "%5C"
private const val CONTROL_ASCII_START = '\u007f'
private const val CONTROL_ASCII_END = '\u009f'

/** Platform context required to initialize platform-default [GlideCore] pipelines. */
interface GiphyPlatformContext

/** Remembers a platform-appropriate [GiphyPlatformContext] in Compose. */
@Composable expect fun rememberGiphyPlatformContext(): GiphyPlatformContext

/** Creates a live platform-native Ktor [HttpClientEngine] (CIO on Android and Desktop JVM). */
expect fun createPlatformHttpClientEngine(): HttpClientEngine

/** Creates a live platform-native Ktor [HttpClient]. */
expect fun createPlatformHttpClient(): HttpClient

/**
 * Wraps this [HttpClientEngine] so non-HTTPS requests (including initial `http://` URLs, invalid or
 * missing hosts/authorities, and `https://` -> `http://` downgrade redirects) are rejected before
 * invoking [HttpClientEngine.execute].
 */
internal fun HttpClientEngine.requireHttpsEngine(): HttpClientEngine =
    HttpsOnlyHttpClientEngine(this)

@Suppress("ReturnCount")
private object HttpsRequestUrlValidator {
    fun validateError(url: Url): String? {
        val protocol = url.protocol.name
        if (!protocol.equals(HTTPS_SCHEME, ignoreCase = true)) {
            return "Cleartext or non-HTTPS traffic ($protocol) to ${url.host} is not " +
                "permitted: HTTPS is required"
        }
        val rawHost = url.host
        if (rawHost.isBlank()) {
            return "HTTPS request requires a non-empty host: $url"
        }
        val rawUrl = url.toString()
        if (hasControlCharsOrWhitespace(rawUrl)) {
            return "HTTPS request URL contains invalid whitespace or control characters: $rawUrl"
        }
        val origin =
            HttpRedirectPolicy.parseOrigin(rawUrl)
                ?: return "Malformed HTTPS request URL authority: $rawUrl"
        val isHttpsOrigin =
            origin.scheme.equals(HTTPS_SCHEME, ignoreCase = true) && origin.host.isNotEmpty()
        if (!isHttpsOrigin || normalizeUrlHost(rawHost) != origin.host) {
            return "Invalid HTTPS request URL host or authority: $rawUrl"
        }
        if (hasUnsafeHttpsAuthority(rawUrl, origin)) {
            return "Unsafe HTTPS request URL authority: $rawUrl"
        }
        return null
    }

    private fun normalizeUrlHost(rawHost: String): String {
        val lowered = rawHost.lowercase()
        return if (lowered.contains(':') && !lowered.startsWith('[')) {
            "[$lowered]"
        } else {
            lowered
        }
    }

    private fun hasControlCharsOrWhitespace(value: String): Boolean =
        value.any { ch ->
            ch <= ' ' || ch in CONTROL_ASCII_START..CONTROL_ASCII_END || ch.isWhitespace()
        }

    private fun hasUnsafeHttpsAuthority(
        url: String,
        origin: HttpRedirectPolicy.ParsedOrigin,
    ): Boolean {
        val hasPercentInDomainHost = !origin.host.startsWith('[') && origin.host.indexOf('%') >= 0
        val schemeEnd = url.indexOf(SCHEME_SEPARATOR)
        val authorityStart = schemeEnd + SCHEME_SEPARATOR_LENGTH
        val authorityEnd = if (schemeEnd > 0) findAuthorityEnd(url, authorityStart) else -1
        return hasPercentInDomainHost ||
            authorityEnd <= authorityStart ||
            containsPercentEncodedBackslash(url, authorityStart, authorityEnd)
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
}

private class HttpsOnlyHttpClientEngine(private val delegate: HttpClientEngine) : HttpClientEngine {
    override val dispatcher: CoroutineDispatcher
        get() = delegate.dispatcher

    override val config: HttpClientEngineConfig
        get() = delegate.config

    override val supportedCapabilities: Set<HttpClientEngineCapability<*>>
        get() = delegate.supportedCapabilities

    override val coroutineContext: CoroutineContext
        get() = delegate.coroutineContext

    @InternalAPI
    override suspend fun execute(data: HttpRequestData): HttpResponseData {
        HttpsRequestUrlValidator.validateError(data.url)?.let { reason ->
            throw IOException(reason)
        }
        return delegate.execute(data)
    }

    override fun close() {
        delegate.close()
    }
}

/**
 * Creates a [GlideCore] instance configured with platform defaults (`withAndroidDefaults` or
 * `withJvmDefaults`), `:glide-ktor`'s `installKtor`, `:glide-compose-resources`'s
 * `installComposeResources`, and [GiphyGlideModule].
 */
expect fun createGiphyGlideCore(
    platformContext: GiphyPlatformContext,
    httpClient: HttpClient,
    closeClientOnShutdown: Boolean = false,
): GlideCore

internal expect fun platformFileSystem(): FileSystem
