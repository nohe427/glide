package com.bumptech.glide.core.load.data

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreHttpException
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreLazyHeaders
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.BufferedSource

class HttpUrlConnectionDataFetcherTest {
    @Test
    fun loadDataReturnsBodyAndForwardsHeadersOnHttp200() {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(HTTP_OK).setBody("hello-glide"))
            val headers =
                CoreLazyHeaders.Builder()
                    .addHeader("Authorization", "Bearer secret-token")
                    .addHeader("X-Custom", "custom-value")
                    .build()
            val url = CoreGlideUrl(server.url("/image.png").toString(), headers)
            val fetcher = HttpUrlConnectionDataFetcher(url)
            assertEquals(CoreDataSource.REMOTE, fetcher.dataSource)

            val callback = RecordingCallback()
            fetcher.loadData(CorePriority.NORMAL, callback)

            assertNull(callback.error)
            val source = assertNotNull(callback.data)
            assertEquals("hello-glide", source.readUtf8())
            fetcher.cleanup()

            val recorded = server.takeRequest()
            assertEquals("Bearer secret-token", recorded.getHeader("Authorization"))
            assertEquals("custom-value", recorded.getHeader("X-Custom"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun sameOriginRedirectPreservesAuthorizationAndCookieHeaders() {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(HTTP_FOUND).setHeader("Location", "/end"))
            server.enqueue(MockResponse().setResponseCode(HTTP_OK).setBody("same-origin-ok"))

            val headers =
                CoreLazyHeaders.Builder()
                    .addHeader("Authorization", "Bearer token-123")
                    .addHeader("Cookie", "session=abc")
                    .addHeader("X-Custom", "keep-me")
                    .build()
            val fetcher =
                HttpUrlConnectionDataFetcher(CoreGlideUrl(server.url("/start").toString(), headers))

            val callback = RecordingCallback()
            fetcher.loadData(CorePriority.NORMAL, callback)

            assertNull(callback.error)
            assertEquals("same-origin-ok", assertNotNull(callback.data).readUtf8())
            fetcher.cleanup()

            val firstRequest = server.takeRequest()
            assertEquals("/start", firstRequest.path)
            assertEquals("Bearer token-123", firstRequest.getHeader("Authorization"))
            assertEquals("session=abc", firstRequest.getHeader("Cookie"))

            val secondRequest = server.takeRequest()
            assertEquals("/end", secondRequest.path)
            assertEquals("Bearer token-123", secondRequest.getHeader("Authorization"))
            assertEquals("session=abc", secondRequest.getHeader("Cookie"))
            assertEquals("keep-me", secondRequest.getHeader("X-Custom"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun crossOriginRedirectStripsSensitiveHeadersCaseInsensitivelyAndPreservesCustomHeaders() {
        val originServer = MockWebServer()
        val redirectServer = MockWebServer()
        originServer.start()
        redirectServer.start()
        try {
            val targetUrl = redirectServer.url("/target.png").toString()
            originServer.enqueue(
                MockResponse().setResponseCode(HTTP_FOUND).setHeader("Location", targetUrl)
            )
            redirectServer.enqueue(
                MockResponse().setResponseCode(HTTP_OK).setBody("cross-origin-ok")
            )

            val headers =
                CoreLazyHeaders.Builder()
                    .addHeader("authorization", "Bearer secret")
                    .addHeader("PROXY-AUTHORIZATION", "Basic cHJveHk=")
                    .addHeader("cOoKiE", "sid=1")
                    .addHeader("cookie2", "sid2=2")
                    .addHeader("X-Custom", "preserved")
                    .build()
            val fetcher =
                HttpUrlConnectionDataFetcher(
                    CoreGlideUrl(originServer.url("/start").toString(), headers)
                )

            val callback = RecordingCallback()
            fetcher.loadData(CorePriority.NORMAL, callback)

            assertNull(callback.error)
            assertEquals("cross-origin-ok", assertNotNull(callback.data).readUtf8())
            fetcher.cleanup()

            val originReq = originServer.takeRequest()
            assertEquals("Bearer secret", originReq.getHeader("authorization"))
            assertEquals("sid=1", originReq.getHeader("cOoKiE"))
            assertEquals("sid2=2", originReq.getHeader("cookie2"))
            assertEquals("preserved", originReq.getHeader("X-Custom"))

            val redirectReq = redirectServer.takeRequest()
            assertNull(redirectReq.getHeader("Authorization"))
            assertNull(redirectReq.getHeader("Proxy-Authorization"))
            assertNull(redirectReq.getHeader("Cookie"))
            assertNull(redirectReq.getHeader("Cookie2"))
            assertEquals("preserved", redirectReq.getHeader("X-Custom"))

            // Also verify Proxy-Authorization stripping directly (JDK HttpURLConnection omits
            // Proxy-Authorization on direct non-proxy sockets even on the initial request).
            val sanitized =
                HttpUrlConnectionDataFetcher.getRedirectHeaders(
                    currentUrl = URI(originServer.url("/start").toString()).toURL(),
                    redirectUrl = URI(targetUrl).toURL(),
                    headers = headers.getHeaders(),
                )
            assertEquals(mapOf("X-Custom" to "preserved"), sanitized)
        } finally {
            originServer.shutdown()
            redirectServer.shutdown()
        }
    }

    @Test
    fun isSameOriginChecksSchemeHostCaseAndEffectiveDefaultPorts() {
        val httpDefault = URI("http://Example.COM/a").toURL()
        val httpExplicit80 = URI("http://example.com:80/b").toURL()
        val httpsDefault = URI("https://example.com/a").toURL()
        val httpsExplicit443 = URI("https://EXAMPLE.COM:443/b").toURL()
        val httpPort8080 = URI("http://example.com:8080/a").toURL()

        assertTrue(HttpUrlConnectionDataFetcher.isSameOrigin(httpDefault, httpExplicit80))
        assertTrue(HttpUrlConnectionDataFetcher.isSameOrigin(httpsDefault, httpsExplicit443))
        assertFalse(HttpUrlConnectionDataFetcher.isSameOrigin(httpDefault, httpsDefault))
        assertFalse(HttpUrlConnectionDataFetcher.isSameOrigin(httpDefault, httpPort8080))
    }

    @Test
    fun exceedsMaxRedirectsFailsWithCoreHttpException() {
        val server = MockWebServer()
        server.start()
        try {
            repeat(HttpUrlConnectionDataFetcher.MAX_REDIRECTS + 1) { idx ->
                server.enqueue(
                    MockResponse()
                        .setResponseCode(HTTP_FOUND)
                        .setHeader("Location", "/h-${idx + 1}")
                )
            }
            val fetcher = HttpUrlConnectionDataFetcher(CoreGlideUrl(server.url("/h-0").toString()))

            val callback = RecordingCallback()
            fetcher.loadData(CorePriority.NORMAL, callback)

            val error = assertIs<CoreHttpException>(callback.error)
            assertEquals(CoreHttpException.UNKNOWN, error.statusCode)
            assertTrue(error.message.orEmpty().contains("Too many"))
            fetcher.cleanup()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun redirectLoopFailsWithCoreHttpException() {
        val server = MockWebServer()
        server.start()
        try {
            val loopUrl = server.url("/loop").toString()
            server.enqueue(
                MockResponse().setResponseCode(HTTP_FOUND).setHeader("Location", loopUrl)
            )
            val fetcher = HttpUrlConnectionDataFetcher(CoreGlideUrl(loopUrl))

            val callback = RecordingCallback()
            fetcher.loadData(CorePriority.NORMAL, callback)

            val error = assertIs<CoreHttpException>(callback.error)
            assertEquals(CoreHttpException.UNKNOWN, error.statusCode)
            assertTrue(error.message.orEmpty().contains("re-direct loop"))
            fetcher.cleanup()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun cancelDisconnectsConnectionAndClosesResponseStream() {
        val disconnected = AtomicBoolean(false)
        val streamClosed = AtomicBoolean(false)
        val fakeConnection =
            object : HttpURLConnection(URI("http://example.com/img.png").toURL()) {
                override fun connect() {
                    // Connected.
                }

                override fun getResponseCode(): Int = HTTP_OK

                override fun getInputStream(): InputStream =
                    object : ByteArrayInputStream("payload".encodeToByteArray()) {
                        override fun close() {
                            streamClosed.set(true)
                            super.close()
                        }
                    }

                override fun disconnect() {
                    disconnected.set(true)
                }

                override fun usingProxy(): Boolean = false
            }

        val fetcher =
            HttpUrlConnectionDataFetcher(
                glideUrl = CoreGlideUrl("http://example.com/img.png"),
                timeoutMs = HttpUrlConnectionDataFetcher.DEFAULT_TIMEOUT_MS,
                connectionFactory = { fakeConnection },
                stripSensitiveHeadersOnCrossOriginRedirects = true,
            )

        val callback = RecordingCallback()
        fetcher.loadData(CorePriority.NORMAL, callback)
        assertNotNull(callback.data)
        assertFalse(disconnected.get())
        assertFalse(streamClosed.get())

        fetcher.cancel()
        assertTrue(disconnected.get())
        assertTrue(streamClosed.get())
    }

    private class RecordingCallback : CoreDataFetcher.DataCallback<BufferedSource> {
        var data: BufferedSource? = null
        var error: Exception? = null

        override fun onDataReady(data: BufferedSource?) {
            this.data = data
        }

        override fun onLoadFailed(e: Exception) {
            this.error = e
        }
    }

    private companion object {
        private const val HTTP_OK = 200
        private const val HTTP_FOUND = 302
    }
}
