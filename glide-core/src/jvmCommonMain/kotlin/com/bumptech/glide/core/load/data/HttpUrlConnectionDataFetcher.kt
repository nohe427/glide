package com.bumptech.glide.core.load.data

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreHttpException
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.util.CoreLogger
import com.bumptech.glide.core.util.CoreUriEncoder
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import kotlin.concurrent.Volatile
import kotlin.reflect.KClass
import okio.BufferedSource
import okio.buffer
import okio.source

/**
 * Default JVM / Android [CoreDataFetcher] backed by [HttpURLConnection], returning a
 * [BufferedSource] for a [CoreGlideUrl].
 *
 * Preserves Glide's `HttpUrlFetcher` semantics:
 * - Manual redirect handling (`instanceFollowRedirects = false`) with a cap of [MAX_REDIRECTS] (5).
 * - Redirect loop detection via [URI] comparison without DNS-resolving [URL.equals].
 * - Cross-origin stripping of sensitive headers (`Authorization`, `Proxy-Authorization`, `Cookie`,
 *   `Cookie2`, case-insensitive) while preserving all headers across same-origin redirects.
 * - Clean disconnection and stream closure on [cancel] and [cleanup].
 */
@Suppress("TooManyFunctions")
public class HttpUrlConnectionDataFetcher
internal constructor(
    private val glideUrl: CoreGlideUrl,
    private val timeoutMs: Int,
    private val connectionFactory: ConnectionFactory,
    private val stripSensitiveHeadersOnCrossOriginRedirects: Boolean,
) : CoreDataFetcher<BufferedSource> {
    public constructor(
        glideUrl: CoreGlideUrl,
        timeoutMs: Int = DEFAULT_TIMEOUT_MS,
        stripSensitiveHeadersOnCrossOriginRedirects: Boolean = true,
    ) : this(
        glideUrl = glideUrl,
        timeoutMs = timeoutMs,
        connectionFactory = DEFAULT_CONNECTION_FACTORY,
        stripSensitiveHeadersOnCrossOriginRedirects = stripSensitiveHeadersOnCrossOriginRedirects,
    )

    internal fun interface ConnectionFactory {
        fun build(url: URL): HttpURLConnection
    }

    private val resourceLock = ReentrantLock()
    private var urlConnection: HttpURLConnection? = null
    private var activeStream: InputStream? = null
    private var activeSource: BufferedSource? = null
    @Volatile private var isCancelled: Boolean = false

    override val dataClass: KClass<BufferedSource> = BufferedSource::class

    override val dataSource: CoreDataSource = CoreDataSource.REMOTE

    override fun loadData(
        priority: CorePriority,
        callback: CoreDataFetcher.DataCallback<in BufferedSource>,
    ) {
        try {
            val initialUrl = parseUrl(glideUrl.toStringUrl())
            val result =
                loadDataWithRedirects(
                    url = initialUrl,
                    redirects = 0,
                    lastUrl = null,
                    visitedUris = null,
                    headers = glideUrl.getHeaders(),
                )
            callback.onDataReady(result)
        } catch (e: IOException) {
            if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                CoreLogger.d(TAG, "Failed to load data for url", e)
            }
            callback.onLoadFailed(e)
        }
    }

    @Suppress("ReturnCount", "ThrowsCount", "LongParameterList")
    private fun loadDataWithRedirects(
        url: URL,
        redirects: Int,
        lastUrl: URL?,
        visitedUris: MutableSet<URI>?,
        headers: Map<String, String>,
    ): BufferedSource? {
        validateRedirectState(url, redirects, lastUrl, visitedUris)
        if (isCancelled) {
            return null
        }

        val connection = buildAndConfigureConnection(url, headers)
        resourceLock.withLock {
            if (isCancelled) {
                connection.disconnect()
                return null
            }
            urlConnection = connection
        }

        val statusCode = connectAndReadStatusCode(connection)
        if (isCancelled) {
            cleanup()
            return null
        }

        return when {
            isHttpOk(statusCode) -> openResponseSource(connection, statusCode)
            isHttpRedirect(statusCode) ->
                followRedirect(
                    connection,
                    url,
                    statusCode,
                    redirects,
                    lastUrl,
                    visitedUris,
                    headers,
                )
            statusCode == INVALID_STATUS_CODE -> throw CoreHttpException(statusCode)
            else -> throw buildHttpError(connection, statusCode)
        }
    }

    private fun validateRedirectState(
        url: URL,
        redirects: Int,
        lastUrl: URL?,
        visitedUris: Set<URI>?,
    ) {
        if (redirects >= MAX_REDIRECTS) {
            throw CoreHttpException("Too many (> $MAX_REDIRECTS) redirects!", INVALID_STATUS_CODE)
        }
        if (lastUrl != null) {
            val currentUri = toUriOrNull(url)
            if (currentUri != null) {
                val isLoop =
                    if (visitedUris != null) {
                        currentUri in visitedUris
                    } else {
                        currentUri == toUriOrNull(lastUrl)
                    }
                if (isLoop) {
                    throw CoreHttpException("In re-direct loop", INVALID_STATUS_CODE)
                }
            }
        }
    }

    private fun toUriOrNull(url: URL): URI? =
        try {
            url.toURI()
        } catch (_: URISyntaxException) {
            // Best-effort redirect loop detection, matching HttpUrlFetcher.
            null
        }

    private fun connectAndReadStatusCode(connection: HttpURLConnection): Int {
        try {
            connection.connect()
        } catch (e: IOException) {
            throw CoreHttpException(
                "Failed to connect or obtain data",
                getHttpStatusCodeOrInvalid(connection),
                e,
            )
        }
        return getHttpStatusCodeOrInvalid(connection)
    }

    private fun openResponseSource(connection: HttpURLConnection, statusCode: Int): BufferedSource {
        try {
            val input = connection.inputStream
            val buffered = input.source().buffer()
            resourceLock.withLock {
                activeStream = input
                activeSource = buffered
            }
            return buffered
        } catch (e: IOException) {
            throw CoreHttpException("Failed to obtain InputStream", statusCode, e)
        }
    }

    @Suppress("LongParameterList")
    private fun followRedirect(
        connection: HttpURLConnection,
        currentUrl: URL,
        statusCode: Int,
        redirects: Int,
        lastUrl: URL?,
        visitedUris: MutableSet<URI>?,
        headers: Map<String, String>,
    ): BufferedSource? {
        val redirectUrlString = connection.getHeaderField(REDIRECT_HEADER_FIELD)
        if (redirectUrlString.isNullOrBlank()) {
            throw CoreHttpException("Received empty or null redirect url", statusCode)
        }
        val redirectUrl = resolveRedirectUrl(currentUrl, redirectUrlString, statusCode)
        // Close any redirect body stream and disconnect before following the redirect (#2352).
        closeRedirectBodyQuietly(connection)
        cleanup()
        val redirectHeaders =
            if (stripSensitiveHeadersOnCrossOriginRedirects) {
                getRedirectHeaders(currentUrl, redirectUrl, headers)
            } else {
                headers
            }
        val nextVisitedUris =
            when {
                visitedUris != null -> {
                    toUriOrNull(currentUrl)?.let(visitedUris::add)
                    visitedUris
                }
                lastUrl != null ->
                    HashSet<URI>(MAX_REDIRECTS).apply {
                        toUriOrNull(lastUrl)?.let(::add)
                        toUriOrNull(currentUrl)?.let(::add)
                    }
                else -> null
            }
        return loadDataWithRedirects(
            url = redirectUrl,
            redirects = redirects + 1,
            lastUrl = currentUrl,
            visitedUris = nextVisitedUris,
            headers = redirectHeaders,
        )
    }

    private fun closeRedirectBodyQuietly(connection: HttpURLConnection) {
        try {
            connection.inputStream?.close()
        } catch (_: IOException) {
            // Best-effort stream drain/close on redirect.
        }
    }

    private fun buildHttpError(connection: HttpURLConnection, statusCode: Int): CoreHttpException =
        try {
            val message = connection.responseMessage ?: "Http request failed"
            CoreHttpException(message, statusCode)
        } catch (e: IOException) {
            CoreHttpException("Failed to get a response message", statusCode, e)
        }

    private fun buildAndConfigureConnection(
        url: URL,
        headers: Map<String, String>,
    ): HttpURLConnection {
        val connection =
            try {
                connectionFactory.build(url)
            } catch (e: IOException) {
                throw CoreHttpException("URL.openConnection threw", statusCode = 0, cause = e)
            }
        for ((key, value) in headers) {
            connection.addRequestProperty(key, value)
        }
        connection.connectTimeout = timeoutMs
        connection.readTimeout = timeoutMs
        connection.useCaches = false
        connection.doInput = true
        // Disable automatic redirect following so we enforce MAX_REDIRECTS, loop detection, and
        // cross-origin sensitive header stripping manually.
        connection.instanceFollowRedirects = false
        return connection
    }

    override fun cleanup() {
        var sourceToClose: BufferedSource? = null
        var streamToClose: InputStream? = null
        var connectionToDisconnect: HttpURLConnection? = null
        resourceLock.withLock {
            sourceToClose = activeSource
            streamToClose = activeStream
            connectionToDisconnect = urlConnection
            activeSource = null
            activeStream = null
            urlConnection = null
        }
        closeQuietly(sourceToClose)
        closeQuietly(streamToClose)
        disconnectQuietly(connectionToDisconnect)
    }

    override fun cancel() {
        isCancelled = true
        cleanup()
    }

    private fun closeQuietly(closeable: AutoCloseable?) {
        if (closeable != null) {
            try {
                closeable.close()
            } catch (_: Exception) {
                // Best-effort close.
            }
        }
    }

    private fun disconnectQuietly(connection: HttpURLConnection?) {
        if (connection != null) {
            try {
                connection.disconnect()
            } catch (_: RuntimeException) {
                // Best-effort disconnect.
            }
        }
    }

    private fun parseUrl(urlString: String): URL =
        parseHttpUrl(
            baseUrl = null,
            rawInput = urlString,
            errorPrefix = "Malformed url",
            statusCode = INVALID_STATUS_CODE,
        )

    private fun resolveRedirectUrl(baseUrl: URL, location: String, statusCode: Int): URL =
        parseHttpUrl(
            baseUrl = baseUrl,
            rawInput = location,
            errorPrefix = "Bad redirect url",
            statusCode = statusCode,
        )

    private fun parseHttpUrl(
        baseUrl: URL?,
        rawInput: String,
        errorPrefix: String,
        statusCode: Int,
    ): URL =
        try {
            val uri =
                if (baseUrl == null) {
                    URI(rawInput)
                } else {
                    val encodedLocation =
                        CoreUriEncoder.encode(rawInput.trim(), CoreGlideUrl.ALLOWED_URI_CHARS)
                    baseUrl.toURI().resolve(encodedLocation)
                }
            validateHttpUrl(
                uri = uri,
                rawInput = rawInput,
                errorPrefix = errorPrefix,
                statusCode = statusCode,
            )
        } catch (e: URISyntaxException) {
            throw CoreHttpException("$errorPrefix: $rawInput", statusCode, e)
        } catch (e: IllegalArgumentException) {
            throw CoreHttpException("$errorPrefix: $rawInput", statusCode, e)
        } catch (e: MalformedURLException) {
            throw CoreHttpException("$errorPrefix: $rawInput", statusCode, e)
        }

    private fun validateHttpUrl(
        uri: URI,
        rawInput: String,
        errorPrefix: String,
        statusCode: Int,
    ): URL {
        val uriScheme = uri.scheme
        if (uriScheme != null && !isSupportedHttpScheme(uriScheme)) {
            throw CoreHttpException("Unsupported url scheme: $uriScheme", statusCode)
        }
        val url = uri.toURL()
        if (!isSupportedHttpScheme(url.protocol) || url.host.isNullOrEmpty()) {
            throw CoreHttpException("$errorPrefix: $rawInput", statusCode)
        }
        return url
    }

    private fun getHttpStatusCodeOrInvalid(connection: HttpURLConnection): Int =
        try {
            connection.responseCode
        } catch (e: IOException) {
            if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                CoreLogger.d(TAG, "Failed to get a response code", e)
            }
            INVALID_STATUS_CODE
        }

    public companion object {
        private const val TAG = "HttpUrlConnectionDataFetcher"
        private const val REDIRECT_HEADER_FIELD = "Location"
        private const val SCHEME_HTTP = "http"
        private const val SCHEME_HTTPS = "https"
        private const val HTTP_OK_CLASS = 2
        private const val HTTP_REDIRECT_CLASS = 3
        private const val HTTP_STATUS_CLASS_DIVISOR = 100

        /** Default connect and read timeout in milliseconds, matching `HttpGlideUrlLoader`. */
        public const val DEFAULT_TIMEOUT_MS: Int = 2500

        /** Maximum number of HTTP redirects followed before aborting. */
        public const val MAX_REDIRECTS: Int = HttpRedirectPolicy.MAX_REDIRECTS

        /** Status code used when no HTTP status code could be obtained. */
        public const val INVALID_STATUS_CODE: Int = CoreHttpException.UNKNOWN

        private val DEFAULT_CONNECTION_FACTORY = ConnectionFactory { url ->
            (url.openConnection() as? HttpURLConnection)
                ?: throw CoreHttpException(
                    "Expected HttpURLConnection for protocol: ${url.protocol}",
                    INVALID_STATUS_CODE,
                )
        }

        private fun isSupportedHttpScheme(scheme: String): Boolean =
            scheme.equals(SCHEME_HTTP, ignoreCase = true) ||
                scheme.equals(SCHEME_HTTPS, ignoreCase = true)

        private fun isHttpOk(statusCode: Int): Boolean =
            statusCode / HTTP_STATUS_CLASS_DIVISOR == HTTP_OK_CLASS

        private fun isHttpRedirect(statusCode: Int): Boolean =
            statusCode / HTTP_STATUS_CLASS_DIVISOR == HTTP_REDIRECT_CLASS

        /**
         * Returns [headers] unchanged for same-origin redirects, or a sanitized copy with
         * `Authorization`, `Proxy-Authorization`, `Cookie`, and `Cookie2` removed
         * (case-insensitive) for cross-origin redirects.
         */
        public fun getRedirectHeaders(
            currentUrl: URL,
            redirectUrl: URL,
            headers: Map<String, String>,
        ): Map<String, String> =
            if (headers.isEmpty()) {
                headers
            } else {
                HttpRedirectPolicy.filterRedirectHeaders(
                    currentUrl = currentUrl.toExternalForm(),
                    redirectUrl = redirectUrl.toExternalForm(),
                    headers = headers,
                )
            }

        /**
         * Returns `true` if [headerName] is a credential or cookie header stripped cross-origin.
         */
        public fun isSensitiveHeader(headerName: String): Boolean =
            HttpRedirectPolicy.isSensitiveHeader(headerName)

        /**
         * Returns `true` if [a] and [b] share the same protocol (case-insensitive), host
         * (case-insensitive), and effective port (`80` for `http`, `443` for `https`).
         */
        public fun isSameOrigin(a: URL, b: URL): Boolean =
            HttpRedirectPolicy.isSameOrigin(a.toExternalForm(), b.toExternalForm())
    }
}
