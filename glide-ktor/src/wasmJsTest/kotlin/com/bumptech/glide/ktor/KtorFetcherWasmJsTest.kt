@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.ktor

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.load.CoreHttpException
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.model.CoreGlideUrl
import io.ktor.client.HttpClient
import io.ktor.client.engine.js.Js
import io.ktor.client.engine.js.JsError
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.fetchOptions
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.prepareGet
import io.ktor.client.request.url
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpStatusCode
import io.ktor.util.putAll
import io.ktor.utils.io.ClosedByteChannelException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.JsException
import kotlin.js.js
import kotlin.js.toJsString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.runTest
import okio.BufferedSource

private const val FINAL_WASM_BODY = "final-wasm-body"
private const val HTTP_NOT_FOUND = 404

private fun saveGlobalFetch(): JsAny? = js("globalThis.fetch")

private fun restoreGlobalFetch(original: JsAny?): Unit = js("{ globalThis.fetch = original; }")

private fun installMockRedirectFetch(finalBody: String, errorStatus: Int): Unit =
    js(
        """{
        globalThis.__glideRedirects = [];
        globalThis.__glideFetchInits = [];
        globalThis.fetch = function(input, init) {
            const url = typeof input === "string" ? input : (input?.url ?? String(input));
            const mode = init?.redirect !== undefined ? String(init.redirect) : "undefined";
            globalThis.__glideRedirects.push(mode);
            globalThis.__glideFetchInits.push({
                url: url,
                redirect: mode,
                credentials: String(init?.credentials),
                mode: String(init?.mode),
                hasMarkerHeader: Boolean(
                    init?.headers &&
                        (typeof init.headers.has === "function"
                            ? init.headers.has("x-glide-wasm-follow-redirect")
                            : Object.prototype.hasOwnProperty.call(
                                init.headers,
                                "x-glide-wasm-follow-redirect"
                            ))
                )
            });
            if (url.indexOf("/sync-throw") >= 0) {
                throw new TypeError("Synchronous fetch failure");
            }
            if (url.indexOf("/reject") >= 0) return Promise.reject(new TypeError("Failed to fetch"));
            if (url.indexOf("/stream-error") >= 0) {
                const s = new ReadableStream({
                    pull() { return Promise.reject(new TypeError("Stream read failed")); }
                });
                return Promise.resolve(new Response(s, { status: 200, statusText: "OK" }));
            }
            if (url.indexOf("/error") >= 0) {
                return Promise.resolve(
                    new Response("err", { status: errorStatus, statusText: "Error" })
                );
            }
            if (url.indexOf("/opaque") >= 0 ||
                (url.indexOf("/redirect") >= 0 && mode === "manual")
            ) {
                return Promise.resolve({
                    status: 0, statusText: "", ok: false, redirected: false,
                    type: "opaqueredirect", headers: new Headers(), body: null
                });
            }
            return Promise.resolve(new Response(finalBody, { status: 200, statusText: "OK" }));
        };
    }"""
    )

private fun recordedRedirectCount(): Int = js("globalThis.__glideRedirects.length")

private fun recordedRedirectAt(index: Int): String =
    js("String(globalThis.__glideRedirects[index])")

private fun recordedFetchOption(option: String, index: Int): String =
    js("String(globalThis.__glideFetchInits[index][option])")

private fun clearRecordedFetchState(): Unit =
    js(
        """{
        delete globalThis.__glideRedirects;
        delete globalThis.__glideFetchInits;
    }"""
    )

private fun throwSyncJsTypeError(): Unit = js("{ throw new TypeError('sync js error'); }")

class KtorFetcherWasmJsTest {
    @Test
    fun defaultJsClientAllowsFollowRedirectsAndSucceedsThroughRedirect() = runTest {
        withMockedGlobalFetch {
            val client = HttpClient()
            try {
                assertTrue(isBrowserFetchEngine(client))
                assertFalse(needsNoRedirectDerivation(client))
                assertSame(client, deriveNoRedirectClientIfNeeded(client))

                val fetcher = KtorFetcher(client, CoreGlideUrl("https://cdn.example/redirect"))
                try {
                    val result = fetchWasmBytes(fetcher)
                    assertTrue(result.isSuccess, "Expected fetch to succeed: $result")
                    assertEquals(FINAL_WASM_BODY, result.getOrThrow().decodeToString())
                    assertEquals(1, recordedRedirectCount())
                    val redirectMode = recordedRedirectAt(0)
                    assertNotEquals("manual", redirectMode)
                    assertEquals("follow", redirectMode)
                } finally {
                    fetcher.cleanup()
                }
                assertTrue(client.coroutineContext.isActive)
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun explicitHttpRedirectOnJsClientDoesNotForceManualMode() = runTest {
        withMockedGlobalFetch {
            val client = HttpClient {
                install(HttpRedirect) {
                    checkHttpMethod = false
                    allowHttpsDowngrade = true
                }
            }
            try {
                assertTrue(isBrowserFetchEngine(client))
                assertFalse(needsNoRedirectDerivation(client))
                assertSame(client, deriveNoRedirectClientIfNeeded(client))

                val fetcher = KtorFetcher(client, CoreGlideUrl("https://cdn.example/redirect"))
                try {
                    val result = fetchWasmBytes(fetcher)
                    assertTrue(result.isSuccess, "Expected fetch to succeed: $result")
                    assertEquals(FINAL_WASM_BODY, result.getOrThrow().decodeToString())
                    assertEquals(1, recordedRedirectCount())
                    assertEquals("follow", recordedRedirectAt(0))
                } finally {
                    fetcher.cleanup()
                }
                assertTrue(client.coroutineContext.isActive)
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun followRedirectsFalseOnJsClientForcesFollowRedirectViaFetchOptions() = runTest {
        withMockedGlobalFetch {
            val client = HttpClient { followRedirects = false }
            try {
                assertTrue(isBrowserFetchEngine(client))
                assertFalse(needsNoRedirectDerivation(client))
                assertSame(client, deriveNoRedirectClientIfNeeded(client))

                val fetcher = KtorFetcher(client, CoreGlideUrl("https://cdn.example/redirect"))
                try {
                    val result = fetchWasmBytes(fetcher)
                    assertTrue(result.isSuccess, "Expected fetch to succeed: $result")
                    assertEquals(FINAL_WASM_BODY, result.getOrThrow().decodeToString())
                    assertEquals(1, recordedRedirectCount())
                    assertNotEquals("manual", recordedRedirectAt(0))
                    assertEquals("follow", recordedRedirectAt(0))
                } finally {
                    fetcher.cleanup()
                }
                assertTrue(client.coroutineContext.isActive)
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun followRedirectsFalseWithExplicitHttpRedirectOnJsClientForcesFollowRedirect() = runTest {
        withMockedGlobalFetch {
            val client = HttpClient {
                followRedirects = false
                install(HttpRedirect) {
                    checkHttpMethod = false
                    allowHttpsDowngrade = true
                }
            }
            try {
                assertTrue(isBrowserFetchEngine(client))
                assertFalse(needsNoRedirectDerivation(client))
                assertSame(client, deriveNoRedirectClientIfNeeded(client))

                val fetcher = KtorFetcher(client, CoreGlideUrl("https://cdn.example/redirect"))
                try {
                    val result = fetchWasmBytes(fetcher)
                    assertTrue(result.isSuccess, "Expected fetch to succeed: $result")
                    assertEquals(FINAL_WASM_BODY, result.getOrThrow().decodeToString())
                    assertEquals(1, recordedRedirectCount())
                    assertNotEquals("manual", recordedRedirectAt(0))
                    assertEquals("follow", recordedRedirectAt(0))
                } finally {
                    fetcher.cleanup()
                }
                assertTrue(client.coroutineContext.isActive)
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun jsClientWithExpectSuccessStillReportsExactErrorStatusCode() = runTest {
        withMockedGlobalFetch {
            val client = HttpClient { expectSuccess = true }
            try {
                val fetcher = KtorFetcher(client, CoreGlideUrl("https://cdn.example/error"))
                try {
                    val result = fetchWasmBytes(fetcher)
                    val failure = assertIs<CoreHttpException>(result.exceptionOrNull())
                    assertEquals(HTTP_NOT_FOUND, failure.statusCode)
                } finally {
                    fetcher.cleanup()
                }
                assertTrue(client.coroutineContext.isActive)
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun jsClientOpaqueStatusZeroProducesCoreHttpException() = runTest {
        withMockedGlobalFetch {
            val client = HttpClient()
            try {
                val fetcher = KtorFetcher(client, CoreGlideUrl("https://cdn.example/opaque"))
                try {
                    val result = fetchWasmBytes(fetcher)
                    val failure = assertIs<CoreHttpException>(result.exceptionOrNull())
                    assertFalse(failure.message.isNullOrBlank())
                } finally {
                    fetcher.cleanup()
                }
                assertTrue(client.coroutineContext.isActive)
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun mockEngineOnWasmJsStillEnforcesManualRedirects() = runTest {
        val mockClient =
            HttpClient(
                MockEngine { respond(content = FINAL_WASM_BODY, status = HttpStatusCode.OK) }
            )
        try {
            assertFalse(isBrowserFetchEngine(mockClient))
            assertTrue(needsNoRedirectDerivation(mockClient))
        } finally {
            mockClient.close()
        }
    }
}

class KtorWasmJsPlatformRegressionTest {

    @Test
    fun defaultRequestFetchOptionsArePreservedAndNotSkipped() = runTest {
        withMockedGlobalFetch {
            val template =
                HttpRequestBuilder().apply {
                    fetchOptions {
                        credentials = "include".toJsString()
                        mode = "cors".toJsString()
                    }
                }
            val client = HttpClient {
                defaultRequest { setAttributes { putAll(template.attributes) } }
            }
            try {
                val fetcher = KtorFetcher(client, CoreGlideUrl("https://cdn.example/redirect"))
                try {
                    val result = fetchWasmBytes(fetcher)
                    assertTrue(result.isSuccess, "Expected fetch to succeed: $result")
                    assertEquals(FINAL_WASM_BODY, result.getOrThrow().decodeToString())
                    assertEquals(1, recordedRedirectCount())
                    assertEquals("follow", recordedRedirectAt(0))
                    assertEquals("include", recordedFetchOption("credentials", 0))
                    assertEquals("cors", recordedFetchOption("mode", 0))
                } finally {
                    fetcher.cleanup()
                }
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun requestPipelinePluginFetchOptionsAreNotOverwritten() = runTest {
        withMockedGlobalFetch {
            val plugin =
                createClientPlugin("TestFetchOptionsPlugin") {
                    onRequest { request, _ ->
                        request.fetchOptions {
                            credentials = "same-origin".toJsString()
                            mode = "no-cors".toJsString()
                        }
                    }
                }
            val client = HttpClient { install(plugin) }
            try {
                val fetcher = KtorFetcher(client, CoreGlideUrl("https://cdn.example/redirect"))
                try {
                    val result = fetchWasmBytes(fetcher)
                    assertTrue(result.isSuccess, "Expected fetch to succeed: $result")
                    assertEquals(FINAL_WASM_BODY, result.getOrThrow().decodeToString())
                    assertEquals(1, recordedRedirectCount())
                    assertEquals("follow", recordedRedirectAt(0))
                    assertEquals("same-origin", recordedFetchOption("credentials", 0))
                    assertEquals("no-cors", recordedFetchOption("mode", 0))
                } finally {
                    fetcher.cleanup()
                }
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun engineConfigureRequestPreservesOptionsWhileForcingFollowRedirect() = runTest {
        withMockedGlobalFetch {
            val client =
                HttpClient(Js) {
                    followRedirects = false
                    engine {
                        configureRequest {
                            credentials = "include".toJsString()
                            mode = "cors".toJsString()
                            redirect = "manual".toJsString()
                        }
                    }
                }
            try {
                val fetcher = KtorFetcher(client, CoreGlideUrl("https://cdn.example/redirect"))
                try {
                    val result = fetchWasmBytes(fetcher)
                    assertTrue(result.isSuccess, "Expected fetch to succeed: $result")
                    assertEquals(FINAL_WASM_BODY, result.getOrThrow().decodeToString())
                    assertEquals(1, recordedRedirectCount())
                    assertEquals("follow", recordedRedirectAt(0))
                    assertEquals("include", recordedFetchOption("credentials", 0))
                    assertEquals("cors", recordedFetchOption("mode", 0))
                } finally {
                    fetcher.cleanup()
                }
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun directHttpClientCallRetainsManualRedirectAfterKtorFetcherUse() = runTest {
        withMockedGlobalFetch {
            val client = HttpClient { followRedirects = false }
            try {
                val fetcher = KtorFetcher(client, CoreGlideUrl("https://cdn.example/redirect"))
                try {
                    val result = fetchWasmBytes(fetcher)
                    assertTrue(result.isSuccess, "Expected fetch to succeed: $result")
                } finally {
                    fetcher.cleanup()
                }
                val directResponse = client.get("https://cdn.example/redirect")
                assertEquals(2, recordedRedirectCount())
                assertEquals("follow", recordedRedirectAt(0))
                assertEquals("manual", recordedRedirectAt(1))
                assertEquals(0, directResponse.status.value)
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun preExistingFetchOptionsOnRequestBuilderAreNotOverwritten() = runTest {
        withMockedGlobalFetch {
            val client = HttpClient()
            try {
                val builder =
                    HttpRequestBuilder().apply {
                        fetchOptions {
                            credentials = "include".toJsString()
                            mode = "same-origin".toJsString()
                        }
                    }
                configurePlatformSingleHopRequest(builder, client)
                val response =
                    client
                        .prepareGet {
                            takeFrom(builder)
                            url("https://cdn.example/redirect")
                        }
                        .execute()
                assertEquals(HttpStatusCode.OK, response.status)
                assertEquals(1, recordedRedirectCount())
                assertEquals("follow", recordedRedirectAt(0))
                assertEquals("include", recordedFetchOption("credentials", 0))
                assertEquals("same-origin", recordedFetchOption("mode", 0))
                assertEquals("false", recordedFetchOption("hasMarkerHeader", 0))
            } finally {
                client.close()
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    @Test
    fun mapPlatformFetchThrowableMapsJsAndKtorFetchErrorsOnly() {
        val url = "https://cdn.example/image.png"
        val jsError = JsError("network error".toJsString())
        val mappedJsError = assertNotNull(mapPlatformFetchThrowable(jsError, url))
        assertEquals(CoreHttpException.UNKNOWN, mappedJsError.statusCode)
        assertSame(jsError, mappedJsError.cause)

        val ktorFetchError = Error("Fail to fetch", jsError)
        val mappedKtorError = assertNotNull(mapPlatformFetchThrowable(ktorFetchError, url))
        assertEquals(CoreHttpException.UNKNOWN, mappedKtorError.statusCode)
        assertSame(ktorFetchError, mappedKtorError.cause)

        val ktorMessageOnlyError = Error("Fail to fetch")
        val mappedMsgOnly = assertNotNull(mapPlatformFetchThrowable(ktorMessageOnlyError, url))
        assertEquals(CoreHttpException.UNKNOWN, mappedMsgOnly.statusCode)

        val syncJsException =
            try {
                throwSyncJsTypeError()
            } catch (t: Throwable) {
                t
            }
        assertIs<JsException>(syncJsException)
        val mappedJsException = assertNotNull(mapPlatformFetchThrowable(syncJsException, url))
        assertEquals(CoreHttpException.UNKNOWN, mappedJsException.statusCode)
        assertSame(syncJsException, mappedJsException.cause)

        assertNull(mapPlatformFetchThrowable(CancellationException("cancelled"), url))
        assertNull(mapPlatformFetchThrowable(AssertionError("assertion"), url))
        assertNull(mapPlatformFetchThrowable(OutOfMemoryError("oom"), url))
        assertNull(mapPlatformFetchThrowable(NotImplementedError("todo"), url))
        assertNull(mapPlatformFetchThrowable(Error("unrelated vm error"), url))
        assertNull(mapPlatformFetchThrowable(IllegalStateException("regular exception"), url))
    }

    @Test
    fun ktorRejectedFetchProducesErrorMappedToCoreHttpException() = runTest {
        withMockedGlobalFetch {
            val url = "https://cdn.example/reject"
            val failure = captureClientPrepareGetFailure(url)
            assertFalse(failure is Exception)
            val mapped = assertNotNull(mapPlatformFetchThrowable(failure, url))
            assertEquals(CoreHttpException.UNKNOWN, mapped.statusCode)
            assertSame(failure, mapped.cause)
            assertWasmFetcherFailsWithUnknownHttpStatus(url)
        }
    }

    @Test
    fun ktorReadableStreamErrorProducesClosedChannelWrappingJsError() = runTest {
        withMockedGlobalFetch {
            val url = "https://cdn.example/stream-error"
            val failure = captureClientPrepareGetFailure(url)
            assertIs<ClosedByteChannelException>(failure)
            val rootJsError = assertIs<JsError>(failure.cause)
            val mappedRoot = assertNotNull(mapPlatformFetchThrowable(rootJsError, url))
            assertEquals(CoreHttpException.UNKNOWN, mappedRoot.statusCode)
            assertSame(rootJsError, mappedRoot.cause)
            assertWasmFetcherFailsWithUnknownHttpStatus(url)
        }
    }

    @Test
    fun ktorSyncFetchThrowProducesJsExceptionMappedToCoreHttpException() = runTest {
        withMockedGlobalFetch {
            val url = "https://cdn.example/sync-throw"
            val failure = captureClientPrepareGetFailure(url)
            assertIs<JsException>(failure)
            val mapped = assertNotNull(mapPlatformFetchThrowable(failure, url))
            assertEquals(CoreHttpException.UNKNOWN, mapped.statusCode)
            assertSame(failure, mapped.cause)
            assertWasmFetcherFailsWithUnknownHttpStatus(url)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun captureClientPrepareGetFailure(url: String): Throwable {
        val client = HttpClient()
        try {
            val caught =
                try {
                    client.prepareGet(url).execute { it.readRawBytes() }
                    null
                } catch (t: Throwable) {
                    t
                }
            return assertNotNull(caught)
        } finally {
            client.close()
        }
    }
}

class KtorWasmJsFollowRedirectsFetchOptionsTest {
    @Test
    fun followRedirectsFalseWithDefaultRequestFetchOptionsForcesFollowAndPreservesOptions() =
        runTest {
            withMockedGlobalFetch {
                val template =
                    HttpRequestBuilder().apply {
                        fetchOptions {
                            credentials = "include".toJsString()
                            mode = "cors".toJsString()
                        }
                    }
                val client =
                    HttpClient(Js) {
                        followRedirects = false
                        defaultRequest { setAttributes { putAll(template.attributes) } }
                    }
                try {
                    val fetcher = KtorFetcher(client, CoreGlideUrl("https://cdn.example/redirect"))
                    try {
                        val result = fetchWasmBytes(fetcher)
                        assertTrue(result.isSuccess, "Expected fetch to succeed: $result")
                        assertEquals(FINAL_WASM_BODY, result.getOrThrow().decodeToString())
                    } finally {
                        fetcher.cleanup()
                    }
                    val directResponse = client.get("https://cdn.example/redirect")
                    assertEquals(2, recordedRedirectCount())
                    assertEquals("follow", recordedRedirectAt(0))
                    assertEquals("include", recordedFetchOption("credentials", 0))
                    assertEquals("cors", recordedFetchOption("mode", 0))
                    assertEquals("false", recordedFetchOption("hasMarkerHeader", 0))
                    assertEquals("manual", recordedRedirectAt(1))
                    assertEquals("include", recordedFetchOption("credentials", 1))
                    assertEquals("cors", recordedFetchOption("mode", 1))
                    assertEquals(0, directResponse.status.value)
                } finally {
                    client.close()
                }
            }
        }

    @Test
    fun followRedirectsFalseWithOnRequestPluginFetchOptionsForcesFollowAndPreservesOptions() =
        runTest {
            withMockedGlobalFetch {
                val plugin =
                    createClientPlugin("TestFollowRedirectOverridePlugin") {
                        onRequest { request, _ ->
                            request.fetchOptions {
                                credentials = "same-origin".toJsString()
                                mode = "no-cors".toJsString()
                                redirect = "manual".toJsString()
                            }
                        }
                    }
                val client =
                    HttpClient(Js) {
                        followRedirects = false
                        install(plugin)
                    }
                try {
                    val fetcher = KtorFetcher(client, CoreGlideUrl("https://cdn.example/redirect"))
                    try {
                        val result = fetchWasmBytes(fetcher)
                        assertTrue(result.isSuccess, "Expected fetch to succeed: $result")
                        assertEquals(FINAL_WASM_BODY, result.getOrThrow().decodeToString())
                    } finally {
                        fetcher.cleanup()
                    }
                    val directResponse = client.get("https://cdn.example/redirect")
                    assertEquals(2, recordedRedirectCount())
                    assertEquals("follow", recordedRedirectAt(0))
                    assertEquals("same-origin", recordedFetchOption("credentials", 0))
                    assertEquals("no-cors", recordedFetchOption("mode", 0))
                    assertEquals("false", recordedFetchOption("hasMarkerHeader", 0))
                    assertEquals("manual", recordedRedirectAt(1))
                    assertEquals("same-origin", recordedFetchOption("credentials", 1))
                    assertEquals("no-cors", recordedFetchOption("mode", 1))
                    assertEquals(0, directResponse.status.value)
                } finally {
                    client.close()
                }
            }
        }

    @Test
    fun followRedirectsFalseWithPreExistingFetchOptionsForcesFollowAndPreservesOptions() = runTest {
        withMockedGlobalFetch {
            val client = HttpClient(Js) { followRedirects = false }
            try {
                val builder =
                    HttpRequestBuilder().apply {
                        fetchOptions {
                            credentials = "include".toJsString()
                            mode = "same-origin".toJsString()
                        }
                    }
                configurePlatformSingleHopRequest(builder, client)
                val response =
                    client
                        .prepareGet {
                            takeFrom(builder)
                            url("https://cdn.example/redirect")
                        }
                        .execute()
                assertEquals(HttpStatusCode.OK, response.status)
                assertEquals(1, recordedRedirectCount())
                assertEquals("follow", recordedRedirectAt(0))
                assertEquals("include", recordedFetchOption("credentials", 0))
                assertEquals("same-origin", recordedFetchOption("mode", 0))
                assertEquals("false", recordedFetchOption("hasMarkerHeader", 0))
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun followRedirectsFalseWithDefaultRequestAndConcurrentDirectCallPreservesIsolation() =
        runTest {
            withMockedGlobalFetch {
                val template =
                    HttpRequestBuilder().apply {
                        fetchOptions {
                            credentials = "include".toJsString()
                            mode = "cors".toJsString()
                        }
                    }
                val client =
                    HttpClient(Js) {
                        followRedirects = false
                        defaultRequest { setAttributes { putAll(template.attributes) } }
                        engine {
                            configureRequest {
                                cache = "no-store".toJsString()
                                redirect = "manual".toJsString()
                            }
                        }
                    }
                try {
                    val fetcher =
                        KtorFetcher(
                            client,
                            CoreGlideUrl("https://cdn.example/redirect?caller=fetcher"),
                        )
                    try {
                        val fetcherDeferred = async { fetchWasmBytes(fetcher) }
                        val directDeferred = async {
                            client.get("https://cdn.example/redirect?caller=direct")
                        }
                        val fetcherResult = fetcherDeferred.await()
                        val directResponse = directDeferred.await()
                        assertTrue(
                            fetcherResult.isSuccess,
                            "Expected fetch success: $fetcherResult",
                        )
                        assertEquals(FINAL_WASM_BODY, fetcherResult.getOrThrow().decodeToString())
                        assertEquals(0, directResponse.status.value)
                        assertEquals(2, recordedRedirectCount())
                        val fetcherIdx = indexOfRecordedUrlContaining("caller=fetcher")
                        val directIdx = indexOfRecordedUrlContaining("caller=direct")
                        assertTrue(fetcherIdx >= 0 && directIdx >= 0)
                        assertEquals("follow", recordedFetchOption("redirect", fetcherIdx))
                        assertEquals("include", recordedFetchOption("credentials", fetcherIdx))
                        assertEquals("cors", recordedFetchOption("mode", fetcherIdx))
                        assertEquals("false", recordedFetchOption("hasMarkerHeader", fetcherIdx))
                        assertEquals("manual", recordedFetchOption("redirect", directIdx))
                        assertEquals("include", recordedFetchOption("credentials", directIdx))
                        assertEquals("cors", recordedFetchOption("mode", directIdx))
                        assertEquals("false", recordedFetchOption("hasMarkerHeader", directIdx))
                    } finally {
                        fetcher.cleanup()
                    }
                } finally {
                    client.close()
                }
            }
        }

    private fun indexOfRecordedUrlContaining(substring: String): Int =
        (0 until recordedRedirectCount()).firstOrNull {
            recordedFetchOption("url", it).contains(substring)
        } ?: -1
}

private suspend inline fun withMockedGlobalFetch(block: () -> Unit) {
    val savedFetch = saveGlobalFetch()
    installMockRedirectFetch(finalBody = FINAL_WASM_BODY, errorStatus = HTTP_NOT_FOUND)
    try {
        block()
    } finally {
        restoreGlobalFetch(savedFetch)
        clearRecordedFetchState()
    }
}

private suspend fun fetchWasmBytes(fetcher: KtorFetcher): Result<ByteArray> =
    suspendCancellableCoroutine { cont ->
        fetcher.loadData(
            priority = CorePriority.NORMAL,
            callback =
                object : CoreDataFetcher.DataCallback<BufferedSource> {
                    override fun onDataReady(data: BufferedSource?) {
                        if (cont.isActive) {
                            val bytes =
                                if (data != null) {
                                    data.readByteArray()
                                } else {
                                    ByteArray(0)
                                }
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

private suspend fun assertWasmFetcherFailsWithUnknownHttpStatus(url: String) {
    val client = HttpClient()
    try {
        val fetcher = KtorFetcher(client, CoreGlideUrl(url))
        try {
            val result = fetchWasmBytes(fetcher)
            val httpFailure = assertIs<CoreHttpException>(result.exceptionOrNull())
            assertEquals(CoreHttpException.UNKNOWN, httpFailure.statusCode)
        } finally {
            fetcher.cleanup()
        }
    } finally {
        client.close()
    }
}
