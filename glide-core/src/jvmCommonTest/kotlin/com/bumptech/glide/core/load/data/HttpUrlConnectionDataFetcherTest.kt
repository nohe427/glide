package com.bumptech.glide.core.load.data

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreHttpException
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreLazyHeaders
import com.bumptech.glide.core.load.model.HttpUrlConnectionModelLoader
import com.bumptech.glide.core.load.model.HttpUrlStringModelLoader
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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

@Suppress("TooManyFunctions")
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
    fun twoAndThreeHopRedirectCyclesFailImmediately() {
        // 1. 2-hop cycle A -> B -> A must fail immediately on hop 2 (only 2 requests, not 5).
        val twoHopServer = MockWebServer()
        twoHopServer.start()
        try {
            val urlA = twoHopServer.url("/a").toString()
            val urlB = twoHopServer.url("/b").toString()
            twoHopServer.enqueue(
                MockResponse().setResponseCode(HTTP_FOUND).setHeader("Location", urlB)
            )
            twoHopServer.enqueue(
                MockResponse().setResponseCode(HTTP_FOUND).setHeader("Location", urlA)
            )

            val twoHopFetcher = HttpUrlConnectionDataFetcher(CoreGlideUrl(urlA))
            val twoHopCallback = RecordingCallback()
            twoHopFetcher.loadData(CorePriority.NORMAL, twoHopCallback)

            val twoHopError = assertIs<CoreHttpException>(twoHopCallback.error)
            assertEquals(CoreHttpException.UNKNOWN, twoHopError.statusCode)
            assertTrue(twoHopError.message.orEmpty().contains("re-direct loop"))
            assertEquals(EXPECTED_TWO_REQUESTS, twoHopServer.requestCount)
            assertEquals("/a", twoHopServer.takeRequest().path)
            assertEquals("/b", twoHopServer.takeRequest().path)
            twoHopFetcher.cleanup()
        } finally {
            twoHopServer.shutdown()
        }

        // 2. 3-hop cycle C -> D -> E -> D must fail immediately on revisit (3 requests).
        val threeHopServer = MockWebServer()
        threeHopServer.start()
        try {
            val urlC = threeHopServer.url("/c").toString()
            val urlD = threeHopServer.url("/d").toString()
            val urlE = threeHopServer.url("/e").toString()
            threeHopServer.enqueue(
                MockResponse().setResponseCode(HTTP_FOUND).setHeader("Location", urlD)
            )
            threeHopServer.enqueue(
                MockResponse().setResponseCode(HTTP_FOUND).setHeader("Location", urlE)
            )
            threeHopServer.enqueue(
                MockResponse().setResponseCode(HTTP_FOUND).setHeader("Location", urlD)
            )

            val threeHopFetcher = HttpUrlConnectionDataFetcher(CoreGlideUrl(urlC))
            val threeHopCallback = RecordingCallback()
            threeHopFetcher.loadData(CorePriority.NORMAL, threeHopCallback)

            val threeHopError = assertIs<CoreHttpException>(threeHopCallback.error)
            assertEquals(CoreHttpException.UNKNOWN, threeHopError.statusCode)
            assertTrue(threeHopError.message.orEmpty().contains("re-direct loop"))
            assertEquals(EXPECTED_THREE_REQUESTS, threeHopServer.requestCount)
            assertEquals("/c", threeHopServer.takeRequest().path)
            assertEquals("/d", threeHopServer.takeRequest().path)
            assertEquals("/e", threeHopServer.takeRequest().path)
            threeHopFetcher.cleanup()
        } finally {
            threeHopServer.shutdown()
        }
    }

    @Test
    fun validMultiHopRedirectsSucceedAndBlankLocationFails() {
        val server = MockWebServer()
        server.start()
        try {
            // Valid multi-hop non-cyclic chain (4 redirects -> 200 OK) succeeds.
            server.enqueue(
                MockResponse().setResponseCode(HTTP_FOUND).setHeader("Location", "/ok-1")
            )
            server.enqueue(
                MockResponse().setResponseCode(HTTP_FOUND).setHeader("Location", "/ok-2")
            )
            server.enqueue(
                MockResponse().setResponseCode(HTTP_FOUND).setHeader("Location", "/ok-3")
            )
            server.enqueue(
                MockResponse().setResponseCode(HTTP_FOUND).setHeader("Location", "/ok-4")
            )
            server.enqueue(MockResponse().setResponseCode(HTTP_OK).setBody("chain-ok"))

            val validFetcher =
                HttpUrlConnectionDataFetcher(CoreGlideUrl(server.url("/ok-0").toString()))
            val validCallback = RecordingCallback()
            validFetcher.loadData(CorePriority.NORMAL, validCallback)

            assertNull(validCallback.error)
            assertEquals("chain-ok", assertNotNull(validCallback.data).readUtf8())
            assertEquals(EXPECTED_FIVE_REQUESTS, server.requestCount)
            validFetcher.cleanup()

            // Blank whitespace Location header fails cleanly.
            server.enqueue(MockResponse().setResponseCode(HTTP_FOUND).setHeader("Location", "   "))
            val blankFetcher =
                HttpUrlConnectionDataFetcher(CoreGlideUrl(server.url("/blank").toString()))
            val blankCallback = RecordingCallback()
            blankFetcher.loadData(CorePriority.NORMAL, blankCallback)
            val blankError = assertIs<CoreHttpException>(blankCallback.error)
            assertEquals(HTTP_FOUND, blankError.statusCode)
            blankFetcher.cleanup()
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

    @Test
    fun nonHttpInitialSchemesFailWithCoreHttpExceptionWithoutOpeningConnection() {
        val rejectedUrls =
            listOf(
                "file:///etc/passwd",
                "FILE:///etc/passwd",
                "ftp://example.com/image.png",
                "jar:file:///tmp/test.jar!/image.png",
                "javascript:alert(1)",
                "http:///etc/passwd",
                "not-a-url",
            )
        for (rejectedUrl in rejectedUrls) {
            val openConnectionCalls = AtomicInteger(0)
            val fetcher =
                HttpUrlConnectionDataFetcher(
                    glideUrl = CoreGlideUrl(rejectedUrl),
                    timeoutMs = HttpUrlConnectionDataFetcher.DEFAULT_TIMEOUT_MS,
                    connectionFactory = { _ ->
                        openConnectionCalls.incrementAndGet()
                        error("openConnection must not be called for '$rejectedUrl'")
                    },
                    stripSensitiveHeadersOnCrossOriginRedirects = true,
                )
            val callback = RecordingCallback()
            fetcher.loadData(CorePriority.NORMAL, callback)
            fetcher.cleanup()

            assertNull(callback.data, "Expected null data for '$rejectedUrl'")
            val error = assertIs<CoreHttpException>(callback.error, "Url '$rejectedUrl'")
            assertEquals(CoreHttpException.UNKNOWN, error.statusCode)
            assertEquals(0, openConnectionCalls.get(), "Zero connections for '$rejectedUrl'")
        }

        // Verify the public default constructor also delivers CoreHttpException (never
        // ClassCastException) for file:///etc/passwd.
        val defaultFetcher = HttpUrlConnectionDataFetcher(CoreGlideUrl("file:///etc/passwd"))
        val defaultCallback = RecordingCallback()
        defaultFetcher.loadData(CorePriority.NORMAL, defaultCallback)
        defaultFetcher.cleanup()
        assertNull(defaultCallback.data)
        assertEquals(
            CoreHttpException.UNKNOWN,
            assertIs<CoreHttpException>(defaultCallback.error).statusCode,
        )

        // Verify HttpUrlConnectionModelLoader vs HttpUrlStringModelLoader contract.
        val urlLoader = HttpUrlConnectionModelLoader()
        val fileGlideUrl = CoreGlideUrl("file:///etc/passwd")
        assertTrue(urlLoader.handles(fileGlideUrl))
        val loaderCallback = RecordingCallback()
        val loadData = urlLoader.buildLoadData(fileGlideUrl, DIM_100, DIM_100, CoreOptions())
        loadData.fetcher.loadData(CorePriority.NORMAL, loaderCallback)
        loadData.fetcher.cleanup()
        assertIs<CoreHttpException>(loaderCallback.error)

        val stringLoader = HttpUrlStringModelLoader(urlLoader)
        assertFalse(stringLoader.handles("file:///etc/passwd"))
        assertNull(
            stringLoader.buildLoadData("file:///etc/passwd", DIM_100, DIM_100, CoreOptions())
        )
        assertTrue(stringLoader.handles("HTTP://example.com/a.png"))
    }

    @Test
    fun nonHttpRedirectTargetsFailWithCoreHttpExceptionWithoutOpeningRedirectConnection() {
        val rejectedRedirects =
            listOf(
                "file:///etc/passwd",
                "FILE:///etc/passwd",
                "ftp://example.com/image.png",
                "jar:file:///tmp/test.jar!/image.png",
                "http:///etc/passwd",
            )
        val server = MockWebServer()
        server.start()
        try {
            for (target in rejectedRedirects) {
                assertRejectedRedirectTarget(server, target)
            }

            // Verify public constructor path against 302 Location: file:///etc/passwd.
            server.enqueue(
                MockResponse()
                    .setResponseCode(HTTP_FOUND)
                    .setHeader("Location", "file:///etc/passwd")
            )
            val publicFetcher =
                HttpUrlConnectionDataFetcher(
                    CoreGlideUrl(server.url("/public-redirect").toString())
                )
            val publicCallback = RecordingCallback()
            publicFetcher.loadData(CorePriority.NORMAL, publicCallback)
            publicFetcher.cleanup()
            assertNull(publicCallback.data)
            assertEquals(HTTP_FOUND, assertIs<CoreHttpException>(publicCallback.error).statusCode)
            server.takeRequest()

            // Verify uppercase HTTP scheme is accepted and succeeds.
            server.enqueue(MockResponse().setResponseCode(HTTP_OK).setBody("upper-http-ok"))
            val upperHttpUrl = server.url("/upper").toString().replaceFirst("http://", "HTTP://")
            val upperFetcher = HttpUrlConnectionDataFetcher(CoreGlideUrl(upperHttpUrl))
            val upperCallback = RecordingCallback()
            upperFetcher.loadData(CorePriority.NORMAL, upperCallback)
            assertNull(upperCallback.error)
            assertEquals("upper-http-ok", assertNotNull(upperCallback.data).readUtf8())
            upperFetcher.cleanup()
            server.takeRequest()
        } finally {
            server.shutdown()
        }
    }

    private fun assertRejectedRedirectTarget(server: MockWebServer, target: String) {
        server.enqueue(MockResponse().setResponseCode(HTTP_FOUND).setHeader("Location", target))
        val openedSchemes = ArrayList<String>()
        val fetcher =
            HttpUrlConnectionDataFetcher(
                glideUrl = CoreGlideUrl(server.url("/redirect-start").toString()),
                timeoutMs = HttpUrlConnectionDataFetcher.DEFAULT_TIMEOUT_MS,
                connectionFactory = { url ->
                    openedSchemes.add(url.protocol)
                    url.openConnection() as HttpURLConnection
                },
                stripSensitiveHeadersOnCrossOriginRedirects = true,
            )
        val callback = RecordingCallback()
        fetcher.loadData(CorePriority.NORMAL, callback)
        fetcher.cleanup()

        assertNull(callback.data, "Expected null data on redirect to '$target'")
        val error = assertIs<CoreHttpException>(callback.error, "Redirect '$target'")
        assertEquals(HTTP_FOUND, error.statusCode)
        assertEquals(listOf("http"), openedSchemes, "Redirect '$target'")
        server.takeRequest()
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
        private const val DIM_100 = 100
        private const val EXPECTED_TWO_REQUESTS = 2
        private const val EXPECTED_THREE_REQUESTS = 3
        private const val EXPECTED_FIVE_REQUESTS = 5
    }
}
