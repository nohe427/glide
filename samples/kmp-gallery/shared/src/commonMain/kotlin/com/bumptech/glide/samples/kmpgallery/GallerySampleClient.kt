package com.bumptech.glide.samples.kmpgallery

import androidx.compose.runtime.Composable
import com.bumptech.glide.core.GlideCore
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.plugin
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.http.isSuccess
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Immutable snapshot of Ktor requests observed by [GalleryRequestTracker]. */
data class GalleryRequestStats(
    val totalRequests: Int = 0,
    val failedRequests: Int = 0,
    val requestedUrls: List<String> = emptyList(),
)

/**
 * Thread-safe pure-KMP tracker recording every Ktor request URL and outcome so both the gallery UI
 * stats bar and automated tests can observe network fetches and preloads deterministically.
 */
class GalleryRequestTracker {
    private val statsFlow = MutableStateFlow(GalleryRequestStats())

    /** Observable stream of request statistics for Compose UI rendering. */
    val stats: StateFlow<GalleryRequestStats> = statsFlow.asStateFlow()

    /** Total number of requests received by the offline mock engine. */
    val totalRequests: Int
        get() = statsFlow.value.totalRequests

    /** Number of failed (non-200) requests received by the offline mock engine. */
    val failedRequests: Int
        get() = statsFlow.value.failedRequests

    /** Ordered snapshot of all requested URLs. */
    val requestedUrls: List<String>
        get() = statsFlow.value.requestedUrls

    /** Records a completed request to [url] with [succeeded] status. */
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
        statsFlow.value = GalleryRequestStats()
    }
}

/**
 * Creates a deterministic offline Ktor [MockEngine] backed exclusively by [SampleFixtures].
 *
 * Performs zero external network calls. Returns HTTP 500 for deterministic error fixture paths and
 * HTTP 404 for unknown paths.
 */
fun createOfflineMockEngine(
    tracker: GalleryRequestTracker? = null,
    responseDelayMillis: Long = 0L,
): HttpClientEngine = MockEngine { request ->
    if (responseDelayMillis > 0L) {
        delay(responseDelayMillis)
    }
    val urlString = request.url.toString()
    val path = request.url.encodedPath
    val payload = SampleFixtures.payloadForPath(path)
    if (payload != null) {
        tracker?.record(url = urlString, succeeded = true)
        respond(
            content = payload.first,
            status = HttpStatusCode.OK,
            headers = headersOf(HttpHeaders.ContentType, payload.second),
        )
    } else if (path.lowercase().contains("error")) {
        tracker?.record(url = urlString, succeeded = false)
        respond(
            content = "Simulated offline fixture error for $path",
            status = HttpStatusCode.InternalServerError,
            headers = headersOf(HttpHeaders.ContentType, SampleImageFormat.ERROR.contentType),
        )
    } else {
        tracker?.record(url = urlString, succeeded = false)
        respond(
            content = "Unknown offline fixture path: $path",
            status = HttpStatusCode.NotFound,
            headers = headersOf(HttpHeaders.ContentType, SampleImageFormat.ERROR.contentType),
        )
    }
}

/** Creates an offline Ktor [HttpClient] backed by [createOfflineMockEngine]. */
fun createOfflineHttpClient(
    tracker: GalleryRequestTracker? = null,
    responseDelayMillis: Long = 0L,
): HttpClient = HttpClient(createOfflineMockEngine(tracker, responseDelayMillis))

/**
 * Installs an [HttpSend] interceptor on this [HttpClient] recording every completed or failed HTTP
 * request into [tracker] while preserving coroutine cancellation.
 */
@Suppress("TooGenericExceptionCaught")
internal fun HttpClient.withGalleryRequestTracker(tracker: GalleryRequestTracker?): HttpClient {
    if (tracker != null) {
        plugin(HttpSend).intercept { request ->
            val url = request.url.buildString()
            try {
                val call = execute(request)
                tracker.record(url = url, succeeded = call.response.status.isSuccess())
                call
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                tracker.record(url = url, succeeded = false)
                throw t
            }
        }
    }
    return this
}

/**
 * Creates a live platform-native Ktor [HttpClient] (CIO on Android/Desktop, Darwin on iOS, Js on
 * WasmJs), optionally wiring [tracker] into Ktor's `HttpSend` pipeline.
 */
expect fun createPlatformHttpClient(tracker: GalleryRequestTracker? = null): HttpClient

/** Platform context required to initialize platform-default [GlideCore] pipelines. */
interface GalleryPlatformContext

/** Remembers a platform-appropriate [GalleryPlatformContext] in Compose. */
@Composable expect fun rememberGalleryPlatformContext(): GalleryPlatformContext

/**
 * Creates a [GlideCore] instance configured with platform defaults (`withAndroidDefaults`,
 * `withJvmDefaults`, `withAppleDefaults`, or `withWasmDefaults`), `:glide-ktor`'s
 * `installKtor(httpClient)`, and `:glide-compose-resources`'s `installComposeResources(...)`.
 */
expect fun createSampleGlideCore(
    platformContext: GalleryPlatformContext,
    httpClient: HttpClient,
    closeClientOnShutdown: Boolean = false,
): GlideCore
