package com.bumptech.glide.samples.kmpsvg

import androidx.compose.runtime.Composable
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import io.ktor.client.HttpClient
import io.ktor.client.engine.ClientEngineClosedException
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineCapability
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeoutCapability
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.InternalAPI
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okio.IOException

private const val TEXT_PLAIN_CONTENT_TYPE = "text/plain"
private const val HTTPS_SCHEME = "https"

/** Immutable snapshot of Ktor SVG requests observed by [SvgRequestTracker]. */
data class SvgRequestStats(
    val totalRequests: Int = 0,
    val failedRequests: Int = 0,
    val requestedUrls: List<String> = emptyList(),
)

/**
 * Thread-safe pure-KMP tracker recording every Ktor SVG request URL and HTTP status outcome so the
 * sample UI and automated tests can verify cache hits, clears, and failure states.
 */
class SvgRequestTracker {
    private val statsFlow = MutableStateFlow(SvgRequestStats())

    /** Observable stream of request statistics for Compose UI rendering. */
    val stats: StateFlow<SvgRequestStats> = statsFlow.asStateFlow()

    /** Total number of HTTP requests handled by the Ktor engine. */
    val totalRequests: Int
        get() = statsFlow.value.totalRequests

    /** Number of HTTP-level failed (non-200) requests handled by the Ktor engine. */
    val failedRequests: Int
        get() = statsFlow.value.failedRequests

    /** Ordered snapshot of all requested URLs. */
    val requestedUrls: List<String>
        get() = statsFlow.value.requestedUrls

    /** Records a completed HTTP request to [url] with [succeeded] status. */
    fun record(url: String, succeeded: Boolean) {
        statsFlow.update { current ->
            current.copy(
                totalRequests = current.totalRequests + 1,
                failedRequests = current.failedRequests + if (succeeded) 0 else 1,
                requestedUrls = current.requestedUrls + url,
            )
        }
    }

    /** Clears all recorded request counters and URL history. */
    fun reset() {
        statsFlow.value = SvgRequestStats()
    }
}

/**
 * Creates a deterministic offline Ktor [MockEngine] backed by [SvgFixtures].
 *
 * Returns HTTP 200 with `image/svg+xml` for both valid and malformed SVG fixture paths (so
 * downstream decoding failures are exercised in `:glide-core`), HTTP 500 for `/http-error.svg`, and
 * HTTP 404 for unknown paths.
 */
fun createOfflineSvgMockEngine(
    tracker: SvgRequestTracker? = null,
    responseDelayMillis: Long = 0L,
): HttpClientEngine = MockEngine { request ->
    if (responseDelayMillis > 0L) {
        delay(responseDelayMillis)
    }
    val urlString = request.url.toString()
    val path = request.url.encodedPath
    val normalizedPath = path.trimStart('/').lowercase()
    val payload = SvgFixtures.payloadForPath(path)
    when {
        payload != null -> {
            tracker?.record(url = urlString, succeeded = true)
            respond(
                content = payload.first,
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, payload.second),
            )
        }
        normalizedPath == "svg/http-error.svg" || normalizedPath == "http-error.svg" -> {
            tracker?.record(url = urlString, succeeded = false)
            respond(
                content = "Simulated offline HTTP 500 error for $path",
                status = HttpStatusCode.InternalServerError,
                headers = headersOf(HttpHeaders.ContentType, TEXT_PLAIN_CONTENT_TYPE),
            )
        }
        else -> {
            tracker?.record(url = urlString, succeeded = false)
            respond(
                content = "Unknown offline SVG fixture path: $path",
                status = HttpStatusCode.NotFound,
                headers = headersOf(HttpHeaders.ContentType, TEXT_PLAIN_CONTENT_TYPE),
            )
        }
    }
}

/** Creates an offline Ktor [HttpClient] backed by [createOfflineSvgMockEngine]. */
fun createOfflineSvgHttpClient(
    tracker: SvgRequestTracker? = null,
    responseDelayMillis: Long = 0L,
): HttpClient = HttpClient(createOfflineSvgMockEngine(tracker, responseDelayMillis))

/** Platform context required to initialize platform-default SVG [GlideCore] pipelines. */
interface SvgPlatformContext

/** Remembers a platform-appropriate [SvgPlatformContext] in Compose. */
@Composable expect fun rememberSvgPlatformContext(): SvgPlatformContext

/** Creates a live platform-native Ktor [HttpClientEngine] (CIO on Android and Desktop JVM). */
expect fun createPlatformHttpClientEngine(): HttpClientEngine

/** Creates a live platform-native Ktor [HttpClient] (CIO on Android and Desktop JVM). */
expect fun createPlatformHttpClient(): HttpClient

/**
 * Wraps this [HttpClientEngine] so non-HTTPS requests (including initial `http://` URLs and
 * `https://` -> `http://` redirects) are rejected before invoking [HttpClientEngine.execute].
 */
internal fun HttpClientEngine.requireHttpsEngine(): HttpClientEngine =
    HttpsOnlyHttpClientEngine(this)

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
        val protocol = data.url.protocol.name
        if (!protocol.equals(HTTPS_SCHEME, ignoreCase = true)) {
            throw IOException(
                "Cleartext or non-HTTPS traffic ($protocol) to ${data.url.host} is not " +
                    "permitted: HTTPS is required"
            )
        }
        return delegate.execute(data)
    }

    override fun close() {
        delegate.close()
    }
}

/**
 * Thread-safe Ktor [HttpClientEngine] that dynamically routes requests between an offline engine
 * and a lazily constructed live engine according to [isUseLiveClient], allowing a single
 * [GlideCore] and disk cache instance to stay open across `RemoteSvgMode` toggles.
 */
internal class SwitchingSvgHttpClientEngine(
    initialUseLiveClient: Boolean = false,
    private val offlineEngineFactory: () -> HttpClientEngine,
    private val liveEngineFactory: () -> HttpClientEngine = ::createPlatformHttpClientEngine,
) : HttpClientEngineBase("kmp-svg-switching") {
    private val stateLock = ReentrantLock()
    private var useLiveClient: Boolean = initialUseLiveClient
    private var engineClosed: Boolean = false
    private var offlineEngine: HttpClientEngine? = null
    private var liveEngine: HttpClientEngine? = null

    override val config: HttpClientEngineConfig = HttpClientEngineConfig()

    override val supportedCapabilities: Set<HttpClientEngineCapability<*>> =
        setOf(HttpTimeoutCapability)

    val isUseLiveClient: Boolean
        get() = stateLock.withLock { useLiveClient }

    val hasCreatedOfflineEngine: Boolean
        get() = stateLock.withLock { offlineEngine != null }

    val hasCreatedLiveEngine: Boolean
        get() = stateLock.withLock { liveEngine != null }

    fun setUseLiveClient(useLive: Boolean) {
        stateLock.withLock { useLiveClient = useLive }
    }

    @InternalAPI
    override suspend fun execute(data: HttpRequestData): HttpResponseData {
        val targetEngine = resolveTargetEngine()
        return targetEngine.execute(data)
    }

    override fun close() {
        val (offlineToClose, liveToClose) =
            stateLock.withLock {
                if (engineClosed) {
                    return
                }
                engineClosed = true
                val pair = offlineEngine to liveEngine
                offlineEngine = null
                liveEngine = null
                pair
            }
        try {
            super.close()
        } finally {
            try {
                offlineToClose?.close()
            } finally {
                liveToClose?.close()
            }
        }
    }

    private fun resolveTargetEngine(): HttpClientEngine =
        stateLock.withLock {
            if (engineClosed) {
                throw ClientEngineClosedException()
            }
            if (useLiveClient) {
                liveEngine ?: liveEngineFactory().also { created -> liveEngine = created }
            } else {
                offlineEngine ?: offlineEngineFactory().also { created -> offlineEngine = created }
            }
        }
}

/**
 * Creates a [GlideCore] instance configured with platform defaults, `:glide-ktor`'s `installKtor`,
 * `:glide-compose-resources`'s `installComposeResources`, and `registerSvgComponents` for local and
 * remote SVG rendering.
 */
expect fun createSvgGlideCore(
    platformContext: SvgPlatformContext,
    httpClient: HttpClient,
    closeClientOnShutdown: Boolean = false,
): GlideCore
