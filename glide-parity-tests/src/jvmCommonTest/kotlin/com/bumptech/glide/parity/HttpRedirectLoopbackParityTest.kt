package com.bumptech.glide.parity

import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreHttpException
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreLazyHeaders
import com.bumptech.glide.ktor.KtorFetcher
import com.bumptech.glide.parity.fixtures.ParityFixtures
import com.sun.net.httpserver.Headers
import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * Real local loopback HTTP server parity test running on both `jvmTest` and `androidHostTest`.
 *
 * Exercises `:glide-ktor` over real TCP sockets (`HttpClient(CIO)` against two `127.0.0.1:0`
 * `HttpServer` origins) to verify cross-origin header stripping, same-origin credential retention,
 * redirect limits, and loop rejection without mocks.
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
            glideCore.shutdown()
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

            val received = requireNotNull(finalHeaders.get())
            assertEquals(AUTH_VALUE, received.getFirst("Authorization"))
            assertEquals(PROXY_AUTH_VALUE, received.getFirst("Proxy-Authorization"))
            assertEquals(COOKIE_VALUE, received.getFirst("Cookie"))
            assertEquals(COOKIE2_VALUE, received.getFirst("Cookie2"))
            assertEquals(CUSTOM_VALUE, received.getFirst("X-Glide-Loopback"))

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
