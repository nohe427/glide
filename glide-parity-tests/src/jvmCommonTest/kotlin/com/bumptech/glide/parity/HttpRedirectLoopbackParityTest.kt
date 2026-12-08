package com.bumptech.glide.parity

import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreHttpException
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.data.HttpUrlConnectionDataFetcher
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreLazyHeaders
import com.bumptech.glide.ktor.KtorFetcher
import com.bumptech.glide.parity.fixtures.ParityFixtures
import com.sun.net.httpserver.Headers
import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okio.BufferedSource

/**
 * Real local loopback HTTP server parity test running on both `jvmTest` and `androidHostTest`.
 *
 * Exercises both `:glide-ktor` (`HttpClient(CIO)`) and platform default
 * [HttpUrlConnectionDataFetcher] (via unmodified `withAndroidDefaults()` / `withJvmDefaults()`
 * without `installKtor`) over real TCP sockets (`127.0.0.1:0` `HttpServer` origins) to verify
 * multi-hop cross-origin header stripping, same-origin credential retention, 5-redirect cap, and
 * loop rejection without mocks.
 */
internal class HttpRedirectLoopbackParityTest : PlatformParityTestBase() {
    @Test
    fun loopbackCrossOriginRedirectStripsSensitiveHeadersAndDecodesRealJpeg() = runBlocking {
        val jpegBytes = ParityFixtures.loadExifSample("Landscape_1.jpg")
        val targetHeaders = AtomicReference<Headers>()

        val targetServer = startLoopbackServer { server ->
            server.createContext("/image.jpg") { exchange ->
                targetHeaders.set(exchange.requestHeaders)
                exchange.responseHeaders.add("Content-Type", "image/jpeg")
                exchange.sendResponseHeaders(HTTP_OK, jpegBytes.size.toLong())
                exchange.responseBody.use { it.write(jpegBytes) }
            }
        }
        val originServer = startLoopbackServer { server ->
            server.createContext("/redirect") { exchange ->
                exchange.responseHeaders.add(
                    "Location",
                    "http://127.0.0.1:${targetServer.address.port}/image.jpg",
                )
                exchange.sendResponseHeaders(HTTP_FOUND, -1L)
                exchange.close()
            }
        }

        val client = HttpClient(CIO) { followRedirects = true }
        val glideCore = ParityPlatformHarness.createGlideCore(httpClient = client)
        try {
            val url =
                CoreGlideUrl(
                    "http://127.0.0.1:${originServer.address.port}/redirect",
                    buildHeaders(),
                )
            val result = glideCore.execute(ImageRequest.Builder(url, PlatformImage::class).build())
            val success = assertIs<GlideResult.Success<PlatformImage>>(result)
            try {
                assertEquals(LANDSCAPE_WIDTH, success.value.width)
                assertEquals(LANDSCAPE_HEIGHT, success.value.height)
            } finally {
                success.release()
            }

            val received = requireNotNull(targetHeaders.get())
            assertNull(received.getFirst("Authorization"))
            assertNull(received.getFirst("Proxy-Authorization"))
            assertNull(received.getFirst("Cookie"))
            assertNull(received.getFirst("Cookie2"))
            assertEquals(CUSTOM_VALUE, received.getFirst("X-Glide-Loopback"))
        } finally {
            ParityPlatformHarness.shutdown(glideCore)
            client.close()
            originServer.stop(0)
            targetServer.stop(0)
        }
    }

    @Test
    fun loopbackSameOriginRetainsHeadersAndRejectsExcessiveRedirectsAndLoops() = runBlocking {
        val payload = "loopback-ok".encodeToByteArray()
        val finalHeaders = AtomicReference<Headers>()

        val server = startLoopbackServer { http ->
            http.createContext("/same-start") { exchange ->
                exchange.responseHeaders.add("Location", "/same-final")
                exchange.sendResponseHeaders(HTTP_FOUND, -1L)
                exchange.close()
            }
            http.createContext("/same-final") { exchange ->
                finalHeaders.set(exchange.requestHeaders)
                exchange.sendResponseHeaders(HTTP_OK, payload.size.toLong())
                exchange.responseBody.use { it.write(payload) }
            }
            http.createContext("/hop") { exchange ->
                val hop = exchange.requestURI.path.removePrefix("/hop/").toIntOrNull() ?: 0
                exchange.responseHeaders.add("Location", "/hop/${hop + 1}")
                exchange.sendResponseHeaders(HTTP_FOUND, -1L)
                exchange.close()
            }
            http.createContext("/loop-a") { exchange ->
                exchange.responseHeaders.add("Location", "/loop-b")
                exchange.sendResponseHeaders(HTTP_FOUND, -1L)
                exchange.close()
            }
            http.createContext("/loop-b") { exchange ->
                exchange.responseHeaders.add("Location", "/loop-a")
                exchange.sendResponseHeaders(HTTP_FOUND, -1L)
                exchange.close()
            }
        }

        val client = HttpClient(CIO) { followRedirects = true }
        val baseUrl = "http://127.0.0.1:${server.address.port}"
        try {
            val sameOriginFetcher =
                KtorFetcher(client, CoreGlideUrl("$baseUrl/same-start", buildHeaders()))
            assertEquals("loopback-ok", sameOriginFetcher.fetchBytes().decodeToString())
            sameOriginFetcher.cleanup()

            assertRetainedSensitiveHeaders(requireNotNull(finalHeaders.get()))

            val tooManyFetcher = KtorFetcher(client, CoreGlideUrl("$baseUrl/hop/0"))
            val tooManyEx = assertFailsWith<CoreHttpException> { tooManyFetcher.fetchBytes() }
            assertTrue(tooManyEx.message.orEmpty().contains("Too many"))
            tooManyFetcher.cleanup()

            val loopFetcher = KtorFetcher(client, CoreGlideUrl("$baseUrl/loop-a"))
            val loopEx = assertFailsWith<CoreHttpException> { loopFetcher.fetchBytes() }
            assertTrue(loopEx.message.orEmpty().contains("loop", ignoreCase = true))
            loopFetcher.cleanup()
        } finally {
            client.close()
            server.stop(0)
        }
    }

    @Test
    fun defaultHttpUrlConnectionMultiHopCrossOriginStripsSensitiveHeadersAndDecodesJpeg() =
        runBlocking {
            val jpegBytes = ParityFixtures.loadExifSample("Landscape_1.jpg")
            val sameOriginHopHeaders = AtomicReference<Headers>()
            val crossOriginHeaders = AtomicReference<Headers>()

            val targetServer = startLoopbackServer { server ->
                server.createContext("/image.jpg") { exchange ->
                    crossOriginHeaders.set(exchange.requestHeaders)
                    exchange.responseHeaders.add("Content-Type", "image/jpeg")
                    exchange.sendResponseHeaders(HTTP_OK, jpegBytes.size.toLong())
                    exchange.responseBody.use { it.write(jpegBytes) }
                }
            }
            val originServer =
                startMultiHopOriginServer(targetServer.address.port, sameOriginHopHeaders)

            // Use platform default HttpUrlConnectionModelLoader (no installKtor).
            val glideCore = ParityPlatformHarness.createGlideCore()
            try {
                val startUrl = "http://127.0.0.1:${originServer.address.port}/hop-0"
                val url = CoreGlideUrl(startUrl, buildHeaders())
                val result =
                    glideCore.execute(ImageRequest.Builder(url, PlatformImage::class).build())
                val success = assertIs<GlideResult.Success<PlatformImage>>(result)
                try {
                    assertEquals(CoreDataSource.REMOTE, success.dataSource)
                    assertEquals(LANDSCAPE_WIDTH, success.value.width)
                    assertEquals(LANDSCAPE_HEIGHT, success.value.height)
                } finally {
                    success.release()
                }

                assertMultiHopRedirectHeaders(
                    sameOrigin = requireNotNull(sameOriginHopHeaders.get()),
                    crossOrigin = requireNotNull(crossOriginHeaders.get()),
                    startUrl = startUrl,
                    targetUrl = "http://127.0.0.1:${targetServer.address.port}/image.jpg",
                )
            } finally {
                ParityPlatformHarness.shutdown(glideCore)
                originServer.stop(0)
                targetServer.stop(0)
            }
        }

    private fun startMultiHopOriginServer(
        targetPort: Int,
        sameOriginHopHeaders: AtomicReference<Headers>,
    ): HttpServer = startLoopbackServer { server ->
        server.createContext("/hop-0") { exchange ->
            exchange.responseHeaders.add("Location", "/hop-1")
            exchange.sendResponseHeaders(HTTP_FOUND, -1L)
            exchange.close()
        }
        server.createContext("/hop-1") { exchange ->
            sameOriginHopHeaders.set(exchange.requestHeaders)
            exchange.responseHeaders.add("Location", "http://127.0.0.1:$targetPort/image.jpg")
            exchange.sendResponseHeaders(HTTP_FOUND, -1L)
            exchange.close()
        }
    }

    private fun assertMultiHopRedirectHeaders(
        sameOrigin: Headers,
        crossOrigin: Headers,
        startUrl: String,
        targetUrl: String,
    ) {
        assertEquals(AUTH_VALUE, sameOrigin.getFirst("Authorization"))
        assertEquals(COOKIE_VALUE, sameOrigin.getFirst("Cookie"))
        assertEquals(COOKIE2_VALUE, sameOrigin.getFirst("Cookie2"))
        assertEquals(CUSTOM_VALUE, sameOrigin.getFirst("X-Glide-Loopback"))

        assertNull(crossOrigin.getFirst("Authorization"))
        assertNull(crossOrigin.getFirst("Proxy-Authorization"))
        assertNull(crossOrigin.getFirst("Cookie"))
        assertNull(crossOrigin.getFirst("Cookie2"))
        assertEquals(CUSTOM_VALUE, crossOrigin.getFirst("X-Glide-Loopback"))

        val sanitized =
            HttpUrlConnectionDataFetcher.getRedirectHeaders(
                currentUrl = URI(startUrl).toURL(),
                redirectUrl = URI(targetUrl).toURL(),
                headers = buildHeaders().getHeaders(),
            )
        assertEquals(mapOf("X-Glide-Loopback" to CUSTOM_VALUE), sanitized)
    }

    @Test
    fun defaultHttpUrlConnectionEnforcesRedirectCapAndRejectsOverflowAndMultiHopLoop() {
        val payload = "default-fetcher-ok".encodeToByteArray()
        val maxAllowedFinalHeaders = AtomicReference<Headers>()
        val server = startLoopbackServer { http ->
            configureRedirectTestRoutes(http, payload, maxAllowedFinalHeaders)
        }

        val baseUrl = "http://127.0.0.1:${server.address.port}"
        try {
            val allowedHops = fetchWithHttpUrlConnection("$baseUrl/max/0", buildHeaders())
            assertNull(allowedHops.error)
            assertContentEquals(payload, allowedHops.bytes)
            assertRetainedSensitiveHeaders(
                requireNotNull(maxAllowedFinalHeaders.get()),
                includeProxyAuthorization = false,
            )

            val overflow =
                fetchWithHttpUrlConnection("$baseUrl/overflow/0", CoreLazyHeaders.Builder().build())
            val tooMany = assertIs<CoreHttpException>(overflow.error)
            assertTrue(tooMany.message.orEmpty().contains("Too many"))

            val loop =
                fetchWithHttpUrlConnection("$baseUrl/loop-a", CoreLazyHeaders.Builder().build())
            val loopError = assertIs<CoreHttpException>(loop.error)
            assertTrue(
                loopError.message.orEmpty().contains("loop", ignoreCase = true) ||
                    loopError.message.orEmpty().contains("Duplicate", ignoreCase = true),
                "Expected redirect loop error, got: ${loopError.message}",
            )
        } finally {
            server.stop(0)
        }
    }

    private fun configureRedirectTestRoutes(
        http: HttpServer,
        payload: ByteArray,
        maxAllowedFinalHeaders: AtomicReference<Headers>,
    ) {
        val maxAllowedRedirects = HttpUrlConnectionDataFetcher.MAX_REDIRECTS - 1
        http.createContext("/max") { exchange ->
            val hop = exchange.requestURI.path.removePrefix("/max/").toIntOrNull() ?: 0
            if (hop < maxAllowedRedirects) {
                exchange.responseHeaders.add("Location", "/max/${hop + 1}")
                exchange.sendResponseHeaders(HTTP_FOUND, -1L)
                exchange.close()
            } else {
                maxAllowedFinalHeaders.set(exchange.requestHeaders)
                exchange.sendResponseHeaders(HTTP_OK, payload.size.toLong())
                exchange.responseBody.use { it.write(payload) }
            }
        }
        http.createContext("/overflow") { exchange ->
            val hop = exchange.requestURI.path.removePrefix("/overflow/").toIntOrNull() ?: 0
            exchange.responseHeaders.add("Location", "/overflow/${hop + 1}")
            exchange.sendResponseHeaders(HTTP_FOUND, -1L)
            exchange.close()
        }
        http.createContext("/loop-a") { exchange ->
            exchange.responseHeaders.add("Location", "/loop-b")
            exchange.sendResponseHeaders(HTTP_FOUND, -1L)
            exchange.close()
        }
        http.createContext("/loop-b") { exchange ->
            exchange.responseHeaders.add("Location", "/loop-c")
            exchange.sendResponseHeaders(HTTP_FOUND, -1L)
            exchange.close()
        }
        http.createContext("/loop-c") { exchange ->
            exchange.responseHeaders.add("Location", "/loop-a")
            exchange.sendResponseHeaders(HTTP_FOUND, -1L)
            exchange.close()
        }
    }

    private fun assertRetainedSensitiveHeaders(
        received: Headers,
        includeProxyAuthorization: Boolean = true,
    ) {
        assertEquals(AUTH_VALUE, received.getFirst("Authorization"))
        if (includeProxyAuthorization) {
            assertEquals(PROXY_AUTH_VALUE, received.getFirst("Proxy-Authorization"))
        }
        assertEquals(COOKIE_VALUE, received.getFirst("Cookie"))
        assertEquals(COOKIE2_VALUE, received.getFirst("Cookie2"))
        assertEquals(CUSTOM_VALUE, received.getFirst("X-Glide-Loopback"))
    }

    private class FetchOutcome(val bytes: ByteArray? = null, val error: Exception? = null)

    private fun fetchWithHttpUrlConnection(url: String, headers: CoreLazyHeaders): FetchOutcome {
        val fetcher = HttpUrlConnectionDataFetcher(CoreGlideUrl(url, headers))
        var bytes: ByteArray? = null
        var failure: Exception? = null
        fetcher.loadData(
            com.bumptech.glide.core.CorePriority.NORMAL,
            object : CoreDataFetcher.DataCallback<BufferedSource> {
                override fun onDataReady(data: BufferedSource?) {
                    bytes = assertNotNull(data).readByteArray()
                }

                override fun onLoadFailed(e: Exception) {
                    failure = e
                }
            },
        )
        fetcher.cleanup()
        return FetchOutcome(bytes = bytes, error = failure)
    }

    private fun startLoopbackServer(configure: (HttpServer) -> Unit): HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            configure(this)
            start()
        }

    private fun buildHeaders(): CoreLazyHeaders =
        CoreLazyHeaders.Builder()
            .addHeader("Authorization", AUTH_VALUE)
            .addHeader("Proxy-Authorization", PROXY_AUTH_VALUE)
            .addHeader("Cookie", COOKIE_VALUE)
            .addHeader("Cookie2", COOKIE2_VALUE)
            .addHeader("X-Glide-Loopback", CUSTOM_VALUE)
            .build()

    private companion object {
        private const val HTTP_OK = 200
        private const val HTTP_FOUND = 302
        private const val LANDSCAPE_WIDTH = 320
        private const val LANDSCAPE_HEIGHT = 240
        private const val AUTH_VALUE = "Bearer loopback-token"
        private const val PROXY_AUTH_VALUE = "Basic bG9vcGJhY2s="
        private const val COOKIE_VALUE = "sid=loopback-secret"
        private const val COOKIE2_VALUE = "\$Version=1"
        private const val CUSTOM_VALUE = "loopback-header-ok"
    }
}
