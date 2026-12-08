@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.parity

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreHttpException
import com.bumptech.glide.core.load.data.WasmFetchDataFetcher
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreLazyHeaders
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.parity.fixtures.ParityFixtures
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.yield

private fun saveBrowserFetchGlobals(): JsAny =
    js("({ fetch: globalThis.fetch, AbortController: globalThis.AbortController })")

private fun restoreBrowserFetchGlobals(saved: JsAny): Unit =
    js(
        """{
            globalThis.fetch = saved.fetch;
            globalThis.AbortController = saved.AbortController;
        }"""
    )

private fun installFetchSuccessMock(jpegBytes: ByteArray): JsAny {
    val array = jsCreateBytesBuffer(jpegBytes.size)
    for (i in jpegBytes.indices) {
        jsWriteByte(array, i, jpegBytes[i].toInt() and BYTE_MASK)
    }
    return jsInstallFetchSuccessCallback(array)
}

private fun jsCreateBytesBuffer(length: Int): JsAny = js("new Uint8Array(length)")

private fun jsWriteByte(array: JsAny, index: Int, value: Int): Unit =
    js("{ array[index] = value; }")

private fun jsInstallFetchSuccessCallback(expectedBytes: JsAny): JsAny =
    js(
        """{
            const state = { fetchCount: 0, lastUrl: '', headers: {} };
            globalThis.fetch = (url, init) => {
                state.fetchCount += 1;
                state.lastUrl = String(url);
                state.headers = (init && init.headers) ? init.headers : {};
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

private fun jsInstallStatusAndAbortMocks(statusCode: Int): JsAny =
    js(
        """{
            const state = { abortCount: 0, signalAborted: false };
            globalThis.AbortController = class ParityAbortController {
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
                if (String(url).indexOf('forbidden') >= 0) {
                    return Promise.resolve({
                        ok: false,
                        status: statusCode,
                        statusText: 'Forbidden',
                        arrayBuffer: () => Promise.resolve(new ArrayBuffer(0)),
                    });
                }
                return new Promise((resolve, reject) => {
                    if (init && init.signal) {
                        init.signal.listeners.push(() => {
                            const err = new Error('Aborted');
                            err.name = 'AbortError';
                            reject(err);
                        });
                    }
                });
            };
            return state;
        }"""
    )

private fun jsReadCaptureField(state: JsAny, field: String): String =
    js(
        """{
            if (field === 'headerKeys') {
                return Object.keys(state.headers || {}).join(',');
            }
            if (field.startsWith('header:')) {
                return String((state.headers || {})[field.slice(7)] || '');
            }
            return String(state[field] ?? '');
        }"""
    )

internal actual suspend fun verifyPlatformDefaultHttpFetcherParity() {
    val saved = saveBrowserFetchGlobals()
    try {
        verifyWasmDefaultCoreFetchAndHeaderFiltering()
        verifyWasmFetchHttpErrorAndCancellation()
    } finally {
        restoreBrowserFetchGlobals(saved)
    }
}

private suspend fun verifyWasmDefaultCoreFetchAndHeaderFiltering() {
    val jpegBytes = ParityFixtures.loadExifSample("Landscape_1.jpg")
    val fetchState = installFetchSuccessMock(jpegBytes)

    // No httpClient -> uses WasmFetchModelLoader + WasmFetchDataFetcher.
    val core = ParityPlatformHarness.createGlideCore()
    try {
        val headers =
            CoreLazyHeaders.Builder()
                .addHeader("Authorization", AUTH_HEADER)
                .addHeader("Proxy-Authorization", PROXY_AUTH_HEADER)
                .addHeader("Cookie", COOKIE_HEADER)
                .addHeader("Cookie2", COOKIE2_HEADER)
                .addHeader("User-Agent", UA_HEADER)
                .addHeader("Origin", "https://evil.example")
                .addHeader("Sec-Fetch-Mode", "cors")
                .addHeader("X-Wasm-Trace", TRACE_HEADER)
                .build()
        val url = CoreGlideUrl("https://cdn.example.org/wasm-default.jpg", headers)
        val request =
            ImageRequest.Builder(url, PlatformImage::class)
                .config(
                    RequestConfig.Builder().diskCacheStrategy(CoreDiskCacheStrategy.NONE).build()
                )
                .build()

        val result = core.execute(request)
        val success = assertIs<GlideResult.Success<PlatformImage>>(result)
        try {
            assertEquals(CoreDataSource.REMOTE, success.dataSource)
            val decoded = ParityPlatformHarness.extractRgbaPixels(success.value)
            assertEquals(LANDSCAPE_W, decoded.width)
            assertEquals(LANDSCAPE_H, decoded.height)
        } finally {
            success.release()
        }

        val count = jsReadCaptureField(fetchState, "fetchCount").toInt()
        val lastUrl = jsReadCaptureField(fetchState, "lastUrl")
        val authVal = jsReadCaptureField(fetchState, "header:Authorization")
        val traceVal = jsReadCaptureField(fetchState, "header:X-Wasm-Trace")
        val keysCsv = jsReadCaptureField(fetchState, "headerKeys")
        assertEquals(1, count)
        assertEquals("https://cdn.example.org/wasm-default.jpg", lastUrl)
        assertEquals(AUTH_HEADER, authVal)
        assertEquals(TRACE_HEADER, traceVal)
        val headerKeys = keysCsv.split(",").toSet()
        for (forbidden in FORBIDDEN_HEADERS) {
            assertFalse(forbidden in headerKeys, "Forbidden header leaked: $forbidden")
        }
    } finally {
        ParityPlatformHarness.shutdown(core)
    }
}

private suspend fun verifyWasmFetchHttpErrorAndCancellation() {
    val state = jsInstallStatusAndAbortMocks(HTTP_FORBIDDEN)
    val errorFetcher = WasmFetchDataFetcher(CoreGlideUrl("https://cdn.example.org/forbidden.jpg"))
    val httpEx = assertFailsWith<CoreHttpException> { errorFetcher.fetchBytes(CorePriority.NORMAL) }
    assertEquals(HTTP_FORBIDDEN, httpEx.statusCode)
    errorFetcher.cleanup()

    val cancellableFetcher =
        WasmFetchDataFetcher(CoreGlideUrl("https://cdn.example.org/hanging.jpg"))
    var caughtCancel = false
    val scope = CoroutineScope(Dispatchers.Default)
    val deferred =
        scope.async(start = CoroutineStart.UNDISPATCHED) {
            try {
                cancellableFetcher.fetchBytes(CorePriority.NORMAL)
            } catch (e: CancellationException) {
                caughtCancel = true
                throw e
            }
        }
    deferred.cancel()
    yield()
    assertTrue(caughtCancel || deferred.isCancelled)
    assertEquals("1", jsReadCaptureField(state, "abortCount"))
    assertEquals("true", jsReadCaptureField(state, "signalAborted"))
    cancellableFetcher.cleanup()
}

private const val BYTE_MASK = 0xFF
private const val LANDSCAPE_W = 320
private const val LANDSCAPE_H = 240
private const val HTTP_FORBIDDEN = 403
private const val AUTH_HEADER = "Bearer wasm-token"
private const val PROXY_AUTH_HEADER = "Basic proxy-secret"
private const val COOKIE_HEADER = "sid=wasm-secret"
private const val COOKIE2_HEADER = "\$Version=1"
private const val UA_HEADER = "CustomForbiddenUA"
private const val TRACE_HEADER = "wasm-fetch-parity"
private val FORBIDDEN_HEADERS =
    listOf("Proxy-Authorization", "Cookie", "Cookie2", "User-Agent", "Origin", "Sec-Fetch-Mode")
