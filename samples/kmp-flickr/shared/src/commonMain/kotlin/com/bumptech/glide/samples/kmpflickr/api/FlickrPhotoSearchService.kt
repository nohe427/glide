package com.bumptech.glide.samples.kmpflickr.api

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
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

/** Classification of HTTP requests observed by [FlickrRequestTracker]. */
enum class FlickrRequestKind {
    API_SEARCH,
    API_RECENT,
    PHOTO_THUMBNAIL,
    PHOTO_MEDIUM,
    PHOTO_FULL,
    PHOTO_OTHER,
    UNKNOWN,
}

/** Single recorded HTTP request event captured by [FlickrRequestTracker]. */
data class FlickrRequestRecord(
    val url: String,
    val kind: FlickrRequestKind,
    val statusCode: Int,
    val succeeded: Boolean,
    val sizeKey: String? = null,
)

/** Immutable snapshot of Ktor requests observed by [FlickrRequestTracker]. */
data class FlickrRequestStats(
    val totalRequests: Int = 0,
    val failedRequests: Int = 0,
    val apiRequests: Int = 0,
    val imageRequests: Int = 0,
    val thumbnailRequests: Int = 0,
    val fullResRequests: Int = 0,
    val requestedUrls: List<String> = emptyList(),
    val records: List<FlickrRequestRecord> = emptyList(),
)

/**
 * Thread-safe pure-KMP tracker recording Flickr API and static image HTTP requests so UI stats bars
 * and automated tests can assert search filtering, thumbnail vs full-res loads, error fixtures, and
 * preloading behavior deterministically.
 */
class FlickrRequestTracker {
    private val statsFlow = MutableStateFlow(FlickrRequestStats())

    /** Observable stream of request statistics for Compose UI rendering. */
    val stats: StateFlow<FlickrRequestStats> = statsFlow.asStateFlow()

    val totalRequests: Int
        get() = statsFlow.value.totalRequests

    val failedRequests: Int
        get() = statsFlow.value.failedRequests

    val apiRequests: Int
        get() = statsFlow.value.apiRequests

    val imageRequests: Int
        get() = statsFlow.value.imageRequests

    val thumbnailRequests: Int
        get() = statsFlow.value.thumbnailRequests

    val fullResRequests: Int
        get() = statsFlow.value.fullResRequests

    val requestedUrls: List<String>
        get() = statsFlow.value.requestedUrls

    val records: List<FlickrRequestRecord>
        get() = statsFlow.value.records

    /** Records a completed request for [url] with [kind], [statusCode], and outcome. */
    fun record(
        url: String,
        kind: FlickrRequestKind,
        statusCode: Int,
        succeeded: Boolean,
        sizeKey: String? = null,
    ) {
        val entry =
            FlickrRequestRecord(
                url = url,
                kind = kind,
                statusCode = statusCode,
                succeeded = succeeded,
                sizeKey = sizeKey,
            )
        val isApi = kind == FlickrRequestKind.API_SEARCH || kind == FlickrRequestKind.API_RECENT
        val isImage =
            kind == FlickrRequestKind.PHOTO_THUMBNAIL ||
                kind == FlickrRequestKind.PHOTO_MEDIUM ||
                kind == FlickrRequestKind.PHOTO_FULL ||
                kind == FlickrRequestKind.PHOTO_OTHER
        statsFlow.update { current ->
            current.copy(
                totalRequests = current.totalRequests + 1,
                failedRequests = current.failedRequests + if (succeeded) 0 else 1,
                apiRequests = current.apiRequests + if (isApi) 1 else 0,
                imageRequests = current.imageRequests + if (isImage) 1 else 0,
                thumbnailRequests =
                    current.thumbnailRequests +
                        if (kind == FlickrRequestKind.PHOTO_THUMBNAIL) 1 else 0,
                fullResRequests =
                    current.fullResRequests + if (kind == FlickrRequestKind.PHOTO_FULL) 1 else 0,
                requestedUrls = current.requestedUrls + url,
                records = current.records + entry,
            )
        }
    }

    /** Clears all recorded request counters and URL history. */
    fun reset() {
        statsFlow.value = FlickrRequestStats()
    }
}

/**
 * Creates a deterministic offline Ktor [MockEngine] serving both:
 * 1. `jsonFlickrApi(...)` JSONP search/recent responses filtered from [catalog], and
 * 2. Valid resolution-tiered RGBA PNG bytes (or HTTP 500 on error fixtures) for static photo URLs.
 *
 * Performs zero external network calls. Supports optional artificial delays (including separate
 * [thumbnailDelayMillis] and [fullResDelayMillis] for progressive thumbnail testing) and optional
 * [onBeforeResponse] suspending hook for deterministic test synchronization.
 */
@Suppress("LongParameterList")
fun createOfflineFlickrMockEngine(
    catalog: List<FlickrPhotoFixture> = FlickrFixtures.defaultCatalog(),
    tracker: FlickrRequestTracker? = null,
    responseDelayMillis: Long = 0L,
    apiDelayMillis: Long = responseDelayMillis,
    thumbnailDelayMillis: Long = responseDelayMillis,
    fullResDelayMillis: Long = responseDelayMillis,
    simulateApiErrorOnQuery: String? = FlickrFixtures.SIMULATED_API_ERROR_QUERY,
    onBeforeResponse: (suspend (HttpRequestData) -> Unit)? = null,
): MockEngine = MockEngine { request ->
    onBeforeResponse?.invoke(request)
    val urlString = request.url.toString()
    val path = request.url.encodedPath
    when {
        isFlickrRestEndpoint(request) -> {
            if (apiDelayMillis > 0L) {
                delay(apiDelayMillis)
            }
            handleApiRequest(
                request = request,
                urlString = urlString,
                catalog = catalog,
                tracker = tracker,
                simulateApiErrorOnQuery = simulateApiErrorOnQuery,
            )
        }
        FlickrFixtures.extractSizeKey(path) != null || FlickrFixtures.isErrorPath(path) -> {
            val sizeKey = FlickrFixtures.extractSizeKey(path)
            val delayMs = resolveImageDelay(sizeKey, thumbnailDelayMillis, fullResDelayMillis)
            if (delayMs > 0L) {
                delay(delayMs)
            }
            handlePhotoRequest(
                path = path,
                urlString = urlString,
                sizeKey = sizeKey,
                catalog = catalog,
                tracker = tracker,
            )
        }
        else -> {
            tracker?.record(
                url = urlString,
                kind = FlickrRequestKind.UNKNOWN,
                statusCode = HttpStatusCode.NotFound.value,
                succeeded = false,
            )
            respond(
                content = "Unknown offline Flickr path: $path",
                status = HttpStatusCode.NotFound,
                headers = headersOf(HttpHeaders.ContentType, CONTENT_TYPE_TEXT_PLAIN),
            )
        }
    }
}

private fun isFlickrRestEndpoint(request: HttpRequestData): Boolean =
    request.url.host.equals(FLICKR_API_HOST, ignoreCase = true) &&
        request.url.encodedPath.startsWith(FLICKR_API_PATH_PREFIX)

private fun resolveImageDelay(
    sizeKey: String?,
    thumbnailDelayMillis: Long,
    fullResDelayMillis: Long,
): Long =
    if (sizeKey != null && FlickrFixtures.isThumbnailSizeKey(sizeKey)) {
        thumbnailDelayMillis
    } else {
        fullResDelayMillis
    }

private fun MockRequestHandleScope.handleApiRequest(
    request: HttpRequestData,
    urlString: String,
    catalog: List<FlickrPhotoFixture>,
    tracker: FlickrRequestTracker?,
    simulateApiErrorOnQuery: String?,
): HttpResponseData =
    when (request.url.parameters["method"]) {
        METHOD_RECENT -> handleRecentApiRequest(urlString, catalog, tracker)
        METHOD_SEARCH ->
            handleSearchApiRequest(request, urlString, catalog, tracker, simulateApiErrorOnQuery)
        else -> {
            tracker?.record(
                url = urlString,
                kind = FlickrRequestKind.UNKNOWN,
                statusCode = HttpStatusCode.BadRequest.value,
                succeeded = false,
            )
            respond(
                content = UNKNOWN_METHOD_BODY,
                status = HttpStatusCode.BadRequest,
                headers = headersOf(HttpHeaders.ContentType, CONTENT_TYPE_JSON),
            )
        }
    }

private fun MockRequestHandleScope.handleRecentApiRequest(
    urlString: String,
    catalog: List<FlickrPhotoFixture>,
    tracker: FlickrRequestTracker?,
): HttpResponseData {
    val payload = FlickrFixtures.toJsonFlickrApiResponse(catalog.map { it.photo })
    tracker?.record(
        url = urlString,
        kind = FlickrRequestKind.API_RECENT,
        statusCode = HttpStatusCode.OK.value,
        succeeded = true,
    )
    return respond(
        content = payload,
        status = HttpStatusCode.OK,
        headers = headersOf(HttpHeaders.ContentType, CONTENT_TYPE_JSON),
    )
}

private fun MockRequestHandleScope.handleSearchApiRequest(
    request: HttpRequestData,
    urlString: String,
    catalog: List<FlickrPhotoFixture>,
    tracker: FlickrRequestTracker?,
    simulateApiErrorOnQuery: String?,
): HttpResponseData {
    val queryText = request.url.parameters["text"]?.trim().orEmpty()
    val shouldSimulateError =
        simulateApiErrorOnQuery != null &&
            queryText.equals(simulateApiErrorOnQuery, ignoreCase = true)
    return if (shouldSimulateError) {
        tracker?.record(
            url = urlString,
            kind = FlickrRequestKind.API_SEARCH,
            statusCode = HttpStatusCode.InternalServerError.value,
            succeeded = false,
        )
        respond(
            content = SIMULATED_API_ERROR_BODY,
            status = HttpStatusCode.InternalServerError,
            headers = headersOf(HttpHeaders.ContentType, CONTENT_TYPE_JSON),
        )
    } else {
        val filtered = FlickrFixtures.filterCatalog(queryText, catalog).map { it.photo }
        val payload = FlickrFixtures.toJsonFlickrApiResponse(filtered)
        tracker?.record(
            url = urlString,
            kind = FlickrRequestKind.API_SEARCH,
            statusCode = HttpStatusCode.OK.value,
            succeeded = true,
        )
        respond(
            content = payload,
            status = HttpStatusCode.OK,
            headers = headersOf(HttpHeaders.ContentType, CONTENT_TYPE_JSON),
        )
    }
}

private fun MockRequestHandleScope.handlePhotoRequest(
    path: String,
    urlString: String,
    sizeKey: String?,
    catalog: List<FlickrPhotoFixture>,
    tracker: FlickrRequestTracker?,
): HttpResponseData {
    val kind = classifyPhotoKind(sizeKey)
    val bytes = FlickrFixtures.imageBytesForPath(path, catalog)
    return if (bytes != null) {
        tracker?.record(
            url = urlString,
            kind = kind,
            statusCode = HttpStatusCode.OK.value,
            succeeded = true,
            sizeKey = sizeKey,
        )
        respond(
            content = bytes,
            status = HttpStatusCode.OK,
            headers = headersOf(HttpHeaders.ContentType, CONTENT_TYPE_PNG),
        )
    } else {
        tracker?.record(
            url = urlString,
            kind = kind,
            statusCode = HttpStatusCode.InternalServerError.value,
            succeeded = false,
            sizeKey = sizeKey,
        )
        respond(
            content = "Simulated offline photo failure for $path",
            status = HttpStatusCode.InternalServerError,
            headers = headersOf(HttpHeaders.ContentType, CONTENT_TYPE_TEXT_PLAIN),
        )
    }
}

private fun classifyPhotoKind(sizeKey: String?): FlickrRequestKind =
    when {
        sizeKey == null -> FlickrRequestKind.PHOTO_OTHER
        FlickrFixtures.isThumbnailSizeKey(sizeKey) -> FlickrRequestKind.PHOTO_THUMBNAIL
        sizeKey == "m" || sizeKey == "n" -> FlickrRequestKind.PHOTO_MEDIUM
        FlickrFixtures.isFullResSizeKey(sizeKey) -> FlickrRequestKind.PHOTO_FULL
        else -> FlickrRequestKind.PHOTO_OTHER
    }

/**
 * Multiplatform Flickr search service backed by a Ktor [HttpClient] and [PhotoJsonStringParser].
 *
 * Works identically against the deterministic offline `MockEngine` ([offline]) or live Flickr HTTP
 * endpoints ([live]), mirroring legacy `Api`'s last-query caching (`forceRefresh` bypasses cache).
 */
class FlickrPhotoSearchService(
    private val httpClient: HttpClient,
    val isOffline: Boolean = false,
    private val ownsHttpClient: Boolean = false,
    private val parser: PhotoJsonStringParser = PhotoJsonStringParser(),
    private val tracker: FlickrRequestTracker? = null,
    private val recordApiRequestsDirectly: Boolean = false,
) : AutoCloseable {
    private data class QueryResult(
        val query: Query,
        val requestUrl: String,
        val photos: List<FlickrPhoto>,
    )

    private val cacheLock = ReentrantLock()
    private var lastQueryResult: QueryResult? = null

    /** Executes [query] over Ktor and parses the returned `jsonFlickrApi(...)` payload. */
    suspend fun search(query: Query, forceRefresh: Boolean = false): List<FlickrPhoto> {
        val requestUrl = query.url
        if (!forceRefresh) {
            val cached = cacheLock.withLock { lastQueryResult }
            if (cached != null && cached.query == query && cached.requestUrl == requestUrl) {
                return cached.photos
            }
        }
        return executeNetworkSearch(query, requestUrl)
    }

    @Suppress("TooGenericExceptionCaught", "ThrowsCount")
    private suspend fun executeNetworkSearch(query: Query, requestUrl: String): List<FlickrPhoto> {
        val kind =
            if (query is RecentQuery) FlickrRequestKind.API_RECENT else FlickrRequestKind.API_SEARCH
        var responseStatusCode = 0
        var recordedOutcome = false
        try {
            val response = httpClient.get(requestUrl)
            responseStatusCode = response.status.value
            val body = response.bodyAsText()
            if (!response.status.isSuccess()) {
                recordedOutcome = true
                recordApiOutcomeIfNeeded(requestUrl, kind, responseStatusCode, succeeded = false)
                throw FlickrApiException(
                    message = "Flickr API HTTP $responseStatusCode for ${query.description}",
                    httpStatusCode = responseStatusCode,
                )
            }
            val parsed = parser.parse(body)
            recordedOutcome = true
            recordApiOutcomeIfNeeded(requestUrl, kind, responseStatusCode, succeeded = true)
            cacheLock.withLock {
                lastQueryResult =
                    QueryResult(query = query, requestUrl = requestUrl, photos = parsed)
            }
            return parsed
        } catch (e: CancellationException) {
            throw e
        } catch (e: FlickrApiException) {
            cacheLock.withLock { lastQueryResult = null }
            if (!recordedOutcome) {
                recordedOutcome = true
                recordApiOutcomeIfNeeded(
                    requestUrl,
                    kind,
                    statusCode = e.httpStatusCode ?: responseStatusCode,
                    succeeded = false,
                )
            }
            throw e
        } catch (e: Exception) {
            cacheLock.withLock { lastQueryResult = null }
            if (!recordedOutcome) {
                recordedOutcome = true
                recordApiOutcomeIfNeeded(
                    requestUrl,
                    kind,
                    statusCode = responseStatusCode,
                    succeeded = false,
                )
            }
            throw FlickrApiException(
                message = "Flickr search failed for '${query.description}': ${e.message}",
                cause = e,
            )
        }
    }

    private fun recordApiOutcomeIfNeeded(
        url: String,
        kind: FlickrRequestKind,
        statusCode: Int,
        succeeded: Boolean,
    ) {
        if (recordApiRequestsDirectly) {
            tracker?.record(url = url, kind = kind, statusCode = statusCode, succeeded = succeeded)
        }
    }

    /**
     * Executes a text search for [queryText]; blank queries clear cache and return `emptyList()`.
     */
    suspend fun search(
        queryText: String,
        requireSafeOverQuality: Boolean = false,
        forceRefresh: Boolean = false,
    ): List<FlickrPhoto> {
        val trimmed = queryText.trim()
        if (trimmed.isEmpty()) {
            clearCache()
            return emptyList()
        }
        val base = SearchQuery(trimmed)
        val effective = if (requireSafeOverQuality) base.requireSafeOverQuality() else base
        return search(effective, forceRefresh = forceRefresh)
    }

    /** Fetches recent photos via [RecentQuery]. */
    suspend fun getRecent(forceRefresh: Boolean = false): List<FlickrPhoto> =
        search(RecentQuery, forceRefresh = forceRefresh)

    /** Clears the last cached query result. */
    fun clearCache() {
        cacheLock.withLock { lastQueryResult = null }
    }

    /** Closes the owned [HttpClient], if ownership was transferred at creation time. */
    override fun close() {
        if (ownsHttpClient) {
            httpClient.close()
        }
    }

    companion object {
        /**
         * Creates an offline [FlickrPhotoSearchService] backed by [createOfflineFlickrMockEngine].
         */
        fun offline(
            catalog: List<FlickrPhotoFixture> = FlickrFixtures.defaultCatalog(),
            tracker: FlickrRequestTracker? = null,
            responseDelayMillis: Long = 0L,
            parser: PhotoJsonStringParser = PhotoJsonStringParser(),
        ): FlickrPhotoSearchService {
            val client =
                HttpClient(
                    createOfflineFlickrMockEngine(
                        catalog = catalog,
                        tracker = tracker,
                        responseDelayMillis = responseDelayMillis,
                    )
                )
            return FlickrPhotoSearchService(
                httpClient = client,
                isOffline = true,
                ownsHttpClient = true,
                parser = parser,
                tracker = tracker,
                recordApiRequestsDirectly = false,
            )
        }

        /**
         * Creates a live [FlickrPhotoSearchService] backed by a caller-supplied Ktor [httpClient].
         */
        fun live(
            httpClient: HttpClient,
            ownsHttpClient: Boolean = false,
            tracker: FlickrRequestTracker? = null,
            parser: PhotoJsonStringParser = PhotoJsonStringParser(),
        ): FlickrPhotoSearchService =
            FlickrPhotoSearchService(
                httpClient = httpClient,
                isOffline = false,
                ownsHttpClient = ownsHttpClient,
                parser = parser,
                tracker = tracker,
                recordApiRequestsDirectly = tracker != null,
            )
    }
}

private const val FLICKR_API_HOST = "api.flickr.com"
private const val FLICKR_API_PATH_PREFIX = "/services/rest"
private const val METHOD_RECENT = "flickr.photos.getRecent"
private const val METHOD_SEARCH = "flickr.photos.search"
private const val CONTENT_TYPE_JSON = "application/json; charset=utf-8"
private const val CONTENT_TYPE_PNG = "image/png"
private const val CONTENT_TYPE_TEXT_PLAIN = "text/plain; charset=utf-8"
private const val SIMULATED_API_ERROR_BODY =
    """jsonFlickrApi({"stat":"fail","code":100,"message":"Simulated Flickr API error"})"""
private const val UNKNOWN_METHOD_BODY =
    """jsonFlickrApi({"stat":"fail","code":112,"message":"Method not found"})"""
