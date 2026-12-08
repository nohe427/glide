@file:OptIn(ExperimentalWasmJsInterop::class)
@file:Suppress("TooManyFunctions")

package com.bumptech.glide.core

import com.bumptech.glide.core.concurrent.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlinx.coroutines.suspendCancellableCoroutine

private const val BYTE_MASK = 0xFF

/** Exception carrying the stringified rejection reason from a JavaScript `Promise`. */
internal class JsPromiseException(message: String, val isAbortError: Boolean = false) :
    RuntimeException(message)

// --- Promise / Error interop ---

internal fun jsPromiseThen(
    promise: JsAny,
    onFulfilled: (JsAny?) -> Unit,
    onRejected: (JsAny?) -> Unit,
): Unit = js("promise.then(onFulfilled, onRejected)")

internal fun jsErrorMessage(error: JsAny?): String =
    js(
        "error == null ? 'Unknown JS error' : " +
            "(typeof error === 'string' ? error : " +
            "(error.message ? String(error.message) : String(error)))"
    )

internal fun jsIsAbortError(error: JsAny?): Boolean =
    js("error != null && typeof error === 'object' && error.name === 'AbortError'")

@Suppress("TooGenericExceptionCaught")
internal suspend fun awaitJsPromise(
    promise: JsAny,
    onCancel: (() -> Unit)? = null,
    onDiscarded: ((JsAny) -> Unit)? = null,
): JsAny? = suspendCancellableCoroutine { continuation ->
    val resumed = AtomicBoolean(false)
    if (onCancel != null) {
        continuation.invokeOnCancellation { onCancel() }
    }
    try {
        jsPromiseThen(
            promise = promise,
            onFulfilled = { value ->
                handleJsPromiseFulfilled(continuation, resumed, value, onDiscarded)
            },
            onRejected = { error ->
                failContinuationOnce(continuation, resumed, buildJsPromiseException(error))
            },
        )
    } catch (t: Throwable) {
        failContinuationOnce(continuation, resumed, t)
    }
}

@Suppress("TooGenericExceptionCaught")
private fun handleJsPromiseFulfilled(
    continuation: kotlinx.coroutines.CancellableContinuation<JsAny?>,
    resumed: AtomicBoolean,
    value: JsAny?,
    onDiscarded: ((JsAny) -> Unit)?,
) {
    try {
        if (resumed.compareAndSet(false, true) && continuation.isActive) {
            continuation.resume(value) { _, discarded, _ ->
                if (discarded != null && onDiscarded != null) {
                    runCatching { onDiscarded(discarded) }
                }
            }
        } else if (value != null && onDiscarded != null) {
            runCatching { onDiscarded(value) }
        }
    } catch (t: Throwable) {
        failContinuationOnce(continuation, resumed, t)
    }
}

private fun failContinuationOnce(
    continuation: kotlinx.coroutines.CancellableContinuation<JsAny?>,
    resumed: AtomicBoolean,
    error: Throwable,
) {
    if (resumed.compareAndSet(false, true) && continuation.isActive) {
        continuation.resumeWithException(error)
    }
}

@Suppress("TooGenericExceptionCaught")
private fun buildJsPromiseException(error: JsAny?): JsPromiseException =
    try {
        JsPromiseException(jsErrorMessage(error), jsIsAbortError(error))
    } catch (t: Throwable) {
        JsPromiseException(t.message ?: "Unknown JS error", isAbortError = false)
    }

// --- TypedArray / ArrayBuffer / Blob interop ---

internal fun jsNewUint8Array(length: Int): JsAny = js("new Uint8Array(length)")

internal fun jsUint8ArrayLength(arr: JsAny): Int = js("arr.length | 0")

internal fun jsUint8ArrayGet(arr: JsAny, index: Int): Int = js("arr[index] | 0")

internal fun jsUint8ArraySet(arr: JsAny, index: Int, value: Int): Unit =
    js("{ arr[index] = value; }")

internal fun jsArrayBufferToUint8Array(buffer: JsAny): JsAny = js("new Uint8Array(buffer)")

internal fun jsNewUint8ClampedArray(length: Int): JsAny = js("new Uint8ClampedArray(length)")

internal fun jsUint8ClampedArraySet(arr: JsAny, index: Int, value: Int): Unit =
    js("{ arr[index] = value; }")

internal fun ByteArray.toJsUint8Array(): JsAny {
    val result = jsNewUint8Array(size)
    for (i in indices) {
        jsUint8ArraySet(result, i, this[i].toInt() and BYTE_MASK)
    }
    return result
}

internal fun jsUint8ArrayToByteArray(uint8Array: JsAny): ByteArray {
    val length = jsUint8ArrayLength(uint8Array)
    return ByteArray(length) { index -> jsUint8ArrayGet(uint8Array, index).toByte() }
}

internal fun jsArrayBufferToByteArray(arrayBuffer: JsAny): ByteArray =
    jsUint8ArrayToByteArray(jsArrayBufferToUint8Array(arrayBuffer))

internal fun jsHasBlob(): Boolean =
    js("typeof globalThis !== 'undefined' && typeof globalThis.Blob === 'function'")

internal fun jsCreateBlob(bytes: JsAny, mimeType: String): JsAny =
    js(
        "mimeType ? new globalThis.Blob([bytes], { type: mimeType }) : " +
            "new globalThis.Blob([bytes])"
    )

// --- Fetch / Headers / AbortController / Response interop ---

internal fun jsHasFetch(): Boolean =
    js("typeof globalThis !== 'undefined' && typeof globalThis.fetch === 'function'")

internal fun jsHasAbortController(): Boolean =
    js("typeof globalThis !== 'undefined' && typeof globalThis.AbortController === 'function'")

internal fun jsCreateAbortController(): JsAny = js("new globalThis.AbortController()")

internal fun jsAbortControllerSignal(controller: JsAny): JsAny = js("controller.signal")

internal fun jsAbortControllerAbort(controller: JsAny): Unit = js("{ controller.abort(); }")

internal fun jsCreatePlainObject(): JsAny = js("({})")

internal fun jsSetStringProperty(obj: JsAny, key: String, value: String): Unit =
    js("{ obj[key] = value; }")

internal fun jsFetch(url: String, headers: JsAny, signal: JsAny?): JsAny =
    js(
        "signal != null ? globalThis.fetch(url, { headers: headers, signal: signal }) : " +
            "globalThis.fetch(url, { headers: headers })"
    )

internal fun jsResponseOk(response: JsAny): Boolean = js("Boolean(response.ok)")

internal fun jsResponseStatus(response: JsAny): Int = js("Number(response.status) | 0")

internal fun jsResponseStatusText(response: JsAny): String =
    js("response.statusText ? String(response.statusText) : ''")

internal fun jsResponseArrayBuffer(response: JsAny): JsAny = js("response.arrayBuffer()")

internal fun jsHasResponseConstructor(): Boolean =
    js("typeof globalThis !== 'undefined' && typeof globalThis.Response === 'function'")

internal fun jsCreateBinaryResponse(bytes: JsAny): JsAny =
    js(
        "new globalThis.Response(bytes, " +
            "{ status: 200, headers: { 'Content-Type': 'application/octet-stream' } })"
    )

// --- createImageBitmap / ImageBitmap / ImageData interop ---

internal fun jsHasCreateImageBitmap(): Boolean =
    js("typeof globalThis !== 'undefined' && typeof globalThis.createImageBitmap === 'function'")

internal fun jsCreateImageBitmap(source: JsAny): JsAny = js("globalThis.createImageBitmap(source)")

internal fun jsCreateImageBitmapResized(source: JsAny, resizeWidth: Int, resizeHeight: Int): JsAny =
    js(
        "globalThis.createImageBitmap(source, " +
            "{ resizeWidth: resizeWidth, resizeHeight: resizeHeight })"
    )

internal fun jsImageBitmapWidth(bitmap: JsAny): Int = js("Number(bitmap.width) | 0")

internal fun jsImageBitmapHeight(bitmap: JsAny): Int = js("Number(bitmap.height) | 0")

internal fun jsImageBitmapClose(bitmap: JsAny): Unit =
    js("{ if (typeof bitmap.close === 'function') { bitmap.close(); } }")

internal fun jsHasImageData(): Boolean =
    js("typeof globalThis !== 'undefined' && typeof globalThis.ImageData === 'function'")

internal fun jsCreateImageData(data: JsAny, width: Int, height: Int): JsAny =
    js("new globalThis.ImageData(data, width, height)")

// --- CacheStorage / Cache interop ---

internal fun jsHasCacheStorage(): Boolean =
    js(
        """{
            try {
                return typeof globalThis !== 'undefined' &&
                    typeof globalThis.caches !== 'undefined' &&
                    globalThis.caches !== null &&
                    typeof globalThis.caches.open === 'function';
            } catch (_e) {
                return false;
            }
        }"""
    )

internal fun jsCachesOpen(cacheName: String): JsAny = js("globalThis.caches.open(cacheName)")

internal fun jsCachesDelete(cacheName: String): JsAny = js("globalThis.caches.delete(cacheName)")

internal fun jsCacheMatch(cache: JsAny, url: String): JsAny = js("cache.match(url)")

internal fun jsCachePut(cache: JsAny, url: String, response: JsAny): JsAny =
    js("cache.put(url, response)")

internal fun jsCacheDelete(cache: JsAny, url: String): JsAny = js("cache.delete(url)")
