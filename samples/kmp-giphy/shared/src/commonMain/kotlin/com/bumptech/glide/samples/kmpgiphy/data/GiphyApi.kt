package com.bumptech.glide.samples.kmpgiphy.data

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

private const val CONTENT_TYPE_TEXT_PLAIN = "text/plain"

/** Offline deterministic catalog and search API for the KMP Giphy sample. */
object GiphyApi {
    const val BROKEN_GIF_ID: String = GiphyGifBytes.BROKEN_GIF_ID
    const val HTTP_ERROR_GIF_ID: String = GiphyGifBytes.HTTP_ERROR_GIF_ID

    /** Returns the deterministic offline catalog of trending and test-fixture GIFs. */
    fun defaultTrendingCatalog(): List<GiphyResult> = GiphyGifBytes.catalogResults

    /** Filters [catalog] case-insensitively by [query] across id, title, and tags. */
    fun search(
        query: String,
        catalog: List<GiphyResult> = defaultTrendingCatalog(),
    ): GiphySearchResult {
        val trimmed = query.trim()
        val matches =
            if (trimmed.isEmpty()) {
                catalog
            } else {
                catalog.filter { result -> matchesQuery(result, trimmed) }
            }
        return GiphySearchResult(data = matches)
    }

    /**
     * Resolves the primary rendition URL for [result] (`original -> fixedWidth -> fixedHeight`),
     * matching legacy `Api.getOriginalOrFallbackUrl`.
     */
    fun getOriginalOrFallbackUrl(result: GiphyResult?): String? =
        getOriginalOrFallbackImage(result)?.url

    internal fun getOriginalOrFallbackImage(result: GiphyResult?): GiphyImage? {
        if (result == null) {
            return null
        }
        return firstNonEmptyImage(
            result.images.original,
            result.images.fixedWidth,
            result.images.fixedHeight,
        )
    }

    private fun firstNonEmptyImage(
        first: GiphyImage,
        second: GiphyImage,
        third: GiphyImage,
    ): GiphyImage? =
        when {
            first.url.isNotEmpty() -> first
            second.url.isNotEmpty() -> second
            third.url.isNotEmpty() -> third
            else -> null
        }

    private fun matchesQuery(result: GiphyResult, query: String): Boolean =
        result.id.contains(query, ignoreCase = true) ||
            result.title.contains(query, ignoreCase = true) ||
            result.tags.any { tag ->
                tag.equals(query, ignoreCase = true) ||
                    tag.split('-', '_', ' ').any { token ->
                        token.startsWith(query, ignoreCase = true)
                    }
            }
}

/** Immutable snapshot of Ktor requests observed by [GiphyRequestTracker]. */
data class GiphyRequestStats(
    val totalRequests: Int = 0,
    val failedRequests: Int = 0,
    val requestedUrls: List<String> = emptyList(),
)

/**
 * Thread-safe pure-KMP tracker recording every Ktor request URL and outcome so both the Giphy UI
 * stats bar and automated tests can observe fetches and preloads deterministically.
 */
class GiphyRequestTracker {
    private val statsFlow = MutableStateFlow(GiphyRequestStats())

    /** Observable stream of request statistics for Compose UI rendering. */
    val stats: StateFlow<GiphyRequestStats> = statsFlow.asStateFlow()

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
        statsFlow.value = GiphyRequestStats()
    }
}

/**
 * Creates a deterministic offline Ktor [HttpClientEngine] backed exclusively by [GiphyGifBytes].
 *
 * Performs zero external network calls. Returns HTTP 500 for [GiphyApi.HTTP_ERROR_GIF_ID] or error
 * paths, HTTP 200 with corrupt GIF bytes for [GiphyApi.BROKEN_GIF_ID], and HTTP 404 for unknown
 * paths.
 */
fun createGiphyMockEngine(
    tracker: GiphyRequestTracker? = null,
    responseDelayMillis: Long = 0L,
): HttpClientEngine = MockEngine { request ->
    if (responseDelayMillis > 0L) {
        delay(responseDelayMillis)
    }
    val urlString = request.url.toString()
    val path = request.url.encodedPath
    val payload = GiphyGifBytes.payloadForUrlPath(path)
    when {
        payload != null -> {
            tracker?.record(url = urlString, succeeded = true)
            respond(
                content = payload.first,
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, payload.second),
            )
        }
        path.contains(GiphyApi.HTTP_ERROR_GIF_ID, ignoreCase = true) ||
            path.contains("error", ignoreCase = true) -> {
            tracker?.record(url = urlString, succeeded = false)
            respond(
                content = "Simulated offline HTTP 500 error for $path",
                status = HttpStatusCode.InternalServerError,
                headers = headersOf(HttpHeaders.ContentType, CONTENT_TYPE_TEXT_PLAIN),
            )
        }
        else -> {
            tracker?.record(url = urlString, succeeded = false)
            respond(
                content = "Unknown offline Giphy fixture path: $path",
                status = HttpStatusCode.NotFound,
                headers = headersOf(HttpHeaders.ContentType, CONTENT_TYPE_TEXT_PLAIN),
            )
        }
    }
}

/** Creates an offline Ktor [HttpClient] backed by [createGiphyMockEngine]. */
fun createGiphyOfflineHttpClient(
    tracker: GiphyRequestTracker? = null,
    responseDelayMillis: Long = 0L,
): HttpClient = HttpClient(createGiphyMockEngine(tracker, responseDelayMillis))
