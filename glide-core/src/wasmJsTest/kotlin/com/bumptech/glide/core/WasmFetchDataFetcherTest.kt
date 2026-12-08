@file:OptIn(ExperimentalWasmJsInterop::class)
@file:Suppress("MagicNumber", "TooManyFunctions")

package com.bumptech.glide.core

import com.bumptech.glide.core.load.CoreHttpException
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.data.WasmFetchDataFetcher
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreLazyHeaders
import com.bumptech.glide.core.load.model.defaultUserAgent
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import okio.BufferedSource

private fun saveFetchGlobals(): JsAny =
    js("({ fetch: globalThis.fetch, AbortController: globalThis.AbortController })")

private fun restoreFetchGlobals(saved: JsAny): Unit =
    js(
        """{
            globalThis.fetch = saved.fetch;
            globalThis.AbortController = saved.AbortController;
        }"""
    )

private fun installFetchMockOk(expectedBytes: JsAny): JsAny =
    js(
        """{
            const state = {
                lastUrl: null,
                lastHeaderKeys: [],
                lastHeaders: {},
                abortCount: 0,
                signalAborted: false,
            };
            globalThis.AbortController = class MockAbortController {
                constructor() {
                    this.signal = { aborted: false, listeners: [] };
                }
                abort() {
                    state.abortCount += 1;
                    this.signal.aborted = true;
                    state.signalAborted = true;
                    for (const fn of this.signal.listeners) {
                        fn();
                    }
                }
            };
            globalThis.fetch = (url, init) => {
                state.lastUrl = String(url);
                const hdrs = (init && init.headers) ? init.headers : {};
                state.lastHeaders = hdrs;
                state.lastHeaderKeys = Object.keys(hdrs);
                return Promise.resolve({
                    ok: true,
                    status: 200,
                    statusText: 'OK',
                    arrayBuffer: () => Promise.resolve(expectedBytes.buffer.slice(
                        expectedBytes.byteOffset,
                        expectedBytes.byteOffset + expectedBytes.byteLength
                    )),
                });
            };
            return state;
        }"""
    )

private fun installFetchMockError(statusCode: Int, statusText: String): Unit =
    js(
        """{
            globalThis.fetch = () => Promise.resolve({
                ok: false,
                status: statusCode,
                statusText: statusText,
                arrayBuffer: () => Promise.resolve(new ArrayBuffer(0)),
            });
        }"""
    )

private fun installFetchMockHangingWithAbort(): JsAny =
    js(
        """{
            const state = { abortCount: 0, signalAborted: false };
            globalThis.AbortController = class MockAbortController {
                constructor() {
                    this.signal = { aborted: false, listeners: [] };
                }
                abort() {
                    state.abortCount += 1;
                    this.signal.aborted = true;
                    state.signalAborted = true;
                    for (const fn of this.signal.listeners) {
                        fn();
                    }
                }
            };
            globalThis.fetch = (url, init) => new Promise((resolve, reject) => {
                if (init && init.signal) {
                    init.signal.listeners.push(() => {
                        const err = new Error('The operation was aborted.');
                        err.name = 'AbortError';
                        reject(err);
                    });
                }
            });
            return state;
        }"""
    )

private fun installFetchMockExternalAbortError(): Unit =
    js(
        """{
            globalThis.fetch = () => {
                const err = new Error('External browser abort');
                err.name = 'AbortError';
                return Promise.reject(err);
            };
        }"""
    )

private fun installFetchMockResponseGetterThrows(): Unit =
    js(
        """{
            globalThis.fetch = () => Promise.resolve({
                get ok() {
                    throw new Error('response.ok getter failed');
                },
                status: 200,
                statusText: 'OK',
                arrayBuffer: () => Promise.resolve(new ArrayBuffer(4)),
            });
        }"""
    )

private fun installFetchMockThrowingArrayBufferConversion(): Unit =
    js(
        """{
            globalThis.fetch = () => Promise.resolve({
                ok: true,
                status: 200,
                statusText: 'OK',
                arrayBuffer: () => Promise.resolve(new Proxy({}, {
                    get() {
                        throw new TypeError('Cannot perform Construct on a detached ArrayBuffer');
                    }
                })),
            });
        }"""
    )

private fun installFetchMockNonThenableResponse(): Unit =
    js(
        """{
            globalThis.fetch = () => ({});
        }"""
    )

private fun installFetchMockThrowingErrorRejection(): Unit =
    js(
        """{
            globalThis.fetch = () => Promise.reject({
                get message() {
                    throw new Error('Hostile message getter');
                },
                toString() {
                    throw new Error('Hostile toString');
                },
            });
        }"""
    )

private fun mockStateLastUrl(state: JsAny): String = js("state.lastUrl || ''")

private fun mockStateHeaderValue(state: JsAny, key: String): String? =
    js(
        "Object.prototype.hasOwnProperty.call(state.lastHeaders, key) ? " +
            "String(state.lastHeaders[key]) : null"
    )

private fun mockStateHasHeader(state: JsAny, key: String): Boolean =
    js("Object.prototype.hasOwnProperty.call(state.lastHeaders, key)")

private fun mockStateAbortCount(state: JsAny): Int = js("state.abortCount | 0")

private fun mockStateSignalAborted(state: JsAny): Boolean = js("Boolean(state.signalAborted)")

public class WasmFetchDataFetcherTest {
    @Test
    public fun defaultUserAgentIsNullOnWasmJs() {
        assertNull(defaultUserAgent())
        assertNull(CoreLazyHeaders.Builder.getSanitizedUserAgent())
        assertTrue(CoreLazyHeaders.Builder().build().getHeaders().isEmpty())
    }

    @Test
    public fun fetchStripsForbiddenHeadersAndReturnsExactBytes() = runTest {
        val saved = saveFetchGlobals()
        try {
            val payload = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
            val state = installFetchMockOk(payload.toJsUint8Array())

            val headers =
                CoreLazyHeaders.Builder()
                    .addHeader("User-Agent", "GlideWasmTest/1.0")
                    .addHeader("Cookie", "sid=12345")
                    .addHeader("Origin", "https://attacker.invalid")
                    .addHeader("Sec-Fetch-Mode", "cors")
                    .addHeader("Proxy-Authorization", "Basic abc")
                    .addHeader("Authorization", "Bearer valid-token")
                    .addHeader("X-Custom-Header", "allowed-value")
                    .addHeader("Accept", "image/png")
                    .build()
            val url = CoreGlideUrl("https://cdn.example.com/images/sample.png", headers)
            val fetcher = WasmFetchDataFetcher(url)

            val received = fetcher.fetchBytes()
            fetcher.cleanup()

            assertContentEquals(payload, received)
            assertEquals("https://cdn.example.com/images/sample.png", mockStateLastUrl(state))
            assertEquals("Bearer valid-token", mockStateHeaderValue(state, "Authorization"))
            assertEquals("allowed-value", mockStateHeaderValue(state, "X-Custom-Header"))
            assertEquals("image/png", mockStateHeaderValue(state, "Accept"))
            assertTrue(!mockStateHasHeader(state, "User-Agent"))
            assertTrue(!mockStateHasHeader(state, "Cookie"))
            assertTrue(!mockStateHasHeader(state, "Origin"))
            assertTrue(!mockStateHasHeader(state, "Sec-Fetch-Mode"))
            assertTrue(!mockStateHasHeader(state, "Proxy-Authorization"))
        } finally {
            restoreFetchGlobals(saved)
        }
    }

    @Test
    public fun nonOkHttpStatusThrowsCoreHttpExceptionWithExactStatusCode() = runTest {
        val saved = saveFetchGlobals()
        try {
            installFetchMockError(404, "Not Found")
            val fetcher404 =
                WasmFetchDataFetcher(CoreGlideUrl("https://cdn.example.com/missing.png"))
            val ex404 = assertFailsWith<CoreHttpException> { fetcher404.fetchBytes() }
            assertEquals(404, ex404.statusCode)
            fetcher404.cleanup()

            installFetchMockError(500, "Internal Server Error")
            val fetcher500 = WasmFetchDataFetcher(CoreGlideUrl("https://cdn.example.com/boom.png"))
            val ex500 = assertFailsWith<CoreHttpException> { fetcher500.fetchBytes() }
            assertEquals(500, ex500.statusCode)
            fetcher500.cleanup()
        } finally {
            restoreFetchGlobals(saved)
        }
    }

    @Test
    public fun coroutineCancellationInvokesAbortControllerAndPropagatesCancellationException() =
        runTest {
            val saved = saveFetchGlobals()
            try {
                val state = installFetchMockHangingWithAbort()
                val fetcher = WasmFetchDataFetcher(CoreGlideUrl("https://cdn.example.com/slow.png"))

                val deferred = async { fetcher.fetchBytes() }
                yield()
                deferred.cancel()

                assertFailsWith<CancellationException> { deferred.await() }
                assertEquals(1, mockStateAbortCount(state))
                assertTrue(mockStateSignalAborted(state))
                fetcher.cleanup()
            } finally {
                restoreFetchGlobals(saved)
            }
        }

    @Test
    public fun externalUnrequestedAbortErrorReportsCoreHttpExceptionInsteadOfHanging() = runTest {
        val saved = saveFetchGlobals()
        try {
            installFetchMockExternalAbortError()

            // 1. fetchBytes throws CoreHttpException with UNKNOWN status code
            val suspendFetcher =
                WasmFetchDataFetcher(CoreGlideUrl("https://cdn.example.com/aborted.png"))
            val ex = assertFailsWith<CoreHttpException> { suspendFetcher.fetchBytes() }
            assertEquals(CoreHttpException.UNKNOWN, ex.statusCode)
            suspendFetcher.cleanup()

            // 2. loadData invokes onLoadFailed(CoreHttpException) without hanging
            val callbackFetcher =
                WasmFetchDataFetcher(CoreGlideUrl("https://cdn.example.com/aborted-cb.png"))
            val failure = CompletableDeferred<Exception>()
            callbackFetcher.loadData(
                CorePriority.NORMAL,
                object : CoreDataFetcher.DataCallback<BufferedSource> {
                    override fun onDataReady(data: BufferedSource?) {
                        failure.completeExceptionally(
                            AssertionError("Expected failure, got data: $data")
                        )
                    }

                    override fun onLoadFailed(e: Exception) {
                        failure.complete(e)
                    }
                },
            )
            val callbackError = assertIs<CoreHttpException>(failure.await())
            assertEquals(CoreHttpException.UNKNOWN, callbackError.statusCode)
            callbackFetcher.cleanup()
        } finally {
            restoreFetchGlobals(saved)
        }
    }

    @Test
    public fun onFulfilledAndInteropExceptionsFailCleanlyWithoutHanging() = runTest {
        val saved = saveFetchGlobals()
        try {
            // 1. JS getter throws inside handleFetchResponse (first onFulfilled).
            installFetchMockResponseGetterThrows()
            val getterFetcher =
                WasmFetchDataFetcher(CoreGlideUrl("https://cdn.example.com/getter-err.png"))
            val getterEx = assertFailsWith<CoreHttpException> { getterFetcher.fetchBytes() }
            assertEquals(CoreHttpException.UNKNOWN, getterEx.statusCode)
            assertTrue(getterEx.message.orEmpty().contains("response.ok getter failed"))
            getterFetcher.cleanup()

            // 2. Detached / throwing ArrayBuffer inside readResponseBody (second onFulfilled).
            installFetchMockThrowingArrayBufferConversion()
            val bufferFetcher =
                WasmFetchDataFetcher(CoreGlideUrl("https://cdn.example.com/detached.png"))
            val bufferEx = assertFailsWith<CoreHttpException> { bufferFetcher.fetchBytes() }
            assertEquals(CoreHttpException.UNKNOWN, bufferEx.statusCode)
            assertTrue(bufferEx.message.orEmpty().contains("detached ArrayBuffer"))
            bufferFetcher.cleanup()

            // 3. loadData invokes onLoadFailed when onDataReady throws inside onFulfilled.
            val payload = byteArrayOf(1, 2, 3, 4)
            installFetchMockOk(payload.toJsUint8Array())
            val callbackThrowFetcher =
                WasmFetchDataFetcher(CoreGlideUrl("https://cdn.example.com/cb-throw.png"))
            val cbFailure = CompletableDeferred<Exception>()
            callbackThrowFetcher.loadData(
                CorePriority.NORMAL,
                object : CoreDataFetcher.DataCallback<BufferedSource> {
                    override fun onDataReady(data: BufferedSource?) {
                        throw IllegalStateException("Consumer callback failure")
                    }

                    override fun onLoadFailed(e: Exception) {
                        cbFailure.complete(e)
                    }
                },
            )
            val cbError = assertIs<CoreHttpException>(cbFailure.await())
            assertTrue(cbError.message.orEmpty().contains("Consumer callback failure"))
            callbackThrowFetcher.cleanup()

            // 4. Non-thenable fetch return and hostile rejection object do not hang or leak.
            installFetchMockNonThenableResponse()
            val nonThenableFetcher =
                WasmFetchDataFetcher(CoreGlideUrl("https://cdn.example.com/non-thenable.png"))
            val nonThenableEx =
                assertFailsWith<CoreHttpException> { nonThenableFetcher.fetchBytes() }
            assertEquals(CoreHttpException.UNKNOWN, nonThenableEx.statusCode)
            nonThenableFetcher.cleanup()

            installFetchMockThrowingErrorRejection()
            val hostileFetcher =
                WasmFetchDataFetcher(CoreGlideUrl("https://cdn.example.com/hostile-err.png"))
            val hostileEx = assertFailsWith<CoreHttpException> { hostileFetcher.fetchBytes() }
            assertEquals(CoreHttpException.UNKNOWN, hostileEx.statusCode)
            hostileFetcher.cleanup()
        } finally {
            restoreFetchGlobals(saved)
        }
    }
}
