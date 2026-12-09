package com.bumptech.glide.ktor

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreHttpException
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreHeaders
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.cookies.cookies
import io.ktor.client.plugins.pluginOrNull
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import okio.BufferedSource

public class KtorFetcherTest {
    private fun headersMap(vararg entries: Pair<String, String>): CoreHeaders =
        object : CoreHeaders {
            override fun getHeaders(): Map<String, String> = linkedMapOf(*entries)
        }

    @Test
    public fun fetchBytesAndSource_200Ok_returnsExactBytes() = runTest {
        val expected = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val client =
            HttpClient(
                MockEngine {
                    respond(
                        content = expected,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "image/png"),
                    )
                }
            )
        try {
            val url = CoreGlideUrl("https://cdn.example.com/logo.png")
            val bytesFetcher = KtorFetcher(client, url)
            assertEquals(BufferedSource::class, bytesFetcher.dataClass)
            assertEquals(CoreDataSource.REMOTE, bytesFetcher.dataSource)
            assertContentEquals(expected, bytesFetcher.fetchBytes())
            bytesFetcher.cleanup()

            val sourceFetcher = KtorFetcher(client, url)
            val source = sourceFetcher.fetchSource()
            assertContentEquals(expected, source.readByteArray())
            sourceFetcher.cleanup()
        } finally {
            client.close()
        }
    }

    @Test
    public fun loadDataCallback_200Ok_deliversExactBytes() = runTest {
        val expected = "glide-ktor-callback-payload".encodeToByteArray()
        val client =
            HttpClient(MockEngine { respond(content = expected, status = HttpStatusCode.OK) })
        val fetcher = KtorFetcher(client, CoreGlideUrl("https://cdn.example.com/item.bin"))
        try {
            val delivered = CompletableDeferred<ByteArray>()
            fetcher.loadData(
                CorePriority.HIGH,
                object : CoreDataFetcher.DataCallback<BufferedSource> {
                    override fun onDataReady(data: BufferedSource?) {
                        delivered.complete(checkNotNull(data).readByteArray())
                    }

                    override fun onLoadFailed(e: Exception) {
                        delivered.completeExceptionally(e)
                    }
                },
            )
            assertContentEquals(expected, delivered.await())
        } finally {
            fetcher.cleanup()
            client.close()
        }
    }

    @Test
    public fun customAndDefaultHeaders_forwardedWithUrlOverridePrecedence() = runTest {
        val captured = ArrayList<HttpRequestData>()
        val client =
            HttpClient(
                MockEngine { request ->
                    captured.add(request)
                    respond(content = byteArrayOf(1, 2, 3), status = HttpStatusCode.OK)
                }
            )
        try {
            val url =
                CoreGlideUrl(
                    "https://api.example.com/avatar.webp",
                    headersMap("Accept" to "image/webp", "X-Url-Header" to "from-url"),
                )
            val config =
                KtorFetcherConfig(
                    defaultHeaders =
                        mapOf(
                            "accept" to "*/*",
                            "X-Default-Header" to "from-config",
                            "User-Agent" to "GlideKtorTest/1.0",
                        )
                )
            val fetcher = KtorFetcher(client, url, config)
            assertContentEquals(byteArrayOf(1, 2, 3), fetcher.fetchBytes())
            fetcher.cleanup()

            assertEquals(1, captured.size)
            val req = captured[0]
            assertEquals("image/webp", req.headers["Accept"])
            assertEquals("from-url", req.headers["X-Url-Header"])
            assertEquals("from-config", req.headers["X-Default-Header"])
            assertEquals("GlideKtorTest/1.0", req.headers["User-Agent"])
        } finally {
            client.close()
        }
    }

    @Test
    public fun non2xxResponses_4xxAnd5xx_throwCoreHttpExceptionWithExactStatusCode() = runTest {
        val statuses =
            listOf(
                HttpStatusCode.BadRequest,
                HttpStatusCode.Unauthorized,
                HttpStatusCode.Forbidden,
                HttpStatusCode.NotFound,
                HttpStatusCode.InternalServerError,
                HttpStatusCode.BadGateway,
                HttpStatusCode.ServiceUnavailable,
            )
        for (status in statuses) {
            val client = HttpClient(MockEngine { respond(content = "error", status = status) })
            val fetcher = KtorFetcher(client, CoreGlideUrl("https://example.com/${status.value}"))
            try {
                val error = assertFailsWith<CoreHttpException> { fetcher.fetchBytes() }
                assertEquals(status.value, error.statusCode)
            } finally {
                fetcher.cleanup()
                client.close()
            }
        }
    }

    @Test
    public fun crossOriginRedirect_all3xx_stripsSensitiveHeadersEvenWithAutoRedirectClient() =
        runTest {
            val redirectCodes =
                listOf(
                    HttpStatusCode.MovedPermanently, // 301
                    HttpStatusCode.Found, // 302
                    HttpStatusCode.SeeOther, // 303
                    HttpStatusCode.TemporaryRedirect, // 307
                    HttpStatusCode.PermanentRedirect, // 308
                )
            for (code in redirectCodes) {
                verifyCrossOriginRedirectStripping(code)
            }
        }

    private suspend fun verifyCrossOriginRedirectStripping(code: HttpStatusCode) {
        val captured = ArrayList<HttpRequestData>()
        // Intentionally leave default followRedirects = true on the caller's HttpClient!
        val client =
            HttpClient(
                MockEngine { request ->
                    captured.add(request)
                    if (request.url.host == "origin.example.com") {
                        respond(
                            content = ByteArray(0),
                            status = code,
                            headers =
                                headersOf(
                                    HttpHeaders.Location,
                                    "https://other.example.net/final.png",
                                ),
                        )
                    } else {
                        respond(
                            content = "ok-${code.value}".encodeToByteArray(),
                            status = HttpStatusCode.OK,
                        )
                    }
                }
            )
        assertNotNull(client.pluginOrNull(HttpRedirect))
        val url =
            CoreGlideUrl(
                "https://origin.example.com/start.png",
                headersMap(
                    "AuThOrIzAtIoN" to "Bearer secret-token",
                    "pRoXy-AuThOrIzAtIoN" to "Basic cHJveHk=",
                    "cOoKiE" to "session=abc",
                    "COOKIE2" to "legacy=xyz",
                    "Accept" to "image/png",
                    "X-Custom" to "keep-me",
                    "User-Agent" to "GlideKtorAgent",
                ),
            )
        val fetcher = KtorFetcher(client, url)
        try {
            assertEquals("ok-${code.value}", fetcher.fetchBytes().decodeToString())
            assertEquals(2, captured.size)
            assertEquals("Bearer secret-token", captured[0].headers["Authorization"])
            assertEquals("Basic cHJveHk=", captured[0].headers["Proxy-Authorization"])
            assertEquals("session=abc", captured[0].headers["Cookie"])
            assertEquals("legacy=xyz", captured[0].headers["Cookie2"])

            assertNull(captured[1].headers["Authorization"])
            assertNull(captured[1].headers["Proxy-Authorization"])
            assertNull(captured[1].headers["Cookie"])
            assertNull(captured[1].headers["Cookie2"])
            assertEquals("image/png", captured[1].headers["Accept"])
            assertEquals("keep-me", captured[1].headers["X-Custom"])
            assertEquals("GlideKtorAgent", captured[1].headers["User-Agent"])
        } finally {
            fetcher.cleanup()
            assertTrue(client.coroutineContext[Job]?.isActive == true)
            client.close()
        }
    }

    @Test
    public fun crossOriginRedirect_withStrippingDisabled_retainsSensitiveHeaders() = runTest {
        val captured = ArrayList<HttpRequestData>()
        val client =
            HttpClient(
                MockEngine { request ->
                    captured.add(request)
                    if (request.url.host == "a.example.com") {
                        respond(
                            content = ByteArray(0),
                            status = HttpStatusCode.Found,
                            headers =
                                headersOf(HttpHeaders.Location, "https://b.example.org/target.png"),
                        )
                    } else {
                        respond(content = byteArrayOf(7), status = HttpStatusCode.OK)
                    }
                }
            )
        val url =
            CoreGlideUrl(
                "https://a.example.com/start.png",
                headersMap("Authorization" to "Bearer keep", "Cookie" to "id=1"),
            )
        val config = KtorFetcherConfig(stripSensitiveHeadersOnCrossOriginRedirects = false)
        val fetcher = KtorFetcher(client, url, config)
        try {
            assertContentEquals(byteArrayOf(7), fetcher.fetchBytes())
            assertEquals(2, captured.size)
            assertEquals("Bearer keep", captured[1].headers["Authorization"])
            assertEquals("id=1", captured[1].headers["Cookie"])
        } finally {
            fetcher.cleanup()
            client.close()
        }
    }

    @Test
    public fun sameOriginRedirects_includingDefaultPortNormalization_retainAllHeaders() = runTest {
        val pairs =
            listOf(
                "http://example.com:80/a" to "http://EXAMPLE.COM/b",
                "https://example.com:443/a" to "https://example.com/b",
                "https://example.com:8443/a" to "https://EXAMPLE.COM:8443/b",
            )
        for ((startUrl, targetUrl) in pairs) {
            val captured = ArrayList<HttpRequestData>()
            val client =
                HttpClient(
                    MockEngine { request ->
                        captured.add(request)
                        if (captured.size == 1) {
                            respond(
                                content = ByteArray(0),
                                status = HttpStatusCode.Found,
                                headers = headersOf(HttpHeaders.Location, targetUrl),
                            )
                        } else {
                            respond(content = byteArrayOf(42), status = HttpStatusCode.OK)
                        }
                    }
                )
            val url =
                CoreGlideUrl(
                    startUrl,
                    headersMap(
                        "Authorization" to "Bearer same-origin",
                        "Cookie" to "sid=99",
                        "X-Custom" to "val",
                    ),
                )
            val fetcher = KtorFetcher(client, url)
            try {
                assertContentEquals(byteArrayOf(42), fetcher.fetchBytes())
                assertEquals(2, captured.size)
                assertEquals("Bearer same-origin", captured[1].headers["Authorization"])
                assertEquals("sid=99", captured[1].headers["Cookie"])
                assertEquals("val", captured[1].headers["X-Custom"])
            } finally {
                fetcher.cleanup()
                client.close()
            }
        }
    }

    @Test
    public fun redirectCap_fiveRedirectsSucceed_sixthFailsWithCoreHttpException() = runTest {
        val client5 =
            HttpClient(
                MockEngine { request ->
                    val path = request.url.encodedPath
                    val hop = path.removePrefix("/hop").toInt()
                    if (hop < 5) {
                        respond(
                            content = ByteArray(0),
                            status = HttpStatusCode.Found,
                            headers = headersOf(HttpHeaders.Location, "/hop${hop + 1}"),
                        )
                    } else {
                        respond(content = "done".encodeToByteArray(), status = HttpStatusCode.OK)
                    }
                }
            )
        val fetcher5 = KtorFetcher(client5, CoreGlideUrl("https://example.com/hop0"))
        try {
            assertEquals("done", fetcher5.fetchBytes().decodeToString())
        } finally {
            fetcher5.cleanup()
            client5.close()
        }

        val client6 =
            HttpClient(
                MockEngine { request ->
                    val hop = request.url.encodedPath.removePrefix("/hop").toInt()
                    respond(
                        content = ByteArray(0),
                        status = HttpStatusCode.Found,
                        headers = headersOf(HttpHeaders.Location, "/hop${hop + 1}"),
                    )
                }
            )
        val fetcher6 = KtorFetcher(client6, CoreGlideUrl("https://example.com/hop0"))
        try {
            val error = assertFailsWith<CoreHttpException> { fetcher6.fetchBytes() }
            assertEquals(CoreHttpException.UNKNOWN, error.statusCode)
            assertTrue(error.message?.contains("Too many") == true)
        } finally {
            fetcher6.cleanup()
            client6.close()
        }
    }

    @Test
    public fun redirectLoop_selfLoopAndMultiHopCycle_failWithCoreHttpException() = runTest {
        val selfLoopClient =
            HttpClient(
                MockEngine {
                    respond(
                        content = ByteArray(0),
                        status = HttpStatusCode.Found,
                        headers = headersOf(HttpHeaders.Location, "https://example.com/self.png"),
                    )
                }
            )
        val selfFetcher = KtorFetcher(selfLoopClient, CoreGlideUrl("https://example.com/self.png"))
        try {
            val error = assertFailsWith<CoreHttpException> { selfFetcher.fetchBytes() }
            assertTrue(error.message?.contains("loop", ignoreCase = true) == true)
        } finally {
            selfFetcher.cleanup()
            selfLoopClient.close()
        }

        val cycleClient =
            HttpClient(
                MockEngine { request ->
                    val next =
                        if (request.url.encodedPath == "/a") {
                            "https://example.com/b"
                        } else {
                            "https://example.com/a"
                        }
                    respond(
                        content = ByteArray(0),
                        status = HttpStatusCode.MovedPermanently,
                        headers = headersOf(HttpHeaders.Location, next),
                    )
                }
            )
        val cycleFetcher = KtorFetcher(cycleClient, CoreGlideUrl("https://example.com/a"))
        try {
            val error = assertFailsWith<CoreHttpException> { cycleFetcher.fetchBytes() }
            assertTrue(error.message?.contains("loop", ignoreCase = true) == true)
        } finally {
            cycleFetcher.cleanup()
            cycleClient.close()
        }
    }

    @Test
    public fun invalidRedirectLocation_emptyBlankMissingOrMalformed_failsWithCoreHttpException() =
        runTest {
            val badLocations: List<String?> =
                listOf(
                    null,
                    "",
                    "   ",
                    "://missing-scheme",
                    "http://[invalid/path",
                    "ftp://example.com/image.png",
                    "javascript:alert(1)",
                    "http://",
                    "https://bad host.example.com/img.png",
                )
            for (badLocation in badLocations) {
                val client =
                    HttpClient(
                        MockEngine {
                            val responseHeaders =
                                if (badLocation != null) {
                                    headersOf(HttpHeaders.Location, badLocation)
                                } else {
                                    headersOf()
                                }
                            respond(
                                content = ByteArray(0),
                                status = HttpStatusCode.Found,
                                headers = responseHeaders,
                            )
                        }
                    )
                val fetcher = KtorFetcher(client, CoreGlideUrl("https://example.com/start"))
                try {
                    val error = assertFailsWith<CoreHttpException> { fetcher.fetchBytes() }
                    assertEquals(HttpStatusCode.Found.value, error.statusCode)
                } finally {
                    fetcher.cleanup()
                    client.close()
                }
            }
        }

    @Test
    public fun relativeAndProtocolRelativeLocations_resolveProperlyAndEnforceOriginPolicy() =
        runTest {
            val captured = ArrayList<HttpRequestData>()
            val client = HttpClient(buildRelativeRedirectChainEngine(captured))
            val url =
                CoreGlideUrl(
                    "https://origin.example.com/a/b/start.png",
                    headersMap("Authorization" to "Bearer secret", "X-Trace" to "trace-1"),
                )
            val fetcher = KtorFetcher(client, url)
            try {
                assertEquals("resolved", fetcher.fetchBytes().decodeToString())
                assertEquals(5, captured.size)
                assertEquals("Bearer secret", captured[1].headers["Authorization"])
                assertEquals("Bearer secret", captured[2].headers["Authorization"])
                assertEquals("Bearer secret", captured[3].headers["Authorization"])
                assertNull(captured[4].headers["Authorization"])
                assertEquals("trace-1", captured[4].headers["X-Trace"])
            } finally {
                fetcher.cleanup()
                client.close()
            }
        }

    private fun buildRelativeRedirectChainEngine(
        captured: MutableList<HttpRequestData>
    ): MockEngine = MockEngine { request ->
        captured.add(request)
        when (request.url.toString()) {
            "https://origin.example.com/a/b/start.png" ->
                respond(
                    content = ByteArray(0),
                    status = HttpStatusCode.Found,
                    headers = headersOf(HttpHeaders.Location, "nested/img.png"),
                )
            "https://origin.example.com/a/b/nested/img.png" ->
                respond(
                    content = ByteArray(0),
                    status = HttpStatusCode.Found,
                    headers = headersOf(HttpHeaders.Location, "/next.png"),
                )
            "https://origin.example.com/next.png" ->
                respond(
                    content = ByteArray(0),
                    status = HttpStatusCode.Found,
                    headers = headersOf(HttpHeaders.Location, "?v=2"),
                )
            "https://origin.example.com/next.png?v=2" ->
                respond(
                    content = ByteArray(0),
                    status = HttpStatusCode.Found,
                    headers = headersOf(HttpHeaders.Location, "//other.example.com/cross.png"),
                )
            "https://other.example.com/cross.png" ->
                respond(content = "resolved".encodeToByteArray(), status = HttpStatusCode.OK)
            else ->
                respond(content = "unexpected: ${request.url}", status = HttpStatusCode.NotFound)
        }
    }

    @Test
    public fun opaqueBrowserCorsResponse_statusZero_failsGracefullyWithCoreHttpException() =
        runTest {
            val client =
                HttpClient(
                    MockEngine {
                        respond(content = ByteArray(0), status = HttpStatusCode(0, "Opaque"))
                    }
                )
            val fetcher = KtorFetcher(client, CoreGlideUrl("https://cors.example.com/img.png"))
            try {
                val error = assertFailsWith<CoreHttpException> { fetcher.fetchBytes() }
                assertEquals(0, error.statusCode)
                assertNotNull(error.message)
                assertTrue(error.message!!.contains("Opaque", ignoreCase = true))
            } finally {
                fetcher.cleanup()
                client.close()
            }
        }

    @Test
    public fun cancellation_coroutineCancelAndFetcherCancel_propagateAndCleanupCleanly() = runTest {
        val requestStarted = CompletableDeferred<Unit>()
        val requestCancelled = CompletableDeferred<Unit>()
        val client =
            HttpClient(
                MockEngine {
                    requestStarted.complete(Unit)
                    try {
                        awaitCancellation()
                    } catch (e: CancellationException) {
                        requestCancelled.complete(Unit)
                        throw e
                    }
                }
            )
        val fetcher = KtorFetcher(client, CoreGlideUrl("https://slow.example.com/large.bin"))
        try {
            val deferred = async { fetcher.fetchBytes() }
            requestStarted.await()
            fetcher.cancel()
            requestCancelled.await()
            assertFailsWith<CancellationException> { deferred.await() }
            // Caller's HttpClient must remain open after fetcher.cancel() + cleanup().
            fetcher.cleanup()
            assertTrue(client.coroutineContext[Job]?.isActive == true)
        } finally {
            client.close()
        }
    }

    @Test
    public fun requestTimeoutMillis_exceeded_throwsCoreHttpException() = runTest {
        val client =
            HttpClient(
                MockEngine {
                    delay(5_000L)
                    respond(content = byteArrayOf(1), status = HttpStatusCode.OK)
                }
            )
        val fetcher =
            KtorFetcher(
                httpClient = client,
                glideUrl = CoreGlideUrl("https://timeout.example.com/img.png"),
                config = KtorFetcherConfig(requestTimeoutMillis = 50L),
            )
        try {
            val error = assertFailsWith<CoreHttpException> { fetcher.fetchBytes() }
            assertEquals(CoreHttpException.UNKNOWN, error.statusCode)
            assertTrue(error.message?.contains("timed out", ignoreCase = true) == true)
        } finally {
            fetcher.cleanup()
            client.close()
        }
    }
}

public class KtorFetcherUrlRedirectRegressionTest {
    @Test
    public fun emptyPathQueryRedirects_followAcrossDistinctQueries() = runTest {
        val capturedUrls = ArrayList<String>()
        val nextUrl =
            mapOf(
                "https://example.com?step=1" to "https://example.com?step=2",
                "https://example.com?step=2" to "https://example.com?next=/final.png",
            )
        val client =
            HttpClient(
                MockEngine { request ->
                    val urlString = request.url.toString()
                    capturedUrls.add(urlString)
                    val target = nextUrl[urlString]
                    when {
                        target != null ->
                            respond(
                                content = ByteArray(0),
                                status = HttpStatusCode.Found,
                                headers = headersOf(HttpHeaders.Location, target),
                            )
                        urlString == "https://example.com?next=/final.png" ->
                            respond("query-redirect-ok".encodeToByteArray(), HttpStatusCode.OK)
                        else -> respond("unexpected", HttpStatusCode.NotFound)
                    }
                }
            )
        val fetcher = KtorFetcher(client, CoreGlideUrl("https://example.com?step=1"))
        try {
            assertEquals("query-redirect-ok", fetcher.fetchBytes().decodeToString())
            assertEquals(
                listOf(
                    "https://example.com?step=1",
                    "https://example.com?step=2",
                    "https://example.com?next=/final.png",
                ),
                capturedUrls,
            )
        } finally {
            fetcher.cleanup()
            client.close()
        }
    }

    @Test
    public fun emptyPathQueryRedirects_differingOnlyInCaseOrDefaultPortTriggerLoopGuard() =
        runTest {
            val client =
                HttpClient(
                    MockEngine {
                        respond(
                            content = ByteArray(0),
                            status = HttpStatusCode.Found,
                            headers =
                                headersOf(HttpHeaders.Location, "HTTPS://Example.COM:443?step=1"),
                        )
                    }
                )
            val fetcher = KtorFetcher(client, CoreGlideUrl("https://example.com?step=1"))
            try {
                val error = assertFailsWith<CoreHttpException> { fetcher.fetchBytes() }
                assertTrue(error.message?.contains("loop", ignoreCase = true) == true)
            } finally {
                fetcher.cleanup()
                client.close()
            }
        }

    @Test
    public fun relativeRedirectsWithDoubleSlashesAndDotSegments_preserveDoubleSlashes() = runTest {
        val capturedPaths = ArrayList<String>()
        val hops =
            mapOf(
                "/start" to "/cdn-cgi/image/w=400/https://origin.example/pic.jpg",
                "/cdn-cgi/image/w=400/https://origin.example/pic.jpg" to "/assets//photo.png",
                "/assets//photo.png" to "/.//a",
                "//a" to "/a//../b",
            )
        val client =
            HttpClient(
                MockEngine { request ->
                    val path = request.url.encodedPath
                    capturedPaths.add(path)
                    val next = hops[path]
                    when {
                        next != null ->
                            respond(
                                content = ByteArray(0),
                                status = HttpStatusCode.Found,
                                headers = headersOf(HttpHeaders.Location, next),
                            )
                        path == "/a/b" ->
                            respond("double-slash-ok".encodeToByteArray(), HttpStatusCode.OK)
                        else -> respond("unexpected: ${request.url}", HttpStatusCode.NotFound)
                    }
                }
            )
        val fetcher = KtorFetcher(client, CoreGlideUrl("https://cdn.example.com/start"))
        try {
            assertEquals("double-slash-ok", fetcher.fetchBytes().decodeToString())
            assertEquals(
                listOf(
                    "/start",
                    "/cdn-cgi/image/w=400/https://origin.example/pic.jpg",
                    "/assets//photo.png",
                    "//a",
                    "/a/b",
                ),
                capturedPaths,
            )
        } finally {
            fetcher.cleanup()
            client.close()
        }
    }
}

private const val REGRESSION_STATUS_NOT_FOUND = 404
private const val REGRESSION_STATUS_SERVER_ERROR = 500
private const val REGRESSION_STATUS_UNAVAILABLE = 503

private fun createTwoHopRedirectEngine(
    capturedHeaders: MutableList<Map<String, String>>? = null
): io.ktor.client.engine.mock.MockEngine =
    io.ktor.client.engine.mock.MockEngine { request ->
        capturedHeaders?.add(
            request.headers.entries().associate { (k, v) -> k to v.joinToString(",") }
        )
        when (request.url.toString()) {
            "https://origin.example/start" ->
                respond(
                    content = "",
                    status = io.ktor.http.HttpStatusCode.Found,
                    headers =
                        io.ktor.http.headersOf(
                            io.ktor.http.HttpHeaders.Location,
                            "https://cdn.example/hop2",
                        ),
                )
            "https://cdn.example/hop2" ->
                respond(
                    content = "",
                    status = io.ktor.http.HttpStatusCode.Found,
                    headers =
                        io.ktor.http.headersOf(
                            io.ktor.http.HttpHeaders.Location,
                            "https://cdn.example/final",
                        ),
                )
            else -> respond(content = "final-payload", status = io.ktor.http.HttpStatusCode.OK)
        }
    }

private fun createStatusMatrixEngine(): io.ktor.client.engine.mock.MockEngine =
    io.ktor.client.engine.mock.MockEngine { request ->
        when (request.url.encodedPath) {
            "/redirect-ok" ->
                respond(
                    content = "",
                    status = io.ktor.http.HttpStatusCode.Found,
                    headers =
                        io.ktor.http.headersOf(
                            io.ktor.http.HttpHeaders.Location,
                            "https://cdn.example/ok",
                        ),
                )
            "/ok" -> respond(content = "ok-after-redirect", status = io.ktor.http.HttpStatusCode.OK)
            "/redirect-404" ->
                respond(
                    content = "",
                    status = io.ktor.http.HttpStatusCode.Found,
                    headers =
                        io.ktor.http.headersOf(
                            io.ktor.http.HttpHeaders.Location,
                            "https://cdn.example/missing",
                        ),
                )
            "/missing" ->
                respond(content = "missing", status = io.ktor.http.HttpStatusCode.NotFound)
            "/boom" ->
                respond(content = "boom", status = io.ktor.http.HttpStatusCode.InternalServerError)
            else ->
                respond(
                    content = "unavailable",
                    status = io.ktor.http.HttpStatusCode.ServiceUnavailable,
                )
        }
    }

private fun buildTestCoreHeaders(
    entries: Map<String, String>
): com.bumptech.glide.core.load.model.CoreHeaders =
    com.bumptech.glide.core.load.model.CoreLazyHeaders.Builder()
        .apply {
            for ((key, value) in entries) {
                setHeader(key, value)
            }
        }
        .build()

private suspend fun fetchSingleUrl(
    client: io.ktor.client.HttpClient,
    url: String,
    config: KtorFetcherConfig = KtorFetcherConfig(),
    headers: com.bumptech.glide.core.load.model.CoreHeaders =
        com.bumptech.glide.core.load.model.CoreHeaders.DEFAULT,
): Result<ByteArray> {
    val glideUrl = com.bumptech.glide.core.load.model.CoreGlideUrl(url, headers)
    val fetcher = KtorFetcher(client, glideUrl, config)
    return try {
        runFetch(fetcher)
    } finally {
        fetcher.cleanup()
    }
}

private suspend fun runFetch(fetcher: CoreDataFetcher<BufferedSource>): Result<ByteArray> =
    kotlinx.coroutines.suspendCancellableCoroutine { cont ->
        fetcher.loadData(
            priority = com.bumptech.glide.core.CorePriority.NORMAL,
            callback =
                object :
                    com.bumptech.glide.core.load.data.CoreDataFetcher.DataCallback<
                        okio.BufferedSource
                    > {
                    override fun onDataReady(data: okio.BufferedSource?) {
                        if (cont.isActive) {
                            val bytes = if (data != null) data.readByteArray() else ByteArray(0)
                            cont.resume(Result.success(bytes))
                        }
                    }

                    override fun onLoadFailed(e: Exception) {
                        if (cont.isActive) {
                            cont.resume(Result.failure(e))
                        }
                    }
                },
        )
    }

class KtorFetcherSecurityRegressionTest {
    @kotlin.test.Test
    fun explicitHttpRedirectEnforcesMaxRedirectsAndStripsCrossOriginCredentials() =
        kotlinx.coroutines.test.runTest {
            val capturedHeadersByHop = mutableListOf<Map<String, String>>()
            val callerClient =
                io.ktor.client.HttpClient(createTwoHopRedirectEngine(capturedHeadersByHop)) {
                    install(io.ktor.client.plugins.HttpRedirect) {
                        checkHttpMethod = false
                        allowHttpsDowngrade = true
                    }
                }
            try {
                kotlin.test.assertTrue(needsNoRedirectDerivation(callerClient))
                val headers =
                    buildTestCoreHeaders(
                        mapOf(
                            "Authorization" to "Bearer secret",
                            "Proxy-Authorization" to "Basic abc",
                            "Cookie" to "sid=1",
                            "Cookie2" to "sid2=2",
                            "X-Custom" to "keep-me",
                        )
                    )
                val failure =
                    kotlin.test.assertIs<com.bumptech.glide.core.load.CoreHttpException>(
                        fetchSingleUrl(
                                client = callerClient,
                                url = "https://origin.example/start",
                                config = KtorFetcherConfig(maxRedirects = 1),
                                headers = headers,
                            )
                            .exceptionOrNull()
                    )
                kotlin.test.assertTrue(
                    failure.message?.contains("redirect", ignoreCase = true) == true,
                    "Expected redirect limit failure message, got: ${failure.message}",
                )
                kotlin.test.assertEquals(2, capturedHeadersByHop.size)
                kotlin.test.assertEquals("Bearer secret", capturedHeadersByHop[0]["Authorization"])
                kotlin.test.assertNull(capturedHeadersByHop[1]["Authorization"])
                kotlin.test.assertNull(capturedHeadersByHop[1]["Proxy-Authorization"])
                kotlin.test.assertNull(capturedHeadersByHop[1]["Cookie"])
                kotlin.test.assertNull(capturedHeadersByHop[1]["Cookie2"])
                kotlin.test.assertEquals("keep-me", capturedHeadersByHop[1]["X-Custom"])
            } finally {
                callerClient.close()
            }
        }

    @kotlin.test.Test
    fun explicitHttpRedirectLeavesCallerClientOpenAndUnmutated() =
        kotlinx.coroutines.test.runTest {
            val callerClient =
                io.ktor.client.HttpClient(createTwoHopRedirectEngine()) {
                    install(io.ktor.client.plugins.HttpRedirect)
                }
            try {
                val okResult = fetchSingleUrl(callerClient, "https://origin.example/start")
                kotlin.test.assertEquals("final-payload", okResult.getOrThrow().decodeToString())
                kotlin.test.assertNotNull(
                    callerClient.pluginOrNull(io.ktor.client.plugins.HttpRedirect)
                )
                val callerResponse = callerClient.get("https://origin.example/start")
                kotlin.test.assertEquals(io.ktor.http.HttpStatusCode.OK, callerResponse.status)
            } finally {
                callerClient.close()
            }
        }

    @kotlin.test.Test
    fun explicitHttpRedirectEnforcesLoopDetectionWithoutInfiniteKtorRedirects() =
        kotlinx.coroutines.test.runTest {
            var requestCount = 0
            val mockEngine =
                io.ktor.client.engine.mock.MockEngine { request ->
                    requestCount++
                    val next =
                        if (request.url.toString().endsWith("/a")) {
                            "https://origin.example/b"
                        } else {
                            "https://origin.example/a"
                        }
                    respond(
                        content = "",
                        status = io.ktor.http.HttpStatusCode.Found,
                        headers = io.ktor.http.headersOf(io.ktor.http.HttpHeaders.Location, next),
                    )
                }
            val callerClient =
                io.ktor.client.HttpClient(mockEngine) {
                    install(io.ktor.client.plugins.HttpRedirect)
                }
            try {
                val failure =
                    kotlin.test.assertIs<com.bumptech.glide.core.load.CoreHttpException>(
                        fetchSingleUrl(callerClient, "https://origin.example/a").exceptionOrNull()
                    )
                kotlin.test.assertTrue(failure.message?.contains("loop", ignoreCase = true) == true)
                kotlin.test.assertEquals(2, requestCount)
            } finally {
                callerClient.close()
            }
        }

    @kotlin.test.Test
    fun followRedirectsFalseWithExplicitHttpRedirectStillEnforcesPolicy() =
        kotlinx.coroutines.test.runTest {
            val capturedHeadersByHop = mutableListOf<Map<String, String>>()
            val callerClient =
                io.ktor.client.HttpClient(createTwoHopRedirectEngine(capturedHeadersByHop)) {
                    followRedirects = false
                    install(io.ktor.client.plugins.HttpRedirect)
                }
            try {
                kotlin.test.assertTrue(needsNoRedirectDerivation(callerClient))
                val failure =
                    kotlin.test.assertIs<com.bumptech.glide.core.load.CoreHttpException>(
                        fetchSingleUrl(
                                client = callerClient,
                                url = "https://origin.example/start",
                                config = KtorFetcherConfig(maxRedirects = 1),
                            )
                            .exceptionOrNull()
                    )
                kotlin.test.assertTrue(
                    failure.message?.contains("redirect", ignoreCase = true) == true,
                    "Expected redirect limit failure message, got: ${failure.message}",
                )
                kotlin.test.assertEquals(2, capturedHeadersByHop.size)
            } finally {
                callerClient.close()
            }
        }

    @kotlin.test.Test
    fun expectSuccessTruePreserves3xxRedirectsAndExact4xx5xxStatuses() =
        kotlinx.coroutines.test.runTest {
            val matrixEngine = createStatusMatrixEngine()
            val clientConfigurations =
                listOf(
                    io.ktor.client.HttpClient(matrixEngine) { expectSuccess = true },
                    io.ktor.client.HttpClient(matrixEngine) {
                        followRedirects = false
                        expectSuccess = true
                    },
                    io.ktor.client.HttpClient(matrixEngine) {
                        expectSuccess = true
                        install(io.ktor.client.plugins.HttpRedirect)
                    },
                )
            try {
                for (client in clientConfigurations) {
                    assertExpectSuccessClientBehavior(client)
                }
            } finally {
                clientConfigurations.forEach { client -> client.close() }
            }
        }

    @kotlin.test.Test
    fun filterRedirectHeadersForHopCrossChecksKtorUrlAndBackslashAuthority() {
        val headers =
            mapOf(
                "Authorization" to "Bearer top-secret",
                "Proxy-Authorization" to "Basic xyz",
                "Cookie" to "a=1",
                "Cookie2" to "b=2",
                "Accept" to "image/*",
                "X-Trace" to "123",
            )
        val nonSensitive = mapOf("Accept" to "image/*", "X-Trace" to "123")

        val backslashUserInfo =
            filterRedirectHeadersForHop(
                currentUrl = "https://trusted.com/start",
                nextUrl = "https://evil.com\\@trusted.com/avatar.png",
                headers = headers,
            )
        kotlin.test.assertEquals(nonSensitive, backslashUserInfo)

        val backslashPath =
            filterRedirectHeadersForHop(
                currentUrl = "https://trusted.com/start",
                nextUrl = "https://evil.com\\trusted.com/avatar.png",
                headers = headers,
            )
        kotlin.test.assertEquals(nonSensitive, backslashPath)

        val sameOriginNormalized =
            filterRedirectHeadersForHop(
                currentUrl = "https://Trusted.COM:443/a",
                nextUrl = "https://trusted.com/b",
                headers = headers,
            )
        kotlin.test.assertEquals(headers, sameOriginNormalized)

        val portMismatch =
            filterRedirectHeadersForHop(
                currentUrl = "https://trusted.com:8443/a",
                nextUrl = "https://trusted.com/b",
                headers = headers,
            )
        kotlin.test.assertEquals(nonSensitive, portMismatch)

        val schemeUpgrade =
            filterRedirectHeadersForHop(
                currentUrl = "http://trusted.com/a",
                nextUrl = "https://trusted.com/b",
                headers = headers,
            )
        kotlin.test.assertEquals(nonSensitive, schemeUpgrade)
    }

    @kotlin.test.Test
    fun ktorUrlUtilsIsSameOriginNormalizesCaseAndPortsAndRejectsBackslashes() {
        kotlin.test.assertTrue(
            KtorUrlUtils.isSameOrigin("http://[2001:DB8::1]/a", "http://[2001:db8::1]:80/b")
        )
        kotlin.test.assertFalse(
            KtorUrlUtils.isSameOrigin("http://[2001:DB8::1]/a", "http://[2001:db8::1]:8080/b")
        )
        kotlin.test.assertFalse(
            KtorUrlUtils.isSameOrigin("https://trusted.com/a", "https://evil.com\\@trusted.com/b")
        )
        kotlin.test.assertFalse(
            KtorUrlUtils.isSameOrigin("http://trusted.com/a", "https://trusted.com/b")
        )
    }

    private suspend fun assertExpectSuccessClientBehavior(client: io.ktor.client.HttpClient) {
        val redirectOk = fetchSingleUrl(client, "https://origin.example/redirect-ok")
        kotlin.test.assertEquals("ok-after-redirect", redirectOk.getOrThrow().decodeToString())

        val missing =
            kotlin.test.assertIs<com.bumptech.glide.core.load.CoreHttpException>(
                fetchSingleUrl(client, "https://origin.example/missing").exceptionOrNull()
            )
        kotlin.test.assertEquals(REGRESSION_STATUS_NOT_FOUND, missing.statusCode)

        val redirectMissing =
            kotlin.test.assertIs<com.bumptech.glide.core.load.CoreHttpException>(
                fetchSingleUrl(client, "https://origin.example/redirect-404").exceptionOrNull()
            )
        kotlin.test.assertEquals(REGRESSION_STATUS_NOT_FOUND, redirectMissing.statusCode)

        val boom =
            kotlin.test.assertIs<com.bumptech.glide.core.load.CoreHttpException>(
                fetchSingleUrl(client, "https://origin.example/boom").exceptionOrNull()
            )
        kotlin.test.assertEquals(REGRESSION_STATUS_SERVER_ERROR, boom.statusCode)

        val unavailable =
            kotlin.test.assertIs<com.bumptech.glide.core.load.CoreHttpException>(
                fetchSingleUrl(client, "https://origin.example/unavailable").exceptionOrNull()
            )
        kotlin.test.assertEquals(REGRESSION_STATUS_UNAVAILABLE, unavailable.statusCode)

        kotlin.test.assertFailsWith<io.ktor.client.plugins.ClientRequestException> {
            client.get("https://origin.example/missing")
        }
    }
}

class KtorFetcherHardeningRegressionTest {
    @kotlin.test.Test
    fun defaultRequestSensitiveHeaders_crossOriginRedirect_areStrippedWhileNonSensitiveRetained() =
        runTest {
            val captured = ArrayList<HttpRequestData>()
            val client = buildDefaultRequestRedirectClient(captured)
            try {
                val fetcher =
                    KtorFetcher(
                        httpClient = client,
                        glideUrl =
                            CoreGlideUrl(
                                "https://origin.example/start",
                                buildTestCoreHeaders(mapOf("X-Url" to "keep-url")),
                            ),
                    )
                assertEquals("ok", fetcher.fetchBytes().decodeToString())
                fetcher.cleanup()

                assertDefaultRequestHopHeaders(captured)

                // Caller's direct HttpClient calls still receive DefaultRequest credentials.
                val directCountBefore = captured.size
                val directResp = client.get("https://other.example/direct")
                assertEquals(HttpStatusCode.OK, directResp.status)
                assertEquals(directCountBefore + 1, captured.size)
                assertEquals(
                    "Bearer default-secret",
                    captured.last().headers[HttpHeaders.Authorization],
                )
                assertEquals("default_sid=xyz", captured.last().headers[HttpHeaders.Cookie])
            } finally {
                client.close()
            }
        }

    @kotlin.test.Test
    fun httpCookies_crossOriginPortAndHttpsDowngrade_neverLeaksCapturedOrStoredCookies() = runTest {
        verifyCookieStrippingOnRedirect(
            startUrl = "https://trusted.example/start",
            redirectUrl = "http://trusted.example/start/downgrade",
            sendInitialCookieHeader = false,
            preStoreCookie = true,
        )
        verifyCookieStrippingOnRedirect(
            startUrl = "https://trusted.example/start",
            redirectUrl = "https://trusted.example:8443/start/otherport",
            sendInitialCookieHeader = false,
            preStoreCookie = true,
        )
        verifyCookieStrippingOnRedirect(
            startUrl = "https://trusted.example/start",
            redirectUrl = "https://sub.trusted.example/start/sub",
            sendInitialCookieHeader = false,
            preStoreCookie = true,
        )
        verifyCookieStrippingOnRedirect(
            startUrl = "https://trusted.example/start",
            redirectUrl = "http://trusted.example/start/downgrade",
            sendInitialCookieHeader = true,
            preStoreCookie = false,
        )
        verifyCookieStrippingOnRedirect(
            startUrl = "https://trusted.example/start",
            redirectUrl = "https://trusted.example:8443/start/otherport",
            sendInitialCookieHeader = true,
            preStoreCookie = false,
        )
    }

    @kotlin.test.Test
    fun httpCookies_withDefaultRequest_doesNotCaptureHop1CookieForCrossOriginTarget() = runTest {
        val captured = ArrayList<HttpRequestData>()
        val client =
            HttpClient(
                MockEngine { request ->
                    captured.add(request)
                    if (request.url.host == "origin.example") {
                        respond(
                            content = ByteArray(0),
                            status = HttpStatusCode.Found,
                            headers = headersOf(HttpHeaders.Location, "https://other.example/next"),
                        )
                    } else {
                        respond(content = "ok".encodeToByteArray(), status = HttpStatusCode.OK)
                    }
                }
            ) {
                install(io.ktor.client.plugins.DefaultRequest) {
                    headers.append(HttpHeaders.Cookie, "def=secret")
                }
                install(io.ktor.client.plugins.cookies.HttpCookies)
            }
        try {
            val fetcher = KtorFetcher(client, CoreGlideUrl("https://origin.example/start"))
            assertEquals("ok", fetcher.fetchBytes().decodeToString())
            fetcher.cleanup()

            assertEquals(2, captured.size)
            assertEquals("def=secret", captured[0].headers[HttpHeaders.Cookie])
            assertNull(captured[1].headers[HttpHeaders.Cookie])

            val leakedCookies = client.cookies("https://other.example/next")
            assertTrue(
                leakedCookies.isEmpty(),
                "Expected no hop-1 cookies captured for other.example, got $leakedCookies",
            )
        } finally {
            client.close()
        }
    }

    @kotlin.test.Test
    fun cleanupCancelAndLoaderClose_doNotCloseCallerCookiesPluginsOrCustomEngine() = runTest {
        val cookieStorage = TrackingCookiesStorage()
        var customPluginClosed = false
        var customEngineClosed = false
        val client =
            buildTrackingClient(
                cookieStorage = cookieStorage,
                onPluginClose = { customPluginClosed = true },
                onEngineClose = { customEngineClosed = true },
            )
        try {
            val fetcher = KtorFetcher(client, CoreGlideUrl("https://example.com/redirect"))
            assertEquals("payload", fetcher.fetchBytes().decodeToString())
            fetcher.cleanup()
            assertFalse(cookieStorage.closed || customPluginClosed || customEngineClosed)

            val cancelledFetcher = KtorFetcher(client, CoreGlideUrl("https://example.com/final"))
            cancelledFetcher.cancel()
            cancelledFetcher.cleanup()
            assertFalse(cookieStorage.closed || customPluginClosed || customEngineClosed)

            val loader = KtorUrlLoader(client)
            loader.buildLoadData(
                CoreGlideUrl("https://example.com/final"),
                100,
                100,
                com.bumptech.glide.core.load.CoreOptions(),
            )
            loader.close()
            assertFalse(cookieStorage.closed || customPluginClosed || customEngineClosed)
            assertTrue(client.coroutineContext[Job]?.isActive == true)

            // Direct HttpClient call still follows redirects normally.
            assertEquals(HttpStatusCode.OK, client.get("https://example.com/redirect").status)
        } finally {
            client.close()
            assertTrue(cookieStorage.closed)
            assertTrue(customPluginClosed)
            assertTrue(customEngineClosed)
        }
    }

    @kotlin.test.Test
    fun coalescedFetchers_cancellingFirstWaiter_doesNotAbortSecondWaiter() = runTest {
        val requestStarted = CompletableDeferred<Unit>()
        val releaseResponse = CompletableDeferred<Unit>()
        val requestCount = com.bumptech.glide.core.concurrent.AtomicInt(0)
        val client =
            buildGatedMockClient(
                dispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher,
                requestCount = requestCount,
                requestStarted = requestStarted,
                releaseResponse = releaseResponse,
                body = "shared-ok",
            )
        val coalescer = RequestCoalescer(coroutineContext)
        try {
            val url = CoreGlideUrl("https://cdn.example/shared.png")
            val fetcher1 = KtorFetcher(client, url, KtorFetcherConfig(), coalescer)
            val fetcher2 = KtorFetcher(client, url, KtorFetcherConfig(), coalescer)

            var fetcher1Callbacks = 0
            val fetcher2Result = CompletableDeferred<ByteArray>()
            fetcher1.loadData(
                CorePriority.NORMAL,
                object : CoreDataFetcher.DataCallback<BufferedSource> {
                    override fun onDataReady(data: BufferedSource?) {
                        fetcher1Callbacks++
                    }

                    override fun onLoadFailed(e: Exception) {
                        fetcher1Callbacks++
                    }
                },
            )
            fetcher2.loadData(
                CorePriority.NORMAL,
                object : CoreDataFetcher.DataCallback<BufferedSource> {
                    override fun onDataReady(data: BufferedSource?) {
                        fetcher2Result.complete(checkNotNull(data).readByteArray())
                    }

                    override fun onLoadFailed(e: Exception) {
                        fetcher2Result.completeExceptionally(e)
                    }
                },
            )
            testScheduler.runCurrent()
            assertTrue(requestStarted.isCompleted)
            assertEquals(1, coalescer.inFlightCount)

            fetcher1.cancel()
            fetcher1.cleanup()
            releaseResponse.complete(Unit)

            assertEquals("shared-ok", fetcher2Result.await().decodeToString())
            assertEquals(1, requestCount.value)
            assertEquals(0, fetcher1Callbacks)
            fetcher2.cleanup()
        } finally {
            coalescer.close()
            client.close()
        }
    }

    @kotlin.test.Test
    fun coalescedLoaders_closingFirstLoader_doesNotAbortSecondLoaderWaiter() = runTest {
        val requestStarted = CompletableDeferred<Unit>()
        val releaseResponse = CompletableDeferred<Unit>()
        val requestCount = com.bumptech.glide.core.concurrent.AtomicInt(0)
        val client =
            buildGatedMockClient(
                dispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher,
                requestCount = requestCount,
                requestStarted = requestStarted,
                releaseResponse = releaseResponse,
                body = "loader-shared",
            )
        val coalescer = RequestCoalescer(coroutineContext)
        val loader1 = KtorUrlLoader(httpClient = client, coalescer = coalescer)
        val loader2 = KtorUrlLoader(httpClient = client, coalescer = coalescer)
        try {
            val url = CoreGlideUrl("https://cdn.example/loader-shared.png")
            val options = com.bumptech.glide.core.load.CoreOptions()
            val fetcher1 = loader1.buildLoadData(url, 100, 100, options).fetcher
            val fetcher2 = loader2.buildLoadData(url, 100, 100, options).fetcher
            val waiter1Result = async { runFetch(fetcher1) }
            val waiter2Result = async { runFetch(fetcher2) }
            testScheduler.runCurrent()
            assertTrue(requestStarted.isCompleted)

            loader1.close()
            releaseResponse.complete(Unit)

            assertTrue(waiter1Result.await().isFailure)
            assertEquals("loader-shared", waiter2Result.await().getOrThrow().decodeToString())
            assertEquals(1, requestCount.value)
        } finally {
            loader1.close()
            loader2.close()
            coalescer.close()
            client.close()
        }
    }

    @kotlin.test.Test
    fun loadData_externalCancellationAndPreCancelledScopes_failOnceWithoutHanging() = runTest {
        val client = HttpClient(MockEngine { respond(content = "ok", status = HttpStatusCode.OK) })
        try {
            // 1. Pre-cancelled KtorUrlLoader scope.
            val closedLoader = KtorUrlLoader(client)
            val preCancelledFetcher =
                closedLoader
                    .buildLoadData(
                        CoreGlideUrl("https://cdn.example/pre.png"),
                        100,
                        100,
                        com.bumptech.glide.core.load.CoreOptions(),
                    )
                    .fetcher
            closedLoader.close()
            val preLoaderErr =
                assertIs<CoreHttpException>(runFetch(preCancelledFetcher).exceptionOrNull())
            assertEquals(CoreHttpException.UNKNOWN, preLoaderErr.statusCode)
        } finally {
            client.close()
        }

        // 2. Pre-cancelled HttpClient.
        val deadClient =
            HttpClient(MockEngine { respond(content = "ok", status = HttpStatusCode.OK) })
        deadClient.cancel()
        val deadFetcher = KtorFetcher(deadClient, CoreGlideUrl("https://cdn.example/dead.png"))
        val deadErr = assertIs<CoreHttpException>(runFetch(deadFetcher).exceptionOrNull())
        assertEquals(CoreHttpException.UNKNOWN, deadErr.statusCode)
        deadFetcher.cleanup()

        // 3. In-flight KtorUrlLoader.close() and RequestCoalescer.close() notify callback once.
        verifyExternalCancelInFlight { loader, _, _ -> loader.close() }
        verifyExternalCancelInFlight { _, coalescer, _ -> coalescer.close() }
        verifyExternalCancelInFlight { _, _, clientToCancel -> clientToCancel.cancel() }
    }

    @kotlin.test.Test
    fun loadData_fetcherCancelled_neverNotifiesCallback() = runTest {
        val started = CompletableDeferred<Unit>()
        val cancelledInEngine = CompletableDeferred<Unit>()
        val client =
            HttpClient(
                MockEngine {
                    started.complete(Unit)
                    try {
                        awaitCancellation()
                    } catch (e: CancellationException) {
                        cancelledInEngine.complete(Unit)
                        throw e
                    }
                }
            )
        val coalescer = RequestCoalescer()
        val loader = KtorUrlLoader(httpClient = client, coalescer = coalescer)
        try {
            val fetcher =
                loader
                    .buildLoadData(
                        CoreGlideUrl("https://cdn.example/cancel.png"),
                        100,
                        100,
                        com.bumptech.glide.core.load.CoreOptions(),
                    )
                    .fetcher
            var callbacks = 0
            fetcher.loadData(
                CorePriority.NORMAL,
                object : CoreDataFetcher.DataCallback<BufferedSource> {
                    override fun onDataReady(data: BufferedSource?) {
                        callbacks++
                    }

                    override fun onLoadFailed(e: Exception) {
                        callbacks++
                    }
                },
            )
            started.await()
            fetcher.cancel()
            cancelledInEngine.await()
            loader.close()
            coalescer.close()
            fetcher.cleanup()
            assertEquals(0, callbacks)
        } finally {
            loader.close()
            coalescer.close()
            client.close()
        }
    }

    private suspend fun verifyExternalCancelInFlight(
        triggerCancel: (KtorUrlLoader, RequestCoalescer, HttpClient) -> Unit
    ) {
        val started = CompletableDeferred<Unit>()
        val client =
            HttpClient(
                MockEngine {
                    started.complete(Unit)
                    awaitCancellation()
                }
            )
        val coalescer = RequestCoalescer()
        val loader = KtorUrlLoader(httpClient = client, coalescer = coalescer)
        try {
            val fetcher =
                loader
                    .buildLoadData(
                        CoreGlideUrl("https://cdn.example/inflight.png"),
                        100,
                        100,
                        com.bumptech.glide.core.load.CoreOptions(),
                    )
                    .fetcher
            val callbackCount = com.bumptech.glide.core.concurrent.AtomicInt(0)
            val failureDeferred = CompletableDeferred<Exception>()
            fetcher.loadData(
                CorePriority.NORMAL,
                object : CoreDataFetcher.DataCallback<BufferedSource> {
                    override fun onDataReady(data: BufferedSource?) {
                        callbackCount.incrementAndGet()
                    }

                    override fun onLoadFailed(e: Exception) {
                        callbackCount.incrementAndGet()
                        failureDeferred.complete(e)
                    }
                },
            )
            started.await()
            triggerCancel(loader, coalescer, client)
            val error = assertIs<CoreHttpException>(failureDeferred.await())
            assertEquals(CoreHttpException.UNKNOWN, error.statusCode)
            assertEquals(1, callbackCount.value)
            fetcher.cleanup()
        } finally {
            loader.close()
            coalescer.close()
            client.close()
        }
    }

    private suspend fun verifyCookieStrippingOnRedirect(
        startUrl: String,
        redirectUrl: String,
        sendInitialCookieHeader: Boolean,
        preStoreCookie: Boolean,
    ) {
        val captured = ArrayList<HttpRequestData>()
        val storage = io.ktor.client.plugins.cookies.AcceptAllCookiesStorage()
        if (preStoreCookie) {
            storage.addCookie(
                io.ktor.http.Url(startUrl),
                io.ktor.http.Cookie(name = "pre_sid", value = "secret", secure = false),
            )
        }
        val client =
            HttpClient(
                MockEngine { request ->
                    captured.add(request)
                    if (captured.size == 1) {
                        respond(
                            content = ByteArray(0),
                            status = HttpStatusCode.Found,
                            headers = headersOf(HttpHeaders.Location, redirectUrl),
                        )
                    } else {
                        respond(content = "ok".encodeToByteArray(), status = HttpStatusCode.OK)
                    }
                }
            ) {
                install(io.ktor.client.plugins.cookies.HttpCookies) { this.storage = storage }
            }
        try {
            val glideUrl =
                if (sendInitialCookieHeader) {
                    CoreGlideUrl(startUrl, buildTestCoreHeaders(mapOf("Cookie" to "hop0=secret")))
                } else {
                    CoreGlideUrl(startUrl)
                }
            val fetcher = KtorFetcher(client, glideUrl)
            assertEquals("ok", fetcher.fetchBytes().decodeToString())
            fetcher.cleanup()

            assertEquals(2, captured.size)
            val expectedHop0 = if (sendInitialCookieHeader) "hop0=secret" else "pre_sid=secret"
            assertEquals(expectedHop0, captured[0].headers[HttpHeaders.Cookie])
            val leaked = captured[1].headers[HttpHeaders.Cookie]
            assertNull(leaked, "Cookie leaked on $startUrl -> $redirectUrl: $leaked")
        } finally {
            client.close()
        }
    }
}

class KtorFetcherPolicyCoalescingTest {
    @Test
    fun coalescedFetchers_differentMaxRedirects_doNotCoalesce() = runTest {
        val startCount = com.bumptech.glide.core.concurrent.AtomicInt(0)
        val firstStarted = CompletableDeferred<Unit>()
        val releaseRedirect = CompletableDeferred<Unit>()
        val dispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        val client =
            HttpClient(
                MockEngine(
                    io.ktor.client.engine.mock.MockEngineConfig().apply {
                        this.dispatcher = dispatcher
                        addHandler { request ->
                            if (request.url.encodedPath == "/start") {
                                startCount.incrementAndGet()
                                firstStarted.complete(Unit)
                                releaseRedirect.await()
                                respond(
                                    content = ByteArray(0),
                                    status = HttpStatusCode.Found,
                                    headers = headersOf(HttpHeaders.Location, "/final"),
                                )
                            } else {
                                respond(
                                    content = "redirect-ok".encodeToByteArray(),
                                    status = HttpStatusCode.OK,
                                )
                            }
                        }
                    }
                )
            )
        val coalescer = RequestCoalescer(coroutineContext)
        try {
            val url = CoreGlideUrl("https://cdn.example/start")
            val strict = KtorFetcher(client, url, KtorFetcherConfig(maxRedirects = 0), coalescer)
            val permissive =
                KtorFetcher(client, url, KtorFetcherConfig(maxRedirects = 2), coalescer)

            val strictDeferred = async { runCatching { strict.fetchBytes() } }
            val permissiveDeferred = async { permissive.fetchBytes().decodeToString() }
            testScheduler.runCurrent()
            assertTrue(firstStarted.isCompleted)
            assertEquals(2, coalescer.inFlightCount)

            releaseRedirect.complete(Unit)
            val strictResult = strictDeferred.await()
            val strictError = assertIs<CoreHttpException>(strictResult.exceptionOrNull())
            assertTrue(strictError.message?.contains("redirects", ignoreCase = true) == true)
            assertEquals("redirect-ok", permissiveDeferred.await())
            assertEquals(2, startCount.value)
            strict.cleanup()
            permissive.cleanup()
        } finally {
            coalescer.close()
            client.close()
        }
    }

    @Test
    fun coalescedFetchers_differentCrossOriginStripPolicy_doNotCoalesce() = runTest {
        val startCount = com.bumptech.glide.core.concurrent.AtomicInt(0)
        val targetAuthHeaders = ArrayList<String?>()
        val release = CompletableDeferred<Unit>()
        val client =
            buildCrossOriginStripPolicyTestClient(
                dispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher,
                startCount = startCount,
                targetAuthHeaders = targetAuthHeaders,
                release = release,
            )
        val coalescer = RequestCoalescer(coroutineContext)
        try {
            val url =
                CoreGlideUrl(
                    "https://origin.example/start",
                    buildTestCoreHeaders(mapOf(HttpHeaders.Authorization to "Bearer secret")),
                )
            val stripFetcher =
                KtorFetcher(
                    client,
                    url,
                    KtorFetcherConfig(stripSensitiveHeadersOnCrossOriginRedirects = true),
                    coalescer,
                )
            val retainFetcher =
                KtorFetcher(
                    client,
                    url,
                    KtorFetcherConfig(stripSensitiveHeadersOnCrossOriginRedirects = false),
                    coalescer,
                )

            val stripJob = async { stripFetcher.fetchBytes().decodeToString() }
            val retainJob = async { retainFetcher.fetchBytes().decodeToString() }
            testScheduler.runCurrent()
            assertEquals(2, coalescer.inFlightCount)

            release.complete(Unit)
            assertEquals("ok", stripJob.await())
            assertEquals("ok", retainJob.await())
            assertEquals(2, startCount.value)
            assertEquals(2, targetAuthHeaders.size)
            assertTrue(targetAuthHeaders.contains(null))
            assertTrue(targetAuthHeaders.contains("Bearer secret"))
            stripFetcher.cleanup()
            retainFetcher.cleanup()
        } finally {
            coalescer.close()
            client.close()
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun coalescedFetchers_shortTimeoutWaiter_doesNotAbortLongTimeoutLoadDataWaiter() = runTest {
        val requestStarted = CompletableDeferred<Unit>()
        val releaseResponse = CompletableDeferred<Unit>()
        val requestCount = com.bumptech.glide.core.concurrent.AtomicInt(0)
        val client =
            buildGatedMockClient(
                dispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher,
                requestCount = requestCount,
                requestStarted = requestStarted,
                releaseResponse = releaseResponse,
                body = "shared-timeout-ok",
            )
        val coalescer = RequestCoalescer(coroutineContext)
        try {
            val url = CoreGlideUrl("https://cdn.example/shared-timeout.png")
            val shortFetcher =
                KtorFetcher(client, url, KtorFetcherConfig(requestTimeoutMillis = 50L), coalescer)
            val longFetcher =
                KtorFetcher(
                    client,
                    url,
                    KtorFetcherConfig(requestTimeoutMillis = 2_000L),
                    coalescer,
                )

            val shortOutcome = async { runCatching { shortFetcher.fetchBytes() } }
            val longOutcome = CompletableDeferred<ByteArray>()
            longFetcher.loadData(
                CorePriority.NORMAL,
                object : CoreDataFetcher.DataCallback<BufferedSource> {
                    override fun onDataReady(data: BufferedSource?) {
                        longOutcome.complete(checkNotNull(data).readByteArray())
                    }

                    override fun onLoadFailed(e: Exception) {
                        longOutcome.completeExceptionally(e)
                    }
                },
            )
            testScheduler.runCurrent()
            assertTrue(requestStarted.isCompleted)
            assertEquals(1, coalescer.inFlightCount)

            testScheduler.advanceTimeBy(60L)
            testScheduler.runCurrent()

            val shortError = assertIs<CoreHttpException>(shortOutcome.await().exceptionOrNull())
            assertEquals(CoreHttpException.UNKNOWN, shortError.statusCode)
            assertTrue(shortError.message?.contains("timed out", ignoreCase = true) == true)
            assertFalse(longOutcome.isCompleted)
            assertEquals(1, coalescer.inFlightCount)

            releaseResponse.complete(Unit)
            assertEquals("shared-timeout-ok", longOutcome.await().decodeToString())
            assertEquals(1, requestCount.value)
            shortFetcher.cleanup()
            longFetcher.cleanup()
        } finally {
            coalescer.close()
            client.close()
        }
    }

    @Test
    fun fetchBytes_unrelatedAssertionError_rethrowsWithoutWrapping() = runTest {
        val client = HttpClient(MockEngine { throw AssertionError("unrelated assertion error") })
        val fetcher = KtorFetcher(client, CoreGlideUrl("https://cdn.example/error"))
        try {
            val thrown = assertFailsWith<AssertionError> { fetcher.fetchBytes() }
            assertEquals("unrelated assertion error", thrown.message)
        } finally {
            fetcher.cleanup()
            client.close()
        }
    }
}

private fun buildCrossOriginStripPolicyTestClient(
    dispatcher: CoroutineDispatcher,
    startCount: com.bumptech.glide.core.concurrent.AtomicInt,
    targetAuthHeaders: MutableList<String?>,
    release: CompletableDeferred<Unit>,
): HttpClient =
    HttpClient(
        MockEngine(
            io.ktor.client.engine.mock.MockEngineConfig().apply {
                this.dispatcher = dispatcher
                addHandler { request ->
                    if (request.url.host == "origin.example") {
                        startCount.incrementAndGet()
                        release.await()
                        respond(
                            content = ByteArray(0),
                            status = HttpStatusCode.Found,
                            headers =
                                headersOf(HttpHeaders.Location, "https://other.example/target"),
                        )
                    } else {
                        targetAuthHeaders.add(request.headers[HttpHeaders.Authorization])
                        respond(content = "ok".encodeToByteArray(), status = HttpStatusCode.OK)
                    }
                }
            }
        )
    )

private fun buildDefaultRequestRedirectClient(captured: MutableList<HttpRequestData>): HttpClient =
    HttpClient(
        MockEngine { request ->
            captured.add(request)
            when (request.url.toString()) {
                "https://origin.example/start" ->
                    respond(
                        content = ByteArray(0),
                        status = HttpStatusCode.Found,
                        headers = headersOf(HttpHeaders.Location, "https://other.example/hop1"),
                    )
                "https://other.example/hop1" ->
                    respond(
                        content = ByteArray(0),
                        status = HttpStatusCode.Found,
                        headers = headersOf(HttpHeaders.Location, "https://other.example/final"),
                    )
                else -> respond(content = "ok".encodeToByteArray(), status = HttpStatusCode.OK)
            }
        }
    ) {
        install(io.ktor.client.plugins.DefaultRequest) {
            headers.append(HttpHeaders.Authorization, "Bearer default-secret")
            headers.append(HttpHeaders.ProxyAuthorization, "Basic cHJveHk=")
            headers.append(HttpHeaders.Cookie, "default_sid=xyz")
            headers.append("Cookie2", "legacy=1")
            headers.append("X-Default", "keep-default")
        }
    }

private fun assertDefaultRequestHopHeaders(captured: List<HttpRequestData>) {
    assertEquals(3, captured.size)
    assertEquals("Bearer default-secret", captured[0].headers[HttpHeaders.Authorization])
    assertEquals("Basic cHJveHk=", captured[0].headers[HttpHeaders.ProxyAuthorization])
    assertEquals("default_sid=xyz", captured[0].headers[HttpHeaders.Cookie])
    assertEquals("legacy=1", captured[0].headers["Cookie2"])
    assertEquals("keep-default", captured[0].headers["X-Default"])
    assertEquals("keep-url", captured[0].headers["X-Url"])

    for (hopIndex in 1..2) {
        assertNull(captured[hopIndex].headers[HttpHeaders.Authorization])
        assertNull(captured[hopIndex].headers[HttpHeaders.ProxyAuthorization])
        assertNull(captured[hopIndex].headers[HttpHeaders.Cookie])
        assertNull(captured[hopIndex].headers["Cookie2"])
        assertEquals("keep-default", captured[hopIndex].headers["X-Default"])
        assertEquals("keep-url", captured[hopIndex].headers["X-Url"])
    }
}

private fun buildTrackingClient(
    cookieStorage: TrackingCookiesStorage,
    onPluginClose: () -> Unit,
    onEngineClose: () -> Unit,
): HttpClient {
    val closeTrackerPlugin =
        io.ktor.client.plugins.api.createClientPlugin("CloseTracker") {
            onClose { onPluginClose() }
        }
    val delegateEngine = MockEngine { request ->
        if (request.url.encodedPath == "/redirect") {
            respond(
                content = ByteArray(0),
                status = HttpStatusCode.Found,
                headers = headersOf(HttpHeaders.Location, "https://example.com/final"),
            )
        } else {
            respond(content = "payload".encodeToByteArray(), status = HttpStatusCode.OK)
        }
    }
    val customEngineFactory =
        object :
            io.ktor.client.engine.HttpClientEngineFactory<
                io.ktor.client.engine.mock.MockEngineConfig
            > {
            override fun create(
                block: io.ktor.client.engine.mock.MockEngineConfig.() -> Unit
            ): io.ktor.client.engine.HttpClientEngine =
                NonBaseTrackingEngine(delegateEngine, onEngineClose)
        }
    return HttpClient(customEngineFactory) {
        install(HttpRedirect)
        install(io.ktor.client.plugins.cookies.HttpCookies) { storage = cookieStorage }
        install(closeTrackerPlugin)
    }
}

private fun buildGatedMockClient(
    dispatcher: CoroutineDispatcher,
    requestCount: com.bumptech.glide.core.concurrent.AtomicInt,
    requestStarted: CompletableDeferred<Unit>,
    releaseResponse: CompletableDeferred<Unit>,
    body: String,
): HttpClient =
    HttpClient(
        MockEngine(
            io.ktor.client.engine.mock.MockEngineConfig().apply {
                this.dispatcher = dispatcher
                addHandler {
                    requestCount.incrementAndGet()
                    requestStarted.complete(Unit)
                    releaseResponse.await()
                    respond(content = body.encodeToByteArray(), status = HttpStatusCode.OK)
                }
            }
        )
    ) {
        install(HttpRedirect)
    }

private class TrackingCookiesStorage : io.ktor.client.plugins.cookies.CookiesStorage {
    private val delegate = io.ktor.client.plugins.cookies.AcceptAllCookiesStorage()
    var closed: Boolean = false
        private set

    override suspend fun get(requestUrl: io.ktor.http.Url): List<io.ktor.http.Cookie> =
        delegate.get(requestUrl)

    override suspend fun addCookie(requestUrl: io.ktor.http.Url, cookie: io.ktor.http.Cookie) =
        delegate.addCookie(requestUrl, cookie)

    override fun close() {
        closed = true
        delegate.close()
    }
}

private class NonBaseTrackingEngine(
    private val delegate: io.ktor.client.engine.HttpClientEngine,
    private val onCloseCallback: () -> Unit,
) : io.ktor.client.engine.HttpClientEngine {
    override val dispatcher: kotlinx.coroutines.CoroutineDispatcher
        get() = delegate.dispatcher

    override val config: io.ktor.client.engine.HttpClientEngineConfig
        get() = delegate.config

    override val supportedCapabilities: Set<io.ktor.client.engine.HttpClientEngineCapability<*>>
        get() = delegate.supportedCapabilities

    override val coroutineContext: kotlin.coroutines.CoroutineContext
        get() = delegate.coroutineContext

    @io.ktor.utils.io.InternalAPI
    override suspend fun execute(
        data: io.ktor.client.request.HttpRequestData
    ): io.ktor.client.request.HttpResponseData = delegate.execute(data)

    override fun close() {
        onCloseCallback()
        delegate.close()
    }
}
