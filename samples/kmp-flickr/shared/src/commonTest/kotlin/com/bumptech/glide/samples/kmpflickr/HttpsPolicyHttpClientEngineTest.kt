package com.bumptech.glide.samples.kmpflickr

import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.concurrent.AtomicInt
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.samples.kmpflickr.api.FlickrApi
import com.bumptech.glide.samples.kmpflickr.api.FlickrApiException
import com.bumptech.glide.samples.kmpflickr.api.FlickrFixtures
import com.bumptech.glide.samples.kmpflickr.api.FlickrPhotoSearchService
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okio.IOException

/**
 * Verifies [requireHttpsEngine] rejects initial non-HTTPS URLs and `https://` -> `http://`
 * redirects before invoking the delegate [io.ktor.client.engine.HttpClientEngine], while allowing
 * valid `https://` requests and `https://` -> `https://` redirects across both `:glide-ktor` and
 * [FlickrPhotoSearchService].
 */
abstract class HttpsPolicyHttpClientEngineTest {
    protected abstract fun createPlatformContext(): FlickrPlatformContext

    protected open fun cleanupPlatformContext(context: FlickrPlatformContext) = Unit

    @Test
    fun requireHttpsEngineRejectsInitialHttpWithoutCallingDelegateAndAllowsHttps() = runTest {
        val delegateHits = AtomicInt(0)
        val photo = FlickrFixtures.PRIMARY_PHOTO
        val mockEngine = createHttpsOnlyMockEngine(delegateHits = delegateHits, photo = photo)
        val wrappedEngine = mockEngine.requireHttpsEngine()
        val client = HttpClient(wrappedEngine)
        val platformContext = createPlatformContext()
        val core =
            createFlickrGlideCore(
                platformContext = platformContext,
                httpClient = client,
                closeClientOnShutdown = true,
            )
        val searchService = FlickrPhotoSearchService.live(httpClient = client)
        try {
            FlickrApi.setApiKey("https-policy-test-key")
            assertIs<GlideResult.Failure>(
                core.execute(ImageRequest(HTTP_BLOCKED_IMAGE_URL, PlatformImage::class))
            )
            assertFailsWith<IOException> { client.get(HTTP_BLOCKED_IMAGE_URL) }
            assertFailsWith<IOException> { client.get(HTTP_BLOCKED_API_URL) }
            assertEquals(0, delegateHits.value)

            val allowedResult =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(ImageRequest(HTTPS_VALID_IMAGE_URL, PlatformImage::class))
                )
            allowedResult.use { success -> assertEquals(CoreDataSource.REMOTE, success.dataSource) }
            assertEquals(1, delegateHits.value)

            val searchResults = searchService.search(FlickrFixtures.DEFAULT_SEARCH_TERM)
            assertEquals(listOf(photo), searchResults)
            assertEquals(EXPECTED_TWO_HITS, delegateHits.value)
        } finally {
            FlickrApi.resetApiKeyForTest()
            searchService.close()
            withContext(NonCancellable) { core.clearDiskCache() }
            core.shutdown()
            wrappedEngine.close()
            cleanupPlatformContext(platformContext)
        }
    }

    private fun createHttpsOnlyMockEngine(
        delegateHits: AtomicInt,
        photo: com.bumptech.glide.samples.kmpflickr.api.FlickrPhoto,
    ): MockEngine {
        val validBytes = requireNotNull(FlickrFixtures.imageBytesForPath(VALID_IMAGE_PATH))
        val apiPayload = FlickrFixtures.toJsonFlickrApiResponse(listOf(photo))
        return MockEngine { request ->
            delegateHits.incrementAndGet()
            when {
                request.url.toString() == HTTPS_VALID_IMAGE_URL ->
                    respond(
                        content = validBytes,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, PNG_CONTENT_TYPE),
                    )
                request.url.host == FLICKR_API_HOST ->
                    respond(
                        content = apiPayload,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, JSON_CONTENT_TYPE),
                    )
                else ->
                    respond(
                        content = "Unexpected url: ${request.url}",
                        status = HttpStatusCode.NotFound,
                        headers = headersOf(HttpHeaders.ContentType, TEXT_PLAIN_CONTENT_TYPE),
                    )
            }
        }
    }

    @Test
    fun requireHttpsEngineRejectsNonHttpSchemesBeforeCallingDelegate() = runTest {
        val delegateHits = AtomicInt(0)
        val mockEngine = MockEngine { request ->
            delegateHits.incrementAndGet()
            respond(
                content = "Unexpected url: ${request.url}",
                status = HttpStatusCode.NotFound,
                headers = headersOf(HttpHeaders.ContentType, TEXT_PLAIN_CONTENT_TYPE),
            )
        }
        val wrappedEngine = mockEngine.requireHttpsEngine()
        val client = HttpClient(wrappedEngine)
        try {
            for (blockedUrl in listOf(WS_BLOCKED_URL, FTP_BLOCKED_URL, FILE_BLOCKED_URL)) {
                assertFailsWith<IOException> { client.get(blockedUrl) }
            }
            assertEquals(0, delegateHits.value)
        } finally {
            client.close()
            wrappedEngine.close()
        }
    }

    @Test
    fun requireHttpsEngineRejectsHttpsToHttpRedirectAcrossGlideCoreAndDirectHttpClient() = runTest {
        val redirectStatuses =
            listOf(
                HttpStatusCode.MovedPermanently,
                HttpStatusCode.Found,
                HttpStatusCode.SeeOther,
                HttpStatusCode.TemporaryRedirect,
                HttpStatusCode.PermanentRedirect,
            )
        for (status in redirectStatuses) {
            verifyHttpsToHttpRedirectRejected(status)
        }
    }

    @Test
    fun requireHttpsEngineAllowsHttpsToHttpsRedirect() = runTest {
        val requestedUrls = mutableListOf<String>()
        val validBytes = requireNotNull(FlickrFixtures.imageBytesForPath(VALID_IMAGE_PATH))
        val mockEngine = MockEngine { request ->
            val url = request.url.toString()
            requestedUrls.add(url)
            when (url) {
                HTTPS_REDIRECT_START_URL ->
                    respond(
                        content = ByteArray(0),
                        status = HttpStatusCode.Found,
                        headers = headersOf(HttpHeaders.Location, HTTPS_VALID_IMAGE_URL),
                    )
                HTTPS_VALID_IMAGE_URL ->
                    respond(
                        content = validBytes,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, PNG_CONTENT_TYPE),
                    )
                else ->
                    respond(
                        content = "Unexpected url: $url",
                        status = HttpStatusCode.NotFound,
                        headers = headersOf(HttpHeaders.ContentType, TEXT_PLAIN_CONTENT_TYPE),
                    )
            }
        }
        val wrappedEngine = mockEngine.requireHttpsEngine()
        val platformContext = createPlatformContext()
        val core =
            createFlickrGlideCore(
                platformContext = platformContext,
                httpClient = HttpClient(wrappedEngine),
                closeClientOnShutdown = true,
            )
        try {
            val result =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(ImageRequest(HTTPS_REDIRECT_START_URL, PlatformImage::class))
                )
            result.use { success -> assertEquals(CoreDataSource.REMOTE, success.dataSource) }
            assertEquals(listOf(HTTPS_REDIRECT_START_URL, HTTPS_VALID_IMAGE_URL), requestedUrls)
        } finally {
            withContext(NonCancellable) { core.clearDiskCache() }
            core.shutdown()
            wrappedEngine.close()
            cleanupPlatformContext(platformContext)
        }
    }

    private suspend fun verifyHttpsToHttpRedirectRejected(status: HttpStatusCode) {
        val httpsHopHits = AtomicInt(0)
        val httpTargetHits = AtomicInt(0)
        val wrappedEngine =
            createDowngradeRedirectMockEngine(status, httpsHopHits, httpTargetHits)
                .requireHttpsEngine()
        val client = HttpClient(wrappedEngine)
        val permissiveRedirectClient =
            HttpClient(wrappedEngine) { install(HttpRedirect) { allowHttpsDowngrade = true } }
        val permissiveSearchService =
            FlickrPhotoSearchService.live(httpClient = permissiveRedirectClient)
        val platformContext = createPlatformContext()
        val core =
            createFlickrGlideCore(
                platformContext = platformContext,
                httpClient = client,
                closeClientOnShutdown = true,
            )
        try {
            val result = core.execute(ImageRequest(HTTPS_REDIRECT_START_URL, PlatformImage::class))
            assertIs<GlideResult.Failure>(result)
            assertEquals(1, httpsHopHits.value)
            assertEquals(0, httpTargetHits.value)

            val defaultDirectResponse = client.get(HTTPS_REDIRECT_START_URL)
            assertEquals(status, defaultDirectResponse.status)
            assertEquals(EXPECTED_TWO_HITS, httpsHopHits.value)
            assertEquals(0, httpTargetHits.value)

            assertFailsWith<IOException> { permissiveRedirectClient.get(HTTPS_REDIRECT_START_URL) }
            assertEquals(EXPECTED_THREE_HITS, httpsHopHits.value)
            assertEquals(0, httpTargetHits.value)

            assertFailsWith<FlickrApiException> {
                permissiveSearchService.search(FlickrFixtures.DEFAULT_SEARCH_TERM)
            }
            assertEquals(EXPECTED_FOUR_HITS, httpsHopHits.value)
            assertEquals(0, httpTargetHits.value)
        } finally {
            permissiveSearchService.close()
            withContext(NonCancellable) { core.clearDiskCache() }
            core.shutdown()
            permissiveRedirectClient.close()
            wrappedEngine.close()
            cleanupPlatformContext(platformContext)
        }
    }

    private fun createDowngradeRedirectMockEngine(
        status: HttpStatusCode,
        httpsHopHits: AtomicInt,
        httpTargetHits: AtomicInt,
    ): MockEngine {
        val validBytes = requireNotNull(FlickrFixtures.imageBytesForPath(VALID_IMAGE_PATH))
        return MockEngine { request ->
            val url = request.url.toString()
            when {
                url == HTTPS_REDIRECT_START_URL -> {
                    httpsHopHits.incrementAndGet()
                    respond(
                        content = ByteArray(0),
                        status = status,
                        headers = headersOf(HttpHeaders.Location, HTTP_BLOCKED_IMAGE_URL),
                    )
                }
                request.url.protocol.name == "https" && request.url.host == FLICKR_API_HOST -> {
                    httpsHopHits.incrementAndGet()
                    respond(
                        content = ByteArray(0),
                        status = status,
                        headers = headersOf(HttpHeaders.Location, HTTP_BLOCKED_API_URL),
                    )
                }
                url == HTTP_BLOCKED_IMAGE_URL -> {
                    httpTargetHits.incrementAndGet()
                    respond(
                        content = validBytes,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, PNG_CONTENT_TYPE),
                    )
                }
                url == HTTP_BLOCKED_API_URL -> {
                    httpTargetHits.incrementAndGet()
                    respond(
                        content =
                            FlickrFixtures.toJsonFlickrApiResponse(
                                listOf(FlickrFixtures.PRIMARY_PHOTO)
                            ),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, JSON_CONTENT_TYPE),
                    )
                }
                else ->
                    respond(
                        content = "Unexpected url: ${request.url}",
                        status = HttpStatusCode.NotFound,
                        headers = headersOf(HttpHeaders.ContentType, TEXT_PLAIN_CONTENT_TYPE),
                    )
            }
        }
    }

    private companion object {
        private const val VALID_IMAGE_PATH = "/65535/5001001_a1b2c3_b.jpg"
        private const val FLICKR_API_HOST = "api.flickr.com"
        private const val HTTPS_VALID_IMAGE_URL =
            "https://farm66.staticflickr.com/65535/5001001_a1b2c3_b.jpg"
        private const val HTTPS_REDIRECT_START_URL =
            "https://farm66.staticflickr.com/65535/5001001_a1b2c3_redirect.jpg"
        private const val HTTP_BLOCKED_IMAGE_URL =
            "http://farm66.staticflickr.com/65535/5001001_a1b2c3_b.jpg"
        private const val HTTP_BLOCKED_API_URL =
            "http://api.flickr.com/services/rest/?method=flickr.photos.getRecent&format=json"
        private const val WS_BLOCKED_URL = "ws://farm66.staticflickr.com/socket"
        private const val FTP_BLOCKED_URL = "ftp://farm66.staticflickr.com/photo.jpg"
        private const val FILE_BLOCKED_URL = "file:///tmp/photo.jpg"
        private const val PNG_CONTENT_TYPE = "image/png"
        private const val JSON_CONTENT_TYPE = "application/json"
        private const val TEXT_PLAIN_CONTENT_TYPE = "text/plain"
        private const val EXPECTED_TWO_HITS = 2
        private const val EXPECTED_THREE_HITS = 3
        private const val EXPECTED_FOUR_HITS = 4
    }
}
