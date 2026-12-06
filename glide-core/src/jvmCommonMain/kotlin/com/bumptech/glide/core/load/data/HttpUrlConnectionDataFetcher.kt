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

    @Suppress("ReturnCount", "ThrowsCount")
    private fun loadDataWithRedirects(
        url: URL,
        redirects: Int,
        lastUrl: URL?,
        headers: Map<String, String>,
    ): BufferedSource? {
        validateRedirectState(url, redirects, lastUrl)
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
                followRedirect(connection, url, statusCode, redirects, headers)
            statusCode == INVALID_STATUS_CODE -> throw CoreHttpException(statusCode)
            else -> throw buildHttpError(connection, statusCode)
        }
    }

    private fun validateRedirectState(url: URL, redirects: Int, lastUrl: URL?) {
        if (redirects >= MAX_REDIRECTS) {
            throw CoreHttpException("Too many (> $MAX_REDIRECTS) redirects!", INVALID_STATUS_CODE)
        }
        if (lastUrl != null) {
            try {
                if (url.toURI() == lastUrl.toURI()) {
                    throw CoreHttpException("In re-direct loop", INVALID_STATUS_CODE)
                }
            } catch (_: URISyntaxException) {
                // Best-effort redirect loop detection, matching HttpUrlFetcher.
            }
        }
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

    private fun followRedirect(
        connection: HttpURLConnection,
        currentUrl: URL,
        statusCode: Int,
        redirects: Int,
        headers: Map<String, String>,
    ): BufferedSource? {
        val redirectUrlString = connection.getHeaderField(REDIRECT_HEADER_FIELD)
        if (redirectUrlString.isNullOrEmpty()) {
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
        return loadDataWithRedirects(
            url = redirectUrl,
            redirects = redirects + 1,
            lastUrl = currentUrl,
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
        try {
            URI(urlString).toURL()
        } catch (e: URISyntaxException) {
            throw CoreHttpException("Malformed url: $urlString", INVALID_STATUS_CODE, e)
        } catch (e: IllegalArgumentException) {
            throw CoreHttpException("Malformed url: $urlString", INVALID_STATUS_CODE, e)
        } catch (e: MalformedURLException) {
            throw CoreHttpException("Malformed url: $urlString", INVALID_STATUS_CODE, e)
        }

    private fun resolveRedirectUrl(baseUrl: URL, location: String, statusCode: Int): URL =
        try {
            val encodedLocation = CoreUriEncoder.encode(location, CoreGlideUrl.ALLOWED_URI_CHARS)
            baseUrl.toURI().resolve(encodedLocation).toURL()
        } catch (e: URISyntaxException) {
            throw CoreHttpException("Bad redirect url: $location", statusCode, e)
        } catch (e: IllegalArgumentException) {
            throw CoreHttpException("Bad redirect url: $location", statusCode, e)
        } catch (e: MalformedURLException) {
            throw CoreHttpException("Bad redirect url: $location", statusCode, e)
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
        private const val HTTP_OK_CLASS = 2
        private const val HTTP_REDIRECT_CLASS = 3
        private const val HTTP_STATUS_CLASS_DIVISOR = 100

        /** Default connect and read timeout in milliseconds, matching `HttpGlideUrlLoader`. */
        public const val DEFAULT_TIMEOUT_MS: Int = 2500

        /** Maximum number of HTTP redirects followed before aborting. */
        public const val MAX_REDIRECTS: Int = 5

        /** Status code used when no HTTP status code could be obtained. */
        public const val INVALID_STATUS_CODE: Int = CoreHttpException.UNKNOWN

        private val DEFAULT_CONNECTION_FACTORY = ConnectionFactory { url ->
            url.openConnection() as HttpURLConnection
        }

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
        ): Map<String, String> {
            if (headers.isEmpty() || isSameOrigin(currentUrl, redirectUrl)) {
                return headers
            }
            val sanitized = HashMap<String, String>(headers.size)
            for ((key, value) in headers) {
                if (!isSensitiveHeader(key)) {
                    sanitized[key] = value
                }
            }
            return sanitized
        }

        /**
         * Returns `true` if [headerName] is a credential or cookie header stripped cross-origin.
         */
        public fun isSensitiveHeader(headerName: String): Boolean =
            headerName.equals("Authorization", ignoreCase = true) ||
                headerName.equals("Proxy-Authorization", ignoreCase = true) ||
                headerName.equals("Cookie", ignoreCase = true) ||
                headerName.equals("Cookie2", ignoreCase = true)

        /**
         * Returns `true` if [a] and [b] share the same protocol (case-insensitive), host
         * (case-insensitive), and effective port (`80` for `http`, `443` for `https`).
         */
        public fun isSameOrigin(a: URL, b: URL): Boolean {
            val hostA = a.host.orEmpty()
            val hostB = b.host.orEmpty()
            val portA = if (a.port == -1) a.defaultPort else a.port
            val portB = if (b.port == -1) b.defaultPort else b.port
            return a.protocol.equals(b.protocol, ignoreCase = true) &&
                hostA.equals(hostB, ignoreCase = true) &&
                portA == portB
        }
    }
}
