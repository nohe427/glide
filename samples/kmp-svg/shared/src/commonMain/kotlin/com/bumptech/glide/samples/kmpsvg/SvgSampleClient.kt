package com.bumptech.glide.samples.kmpsvg

import androidx.compose.runtime.Composable
import com.bumptech.glide.core.GlideCore
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

private const val TEXT_PLAIN_CONTENT_TYPE = "text/plain"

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

/** Creates a live platform-native Ktor [HttpClient] (CIO on Android and Desktop JVM). */
expect fun createPlatformHttpClient(): HttpClient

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
