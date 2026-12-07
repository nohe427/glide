@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.ktor

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.load.CoreHttpException
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.model.CoreGlideUrl
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRedirect
import io.ktor.http.HttpStatusCode
import kotlin.coroutines.resume
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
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
        globalThis.__glideUrls = [];
        globalThis.fetch = function(input, init) {
            const url = typeof input === "string"
                ? input
                : (input && input.url ? input.url : String(input));
            const mode = init && init.redirect !== undefined
                ? String(init.redirect)
                : "undefined";
            globalThis.__glideRedirects.push(mode);
            globalThis.__glideUrls.push(url);
            if (url.indexOf("/error") >= 0) {
                return Promise.resolve(
                    new Response("err", { status: errorStatus, statusText: "Error" })
                );
            }
            if (url.indexOf("/opaque") >= 0 ||
                (url.indexOf("/redirect") >= 0 && mode === "manual")
            ) {
                return Promise.resolve({
                    status: 0,
                    statusText: "",
                    ok: false,
                    redirected: false,
                    type: "opaqueredirect",
                    headers: new Headers(),
                    body: null
                });
            }
            return Promise.resolve(
                new Response(finalBody, { status: 200, statusText: "OK" })
            );
        };
    }"""
    )

private fun recordedRedirectCount(): Int = js("globalThis.__glideRedirects.length")

private fun recordedRedirectAt(index: Int): String =
    js("String(globalThis.__glideRedirects[index])")

private fun clearRecordedFetchState(): Unit =
    js(
        """{
        delete globalThis.__glideRedirects;
        delete globalThis.__glideUrls;
    }"""
    )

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
}
