@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.compose.resources

import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine

private const val BYTE_MASK = 0xFF

internal suspend fun fetchWasmResourceUriBytes(uri: String): ByteArray {
    val controller = jsCreateAbortControllerOrNull()
    try {
        val response =
            awaitJsPromise(
                promise = jsStartFetch(uri, controller),
                onCancel = { jsAbortController(controller) },
            )
        checkNotNull(response) { "Empty fetch response for URI: $uri" }
        currentCoroutineContext().ensureActive()
        val buffer =
            checkNotNull(
                awaitJsPromise(
                    promise = jsReadOkResponseArrayBuffer(response, uri),
                    onCancel = { jsAbortController(controller) },
                )
            ) {
                "Empty ArrayBuffer while reading URI: $uri"
            }
        return jsArrayBufferToByteArray(buffer)
    } catch (e: CancellationException) {
        jsAbortController(controller)
        throw e
    }
}

private suspend fun awaitJsPromise(promise: JsAny, onCancel: (() -> Unit)? = null): JsAny? =
    suspendCancellableCoroutine { continuation ->
        if (onCancel != null) {
            continuation.invokeOnCancellation { onCancel() }
        }
        jsPromiseThen(
            promise = promise,
            onFulfilled = { value ->
                if (continuation.isActive) {
                    continuation.resume(value)
                }
            },
            onRejected = { message ->
                if (continuation.isActive) {
                    continuation.resumeWithException(IllegalStateException(message))
                }
            },
        )
    }

private fun jsArrayBufferToByteArray(arrayBuffer: JsAny): ByteArray {
    val array = jsArrayBufferToUint8Array(arrayBuffer)
    val length = jsUint8ArrayLength(array)
    return ByteArray(length) { index -> (jsUint8ArrayGet(array, index) and BYTE_MASK).toByte() }
}

private fun jsCreateAbortControllerOrNull(): JsAny? =
    js(
        "typeof globalThis !== 'undefined' && typeof globalThis.AbortController === 'function' " +
            "? new globalThis.AbortController() : null"
    )

private fun jsStartFetch(url: String, controller: JsAny?): JsAny =
    js(
        "typeof globalThis !== 'undefined' && typeof globalThis.fetch === 'function' ? " +
            "(controller != null ? globalThis.fetch(url, { signal: controller.signal }) : " +
            "globalThis.fetch(url)) : " +
            "Promise.reject(new Error('globalThis.fetch is unavailable for URI: ' + url))"
    )

private fun jsAbortController(controller: JsAny?): Unit =
    js("{ if (controller != null && typeof controller.abort === 'function') controller.abort(); }")

private fun jsReadOkResponseArrayBuffer(response: JsAny, uri: String): JsAny =
    js(
        "response.ok ? response.arrayBuffer() : " +
            "Promise.reject(new Error('Failed to fetch Compose resource URI (' + " +
            "(Number(response.status) | 0) + '): ' + uri))"
    )

private fun jsPromiseThen(
    promise: JsAny,
    onFulfilled: (JsAny?) -> Unit,
    onRejected: (String) -> Unit,
): Unit =
    js(
        "promise.then(onFulfilled, function(err) { " +
            "onRejected(err == null ? 'Unknown JS error' : " +
            "(typeof err === 'string' ? err : " +
            "(err.message ? String(err.message) : String(err)))); })"
    )

private fun jsArrayBufferToUint8Array(buffer: JsAny): JsAny = js("new Uint8Array(buffer)")

private fun jsUint8ArrayLength(arr: JsAny): Int = js("arr.length | 0")

private fun jsUint8ArrayGet(arr: JsAny, index: Int): Int = js("arr[index] | 0")
