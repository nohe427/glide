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
import io.ktor.client.plugins.pluginOrNull
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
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

private suspend fun runFetch(fetcher: KtorFetcher): Result<ByteArray> =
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
