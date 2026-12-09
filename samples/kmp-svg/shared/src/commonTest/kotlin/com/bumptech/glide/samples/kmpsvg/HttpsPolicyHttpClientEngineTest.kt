package com.bumptech.glide.samples.kmpsvg

import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okio.IOException

/**
 * Verifies [requireHttpsEngine] blocks cleartext `http://` requests and `https://` -> `http://`
 * redirects before the underlying [io.ktor.client.engine.HttpClientEngine] is invoked, while
 * allowing valid `https://` requests and `https://` -> `https://` redirects.
 */
abstract class HttpsPolicyHttpClientEngineTest {
    @Test
    fun requireHttpsEngineRejectsInitialHttpWithoutCallingDelegateAndAllowsHttps() = runTest {
        val delegateHits = AtomicInteger(0)
        val mockEngine = MockEngine { request ->
            delegateHits.incrementAndGet()
            if (request.url.toString() == HTTPS_VALID_URL) {
                respond(
                    content = SvgFixtures.GEOMETRIC_SVG,
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, SVG_CONTENT_TYPE),
                )
            } else {
                respond(
                    content = "Unexpected url: ${request.url}",
                    status = HttpStatusCode.NotFound,
                    headers = headersOf(HttpHeaders.ContentType, TEXT_PLAIN_CONTENT_TYPE),
                )
            }
        }
        val wrappedEngine = mockEngine.requireHttpsEngine()
        val client = HttpClient(wrappedEngine)
        val platformContext = createTempPlatformContext()
        val core =
            createSvgGlideCore(
                platformContext = platformContext,
                httpClient = client,
                closeClientOnShutdown = true,
            )
        try {
            val blockedGlideResult =
                core.execute(ImageRequest(HTTP_BLOCKED_URL, PlatformImage::class))
            assertIs<GlideResult.Failure>(blockedGlideResult)
            assertEquals(0, delegateHits.get())

            assertFailsWith<IOException> { client.get(HTTP_BLOCKED_URL) }
            assertEquals(0, delegateHits.get())

            val allowedResult =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(ImageRequest(HTTPS_VALID_URL, PlatformImage::class))
                )
            allowedResult.use { success ->
                assertEquals(CoreDataSource.REMOTE, success.dataSource)
                assertTrue(countNonTransparentPixels(success.value) > 0)
            }
            assertEquals(1, delegateHits.get())
        } finally {
            withContext(NonCancellable) { core.clearDiskCache() }
            core.shutdown()
            wrappedEngine.close()
            cleanupPlatformContext(platformContext)
        }
    }

    @Test
    fun requireHttpsEngineRejectsHttpsToHttpRedirectAcrossGlideCoreAndDirectHttpClient() = runTest {
        val redirectStatuses =
            listOf(
                HttpStatusCode.MovedPermanently,
                HttpStatusCode.Found,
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
                HTTPS_VALID_URL ->
                    respond(
                        content = SvgFixtures.GEOMETRIC_SVG,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, SVG_CONTENT_TYPE),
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
        val platformContext = createTempPlatformContext()
        val core =
            createSvgGlideCore(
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
                assertTrue(countNonTransparentPixels(success.value) > 0)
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
        val httpsHopHits = AtomicInteger(0)
        val httpTargetHits = AtomicInteger(0)
        val mockEngine = MockEngine { request ->
            when (request.url.toString()) {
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
                    respond(
                        content = SvgFixtures.GEOMETRIC_SVG,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, SVG_CONTENT_TYPE),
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
        val wrappedEngine = mockEngine.requireHttpsEngine()
        val client = HttpClient(wrappedEngine)
        val permissiveRedirectClient =
            HttpClient(wrappedEngine) { install(HttpRedirect) { allowHttpsDowngrade = true } }
        val platformContext = createTempPlatformContext()
        val core =
            createSvgGlideCore(
                platformContext = platformContext,
                httpClient = client,
                closeClientOnShutdown = true,
            )
        try {
            val result = core.execute(ImageRequest(HTTPS_REDIRECT_START_URL, PlatformImage::class))
            assertIs<GlideResult.Failure>(result)
            assertEquals(1, httpsHopHits.get())
            assertEquals(0, httpTargetHits.get())

            val defaultDirectResponse = client.get(HTTPS_REDIRECT_START_URL)
            assertEquals(status, defaultDirectResponse.status)
            assertEquals(EXPECTED_TWO_HOPS, httpsHopHits.get())
            assertEquals(0, httpTargetHits.get())

            assertFailsWith<IOException> { permissiveRedirectClient.get(HTTPS_REDIRECT_START_URL) }
            assertEquals(EXPECTED_THREE_HOPS, httpsHopHits.get())
            assertEquals(0, httpTargetHits.get())
        } finally {
            withContext(NonCancellable) { core.clearDiskCache() }
            core.shutdown()
            permissiveRedirectClient.close()
            wrappedEngine.close()
            cleanupPlatformContext(platformContext)
        }
    }

    private companion object {
        private const val HTTPS_VALID_URL = "https://glide-kmp-svg.local/svg/valid-live.svg"
        private const val HTTPS_REDIRECT_START_URL =
            "https://glide-kmp-svg.local/svg/redirect-start.svg"
        private const val HTTP_BLOCKED_URL = "http://glide-kmp-svg.local/svg/cleartext.svg"
        private const val SVG_CONTENT_TYPE = "image/svg+xml"
        private const val TEXT_PLAIN_CONTENT_TYPE = "text/plain"
        private const val EXPECTED_TWO_HOPS = 2
        private const val EXPECTED_THREE_HOPS = 3
    }
}
