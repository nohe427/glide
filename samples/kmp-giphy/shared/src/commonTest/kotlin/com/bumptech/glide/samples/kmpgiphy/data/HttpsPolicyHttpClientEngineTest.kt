package com.bumptech.glide.samples.kmpgiphy.data

import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.concurrent.AtomicInt
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.load.CoreDataSource
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLProtocol
import io.ktor.http.headersOf
import io.ktor.http.path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okio.IOException

/**
 * Verifies [requireHttpsEngine] rejects cleartext `http://` URLs, non-HTTPS schemes, invalid hosts
 * or authority backslashes, and `https:// -> http://` downgrade redirects before calling the
 * delegate engine, while permitting valid `https://` requests and `https:// -> https://` redirects.
 */
abstract class HttpsPolicyHttpClientEngineTest {
    protected abstract fun createPlatformContext(): GiphyPlatformContext

    protected open fun cleanupPlatformContext(context: GiphyPlatformContext) = Unit

    @Test
    fun requireHttpsEngineRejectsInitialHttpWithoutCallingDelegateAndAllowsHttps() = runTest {
        val delegateHits = AtomicInt(0)
        val gifBytes = validNeonOriginalGifBytes()
        val mockEngine = MockEngine { request ->
            delegateHits.incrementAndGet()
            if (request.url.toString() == HTTPS_VALID_URL) {
                respondGif(gifBytes)
            } else {
                respondNotFound(request.url.toString())
            }
        }
        val wrappedEngine = mockEngine.requireHttpsEngine()
        val client = HttpClient(wrappedEngine)
        val platformContext = createPlatformContext()
        val core =
            createGiphyGlideCore(
                platformContext = platformContext,
                httpClient = client,
                closeClientOnShutdown = true,
            )
        try {
            val blockedGlideResult =
                core.execute(ImageRequest(HTTP_BLOCKED_URL, PlatformImage::class))
            assertIs<GlideResult.Failure>(blockedGlideResult)
            assertEquals(0, delegateHits.value)

            assertFailsWith<IOException> { client.get(HTTP_BLOCKED_URL) }
            assertEquals(0, delegateHits.value)

            val allowedResult =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(ImageRequest(HTTPS_VALID_URL, PlatformImage::class))
                )
            allowedResult.use { success ->
                assertEquals(CoreDataSource.REMOTE, success.dataSource)
                val decoder = assertNotNull(CoreGifDecoder.fromPlatformImage(success.value))
                try {
                    assertTrue(decoder.frameCount > 1)
                } finally {
                    decoder.clear()
                }
            }
            assertEquals(1, delegateHits.value)
        } finally {
            withContext(NonCancellable) { core.clearDiskCache() }
            core.shutdown()
            wrappedEngine.close()
            cleanupPlatformContext(platformContext)
        }
    }

    @Test
    fun requireHttpsEngineRejectsNonHttpsSchemesAndInvalidHostsWithoutCallingDelegate() = runTest {
        val delegateHits = AtomicInt(0)
        val mockEngine = MockEngine { request ->
            delegateHits.incrementAndGet()
            respondGif(validNeonOriginalGifBytes())
        }
        val wrappedEngine = mockEngine.requireHttpsEngine()
        val client = HttpClient(wrappedEngine)
        val platformContext = createPlatformContext()
        val core =
            createGiphyGlideCore(
                platformContext = platformContext,
                httpClient = client,
                closeClientOnShutdown = true,
            )
        try {
            verifyRejectedSchemeAndHostUrls(client = client, core = core)
            assertEquals(0, delegateHits.value)
        } finally {
            withContext(NonCancellable) { core.clearDiskCache() }
            core.shutdown()
            wrappedEngine.close()
            cleanupPlatformContext(platformContext)
        }
    }

    private suspend fun verifyRejectedSchemeAndHostUrls(client: HttpClient, core: GlideCore) {
        val engineRejectedUrls =
            listOf(
                HTTP_BLOCKED_URL,
                "ftp://glide-kmp-giphy.local/gif/neon.gif",
                "ws://glide-kmp-giphy.local/gif/neon.gif",
                "file:///etc/passwd",
                "https://evil.com%5C@trusted.example/gif/neon.gif",
                "https://example%20.com/gif/neon.gif",
            )
        for (badUrl in engineRejectedUrls) {
            assertFailsWith<IOException>("Expected IOException for $badUrl") { client.get(badUrl) }
            assertIs<GlideResult.Failure>(
                core.execute(ImageRequest(badUrl, PlatformImage::class)),
                "Expected GlideResult.Failure for $badUrl",
            )
        }
        val coreRejectedUrls =
            listOf(
                "https://evil.com\\@trusted.example/gif/neon.gif",
                "https:///no-host",
                "https://",
                "https://:8443/gif/neon.gif",
            )
        for (badUrl in coreRejectedUrls) {
            assertIs<GlideResult.Failure>(
                core.execute(ImageRequest(badUrl, PlatformImage::class)),
                "Expected GlideResult.Failure for $badUrl",
            )
        }
        assertFailsWith<IOException>("Expected IOException for blank host") {
            client.get {
                url {
                    protocol = URLProtocol.HTTPS
                    host = "   "
                    path("gif", "no-host.gif")
                }
            }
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
        val gifBytes = validNeonOriginalGifBytes()
        val mockEngine = MockEngine { request ->
            val url = request.url.toString()
            requestedUrls.add(url)
            when (url) {
                HTTPS_REDIRECT_START_URL ->
                    respond(
                        content = ByteArray(0),
                        status = HttpStatusCode.Found,
                        headers = headersOf(HttpHeaders.Location, HTTPS_VALID_URL),
                    )
                HTTPS_VALID_URL -> respondGif(gifBytes)
                else -> respondNotFound(url)
            }
        }
        val wrappedEngine = mockEngine.requireHttpsEngine()
        val platformContext = createPlatformContext()
        val core =
            createGiphyGlideCore(
                platformContext = platformContext,
                httpClient = HttpClient(wrappedEngine),
                closeClientOnShutdown = true,
            )
        try {
            val result =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(ImageRequest(HTTPS_REDIRECT_START_URL, PlatformImage::class))
                )
            result.use { success ->
                assertEquals(CoreDataSource.REMOTE, success.dataSource)
                val decoder = assertNotNull(CoreGifDecoder.fromPlatformImage(success.value))
                try {
                    assertTrue(decoder.frameCount > 1)
                } finally {
                    decoder.clear()
                }
            }
            assertEquals(listOf(HTTPS_REDIRECT_START_URL, HTTPS_VALID_URL), requestedUrls)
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
        val platformContext = createPlatformContext()
        val core =
            createGiphyGlideCore(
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
            assertEquals(EXPECTED_TWO_HOPS, httpsHopHits.value)
            assertEquals(0, httpTargetHits.value)

            assertFailsWith<IOException> { permissiveRedirectClient.get(HTTPS_REDIRECT_START_URL) }
            assertEquals(EXPECTED_THREE_HOPS, httpsHopHits.value)
            assertEquals(0, httpTargetHits.value)
        } finally {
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
    ): MockEngine = MockEngine { request ->
        when (val url = request.url.toString()) {
            HTTPS_REDIRECT_START_URL -> {
                httpsHopHits.incrementAndGet()
                respond(
                    content = ByteArray(0),
                    status = status,
                    headers = headersOf(HttpHeaders.Location, HTTP_BLOCKED_URL),
                )
            }
            HTTP_BLOCKED_URL -> {
                httpTargetHits.incrementAndGet()
                respondGif(validNeonOriginalGifBytes())
            }
            else -> respondNotFound(url)
        }
    }

    private fun MockRequestHandleScope.respondGif(bytes: ByteArray): HttpResponseData =
        respond(
            content = bytes,
            status = HttpStatusCode.OK,
            headers = headersOf(HttpHeaders.ContentType, GIF_CONTENT_TYPE),
        )

    private fun MockRequestHandleScope.respondNotFound(url: String): HttpResponseData =
        respond(
            content = "Unexpected url: $url",
            status = HttpStatusCode.NotFound,
            headers = headersOf(HttpHeaders.ContentType, TEXT_PLAIN_CONTENT_TYPE),
        )

    private fun validNeonOriginalGifBytes(): ByteArray =
        assertNotNull(GiphyGifBytes.payloadForUrlPath("/gifs/neon-pulse/original.gif")).first

    private companion object {
        private const val HTTPS_VALID_URL = "https://glide-kmp-giphy.local/gifs/valid-live.gif"
        private const val HTTPS_REDIRECT_START_URL =
            "https://glide-kmp-giphy.local/gifs/redirect-start.gif"
        private const val HTTP_BLOCKED_URL = "http://glide-kmp-giphy.local/gifs/cleartext.gif"
        private const val GIF_CONTENT_TYPE = GiphyGifBytes.CONTENT_TYPE_GIF
        private const val TEXT_PLAIN_CONTENT_TYPE = "text/plain"
        private const val EXPECTED_TWO_HOPS = 2
        private const val EXPECTED_THREE_HOPS = 3
    }
}
