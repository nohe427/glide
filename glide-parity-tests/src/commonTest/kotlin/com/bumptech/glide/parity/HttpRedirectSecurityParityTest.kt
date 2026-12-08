package com.bumptech.glide.parity

import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreHttpException
import com.bumptech.glide.core.load.data.HttpRedirectPolicy
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreLazyHeaders
import com.bumptech.glide.ktor.KtorFetcher
import com.bumptech.glide.ktor.KtorFetcherConfig
import com.bumptech.glide.parity.fixtures.ParityFixtures
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest

/**
 * Cross-platform HTTP redirect security parity suite exercising both `:glide-ktor` (`KtorFetcher` +
 * `GlideCore.Builder.installKtor`) against Ktor `MockEngine` and each platform's default HTTP
 * fetcher (`HttpUrlConnectionDataFetcher`, `AppleUrlSessionDataFetcher`, `WasmFetchDataFetcher`).
 */
internal class HttpRedirectSecurityParityTest : PlatformParityTestBase() {
    @Test
    fun crossOriginRedirectsStripAllSensitiveHeadersWhilePreservingNonSensitiveHeaders() =
        runTest(timeout = TEST_TIMEOUT) {
            val crossOriginTargets =
                listOf(
                    "https://cdn-b.example.net/image.jpg",
                    "http://origin.example.com/image.jpg",
                    "https://origin.example.com:8443/image.jpg",
                )
            for (targetUrl in crossOriginTargets) {
                verifyCrossOriginRedirect(targetUrl)
            }
        }

    private suspend fun verifyCrossOriginRedirect(targetUrl: String) {
        val capturedHeaders = mutableListOf<Headers>()
        val engine = MockEngine { request ->
            capturedHeaders.add(request.headers)
            when (request.url.toString()) {
                "https://origin.example.com/start" ->
                    respond(
                        content = ByteArray(0),
                        status = HttpStatusCode.Found,
                        headers = headersOf(HttpHeaders.Location, targetUrl),
                    )
                targetUrl ->
                    respond(
                        content = SAMPLE_PAYLOAD,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "image/jpeg"),
                    )
                else -> error("Unexpected request URL: ${request.url}")
            }
        }
        val client = HttpClient(engine) { followRedirects = true }
        try {
            val glideUrl =
                CoreGlideUrl("https://origin.example.com/start", buildSensitiveAndCustomHeaders())
            val fetcher = KtorFetcher(client, glideUrl, KtorFetcherConfig())
            assertContentEquals(SAMPLE_PAYLOAD, fetcher.fetchBytes())
            assertEquals(2, capturedHeaders.size, "Expected 2 hops for $targetUrl")

            assertAllHeadersPresent(capturedHeaders[0], "initial -> $targetUrl")
            assertSensitiveHeadersStripped(capturedHeaders[1], "redirected -> $targetUrl")
            fetcher.cleanup()
        } finally {
            client.close()
        }
    }

    private fun assertAllHeadersPresent(headers: Headers, label: String) {
        assertEquals(AUTH_VALUE, headers["Authorization"], "Authorization ($label)")
        assertEquals(PROXY_AUTH_VALUE, headers["Proxy-Authorization"], "Proxy-Auth ($label)")
        assertEquals(COOKIE_VALUE, headers["Cookie"], "Cookie ($label)")
        assertEquals(COOKIE2_VALUE, headers["Cookie2"], "Cookie2 ($label)")
        assertEquals(USER_AGENT_VALUE, headers["User-Agent"], "User-Agent ($label)")
        assertEquals(CUSTOM_VALUE, headers["X-Glide-Trace"], "X-Glide-Trace ($label)")
    }

    private fun assertSensitiveHeadersStripped(headers: Headers, label: String) {
        assertNull(headers["Authorization"], "Authorization must strip ($label)")
        assertNull(headers["Proxy-Authorization"], "Proxy-Authorization must strip ($label)")
        assertNull(headers["Cookie"], "Cookie must strip ($label)")
        assertNull(headers["Cookie2"], "Cookie2 must strip ($label)")
        assertEquals(USER_AGENT_VALUE, headers["User-Agent"], "User-Agent ($label)")
        assertEquals(CUSTOM_VALUE, headers["X-Glide-Trace"], "X-Glide-Trace ($label)")
    }

    @Test
    fun sameOriginRedirectsIncludingDefaultPortNormalizationRetainAllSensitiveHeaders() =
        runTest(timeout = TEST_TIMEOUT) {
            val sameOriginCases =
                listOf(
                    "https://cdn.example.com:443/start" to "https://cdn.example.com/final.jpg",
                    "http://cdn.example.com/start" to "http://cdn.example.com:80/final.jpg",
                    "https://cdn.example.com/dir/start" to "../final.jpg",
                )

            for ((startUrl, locationHeader) in sameOriginCases) {
                val capturedHeaders = mutableListOf<Headers>()
                val engine = MockEngine { request ->
                    capturedHeaders.add(request.headers)
                    if (capturedHeaders.size == 1) {
                        respond(
                            content = ByteArray(0),
                            status = HttpStatusCode.MovedPermanently,
                            headers = headersOf(HttpHeaders.Location, locationHeader),
                        )
                    } else {
                        respond(
                            content = SAMPLE_PAYLOAD,
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "image/jpeg"),
                        )
                    }
                }
                val client = HttpClient(engine) { followRedirects = false }
                try {
                    val glideUrl = CoreGlideUrl(startUrl, buildSensitiveAndCustomHeaders())
                    val fetcher = KtorFetcher(client, glideUrl, KtorFetcherConfig())
                    val bytes = fetcher.fetchBytes()
                    assertContentEquals(SAMPLE_PAYLOAD, bytes)
                    assertEquals(2, capturedHeaders.size)

                    val redirected = capturedHeaders[1]
                    assertEquals(
                        AUTH_VALUE,
                        redirected["Authorization"],
                        "Auth retained: $startUrl",
                    )
                    assertEquals(
                        PROXY_AUTH_VALUE,
                        redirected["Proxy-Authorization"],
                        "Proxy-Auth retained: $startUrl",
                    )
                    assertEquals(COOKIE_VALUE, redirected["Cookie"], "Cookie retained: $startUrl")
                    assertEquals(
                        COOKIE2_VALUE,
                        redirected["Cookie2"],
                        "Cookie2 retained: $startUrl",
                    )
                    assertEquals(USER_AGENT_VALUE, redirected["User-Agent"])
                    assertEquals(CUSTOM_VALUE, redirected["X-Glide-Trace"])
                    fetcher.cleanup()
                } finally {
                    client.close()
                }
            }
        }

    @Test
    fun allowsExactlyFiveRedirectsAndRejectsSixthRedirectAndLoopsWithCoreHttpException() =
        runTest(timeout = TEST_TIMEOUT) {
            assertEquals(MAX_REDIRECTS, HttpRedirectPolicy.MAX_REDIRECTS)

            // 1. Exactly 5 redirects must succeed.
            val fiveHopEngine = MockEngine { request ->
                val hop = request.url.encodedPath.removePrefix("/hop/").toInt()
                if (hop < MAX_REDIRECTS) {
                    respond(
                        content = ByteArray(0),
                        status = HttpStatusCode.Found,
                        headers = headersOf(HttpHeaders.Location, "/hop/${hop + 1}"),
                    )
                } else {
                    respond(content = SAMPLE_PAYLOAD, status = HttpStatusCode.OK)
                }
            }
            HttpClient(fiveHopEngine).use { client ->
                val fetcher = KtorFetcher(client, CoreGlideUrl("https://cdn.example.com/hop/0"))
                assertContentEquals(SAMPLE_PAYLOAD, fetcher.fetchBytes())
                fetcher.cleanup()
            }

            // 2. 6 redirects (> MAX_REDIRECTS) must throw CoreHttpException.
            val sixHopEngine = MockEngine { request ->
                val hop = request.url.encodedPath.removePrefix("/hop/").toInt()
                respond(
                    content = ByteArray(0),
                    status = HttpStatusCode.Found,
                    headers = headersOf(HttpHeaders.Location, "/hop/${hop + 1}"),
                )
            }
            HttpClient(sixHopEngine).use { client ->
                val fetcher = KtorFetcher(client, CoreGlideUrl("https://cdn.example.com/hop/0"))
                val ex = assertFailsWith<CoreHttpException> { fetcher.fetchBytes() }
                assertTrue(
                    ex.message.orEmpty().contains("Too many"),
                    "Expected redirect limit error, got: ${ex.message}",
                )
                fetcher.cleanup()
            }

            // 3. Multi-hop redirect loop (A -> B -> A) must throw CoreHttpException.
            val loopEngine = MockEngine { request ->
                val next =
                    if (request.url.encodedPath == "/a") {
                        "https://cdn.example.com/b"
                    } else {
                        "https://cdn.example.com/a"
                    }
                respond(
                    content = ByteArray(0),
                    status = HttpStatusCode.TemporaryRedirect,
                    headers = headersOf(HttpHeaders.Location, next),
                )
            }
            HttpClient(loopEngine).use { client ->
                val fetcher = KtorFetcher(client, CoreGlideUrl("https://cdn.example.com/a"))
                val ex = assertFailsWith<CoreHttpException> { fetcher.fetchBytes() }
                assertTrue(
                    ex.message.orEmpty().contains("loop", ignoreCase = true),
                    "Expected redirect loop error, got: ${ex.message}",
                )
                fetcher.cleanup()
            }
        }

    @Test
    fun glideCoreWithKtorDecodesRealJpegAcrossCrossOriginRedirectWithoutLeakingCredentials() =
        runTest(timeout = TEST_TIMEOUT) {
            val jpegBytes = ParityFixtures.loadExifSample("Landscape_6.jpg")
            var finalRequestHeaders: Headers? = null
            val engine = MockEngine { request ->
                when (request.url.toString()) {
                    "https://auth.example.com/photo" ->
                        respond(
                            content = ByteArray(0),
                            status = HttpStatusCode.Found,
                            headers =
                                headersOf(
                                    HttpHeaders.Location,
                                    "https://public-cdn.example.org/landscape6.jpg",
                                ),
                        )
                    "https://public-cdn.example.org/landscape6.jpg" -> {
                        finalRequestHeaders = request.headers
                        respond(
                            content = jpegBytes,
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "image/jpeg"),
                        )
                    }
                    else -> error("Unexpected URL: ${request.url}")
                }
            }
            val client = HttpClient(engine) { followRedirects = true }
            val glideCore = ParityPlatformHarness.createGlideCore(httpClient = client)
            try {
                val model =
                    CoreGlideUrl("https://auth.example.com/photo", buildSensitiveAndCustomHeaders())
                val result =
                    glideCore.execute(ImageRequest.Builder(model, PlatformImage::class).build())
                val success = assertIs<GlideResult.Success<PlatformImage>>(result)
                try {
                    assertEquals(LANDSCAPE_WIDTH, success.value.width)
                    assertEquals(LANDSCAPE_HEIGHT, success.value.height)
                } finally {
                    success.release()
                }
                val headers = requireNotNull(finalRequestHeaders)
                assertNull(headers["Authorization"])
                assertNull(headers["Proxy-Authorization"])
                assertNull(headers["Cookie"])
                assertNull(headers["Cookie2"])
                assertEquals(CUSTOM_VALUE, headers["X-Glide-Trace"])
            } finally {
                ParityPlatformHarness.shutdown(glideCore)
                client.close()
            }
        }

    @Test
    fun multiHopSameOriginThenCrossOriginRedirectPreservesThenStripsSensitiveHeaders() =
        runTest(timeout = TEST_TIMEOUT) {
            val hopHeaders = mutableListOf<Headers>()
            val engine = MockEngine { request ->
                hopHeaders.add(request.headers)
                when (request.url.toString()) {
                    "https://auth.example.com/hop-0" ->
                        respond(
                            content = ByteArray(0),
                            status = HttpStatusCode.Found,
                            headers = headersOf(HttpHeaders.Location, "/hop-1"),
                        )
                    "https://auth.example.com/hop-1" ->
                        respond(
                            content = ByteArray(0),
                            status = HttpStatusCode.Found,
                            headers =
                                headersOf(
                                    HttpHeaders.Location,
                                    "https://public-cdn.example.org/final.bin",
                                ),
                        )
                    "https://public-cdn.example.org/final.bin" ->
                        respond(content = SAMPLE_PAYLOAD, status = HttpStatusCode.OK)
                    else -> error("Unexpected request URL: ${request.url}")
                }
            }
            val client = HttpClient(engine) { followRedirects = true }
            try {
                val glideUrl =
                    CoreGlideUrl("https://auth.example.com/hop-0", buildSensitiveAndCustomHeaders())
                val fetcher = KtorFetcher(client, glideUrl, KtorFetcherConfig())
                assertContentEquals(SAMPLE_PAYLOAD, fetcher.fetchBytes())
                fetcher.cleanup()

                assertEquals(MULTI_HOP_COUNT, hopHeaders.size)
                assertAllHeadersPresent(hopHeaders[0], "multi-hop initial")
                assertAllHeadersPresent(hopHeaders[1], "multi-hop same-origin hop 1")
                assertSensitiveHeadersStripped(hopHeaders[2], "multi-hop cross-origin hop 2")
            } finally {
                client.close()
            }
        }

    @Test
    fun platformDefaultHttpFetcherSecurityAndPipelineParity() =
        runTest(timeout = TEST_TIMEOUT) { verifyPlatformDefaultHttpFetcherParity() }

    private fun buildSensitiveAndCustomHeaders(): CoreLazyHeaders =
        CoreLazyHeaders.Builder()
            .addHeader("Authorization", AUTH_VALUE)
            .addHeader("Proxy-Authorization", PROXY_AUTH_VALUE)
            .addHeader("Cookie", COOKIE_VALUE)
            .addHeader("Cookie2", COOKIE2_VALUE)
            .addHeader("User-Agent", USER_AGENT_VALUE)
            .addHeader("X-Glide-Trace", CUSTOM_VALUE)
            .build()

    private companion object {
        private val TEST_TIMEOUT = 60.seconds
        private val SAMPLE_PAYLOAD = "parity-http-body".encodeToByteArray()
        private const val MAX_REDIRECTS = 5
        private const val MULTI_HOP_COUNT = 3
        private const val LANDSCAPE_WIDTH = 320
        private const val LANDSCAPE_HEIGHT = 240
        private const val AUTH_VALUE = "Bearer super-secret-token"
        private const val PROXY_AUTH_VALUE = "Basic cHJveHk6c2VjcmV0"
        private const val COOKIE_VALUE = "session=secret-cookie"
        private const val COOKIE2_VALUE = "\$Version=1"
        private const val USER_AGENT_VALUE = "GlideParityAgent/1.0"
        private const val CUSTOM_VALUE = "parity-trace-42"
    }
}
