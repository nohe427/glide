@file:OptIn(ExperimentalWasmJsInterop::class)
@file:Suppress("TooManyFunctions")

package com.bumptech.glide.compose.resources

import com.bumptech.glide.core.concurrent.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.wasm.unsafe.Pointer
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.wasmMemory
import kotlin.wasm.unsafe.withScopedMemoryAllocator
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine

private const val BYTE_MASK = 0xFF
private const val WASM_STAGING_BUFFER_BYTES = 65_536
private const val LONG_BYTE_COUNT = 8
private const val LONG_ALIGN_MASK = LONG_BYTE_COUNT - 1
private const val BYTE_OFFSET_1 = 1
private const val BYTE_OFFSET_2 = 2
private const val BYTE_OFFSET_3 = 3
private const val BYTE_OFFSET_4 = 4
private const val BYTE_OFFSET_5 = 5
private const val BYTE_OFFSET_6 = 6
private const val BYTE_OFFSET_7 = 7
private const val BYTE_SHIFT_1 = 8
private const val BYTE_SHIFT_2 = 16
private const val BYTE_SHIFT_3 = 24
private const val BYTE_SHIFT_4 = 32
private const val BYTE_SHIFT_5 = 40
private const val BYTE_SHIFT_6 = 48
private const val BYTE_SHIFT_7 = 56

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

@Suppress("TooGenericExceptionCaught")
internal suspend fun awaitJsPromise(promise: JsAny, onCancel: (() -> Unit)? = null): JsAny? =
    suspendCancellableCoroutine { continuation ->
        val resumed = AtomicBoolean(false)
        if (onCancel != null) {
            continuation.invokeOnCancellation { onCancel() }
        }
        try {
            jsPromiseThen(
                promise = promise,
                onFulfilled = { value -> handleJsPromiseFulfilled(continuation, resumed, value) },
                onRejected = { error ->
                    failContinuationOnce(continuation, resumed, buildJsRejectionException(error))
                },
            )
        } catch (t: Throwable) {
            failContinuationOnce(continuation, resumed, toPromiseFailure(t))
        }
    }

@Suppress("TooGenericExceptionCaught")
private fun handleJsPromiseFulfilled(
    continuation: CancellableContinuation<JsAny?>,
    resumed: AtomicBoolean,
    value: JsAny?,
) {
    try {
        if (resumed.compareAndSet(false, true) && continuation.isActive) {
            continuation.resume(value)
        }
    } catch (t: Throwable) {
        failContinuationOnce(continuation, resumed, toPromiseFailure(t))
    }
}

private fun failContinuationOnce(
    continuation: CancellableContinuation<JsAny?>,
    resumed: AtomicBoolean,
    error: Throwable,
) {
    if (resumed.compareAndSet(false, true) && continuation.isActive) {
        continuation.resumeWithException(error)
    }
}

@Suppress("TooGenericExceptionCaught")
private fun buildJsRejectionException(error: JsAny?): IllegalStateException =
    try {
        IllegalStateException(jsErrorMessage(error))
    } catch (t: Throwable) {
        IllegalStateException(t.message?.takeIf { it.isNotEmpty() } ?: "Unknown JS error", t)
    }

private fun toPromiseFailure(t: Throwable): Throwable =
    if (t is Exception || t is Error) {
        t
    } else {
        IllegalStateException(t.message?.takeIf { it.isNotEmpty() } ?: "Unknown JS error", t)
    }

internal var wasmResourceLinearMemoryProvider: () -> JsAny? = ::defaultWasmMemory

@OptIn(UnsafeWasmMemoryApi::class)
@Suppress("TooGenericExceptionCaught")
private fun defaultWasmMemory(): JsAny? =
    try {
        wasmMemory
    } catch (_: Throwable) {
        null
    }

@Suppress("TooGenericExceptionCaught")
private fun resolveWasmMemory(): JsAny? =
    try {
        wasmResourceLinearMemoryProvider()
    } catch (_: Throwable) {
        null
    }

internal fun jsArrayBufferToByteArray(arrayBuffer: JsAny): ByteArray {
    val array = jsArrayBufferToUint8Array(arrayBuffer)
    val length = jsUint8ArrayLength(array)
    if (length <= 0) {
        return ByteArray(0)
    }
    val out = ByteArray(length)
    val memory = resolveWasmMemory()
    val copiedOffset =
        if (memory != null) {
            copyUint8ArrayViaLinearMemory(array, out, length, memory)
        } else {
            0
        }
    for (index in copiedOffset until length) {
        out[index] = (jsUint8ArrayGet(array, index) and BYTE_MASK).toByte()
    }
    return out
}

@OptIn(UnsafeWasmMemoryApi::class)
@Suppress("TooGenericExceptionCaught")
private fun copyUint8ArrayViaLinearMemory(
    src: JsAny,
    dst: ByteArray,
    totalBytes: Int,
    memory: JsAny,
): Int {
    var offset = 0
    val chunkSize = minOf(totalBytes, WASM_STAGING_BUFFER_BYTES)
    try {
        withScopedMemoryAllocator { allocator ->
            val stagingPtr = allocator.allocate(chunkSize)
            val stagingAddress = stagingPtr.address.toInt()
            while (offset < totalBytes) {
                val chunkLen = minOf(chunkSize, totalBytes - offset)
                val copied =
                    jsCopyUint8ArrayChunkToWasmMemory(
                        arr = src,
                        srcOffset = offset,
                        length = chunkLen,
                        dstPtr = stagingAddress,
                        memory = memory,
                    )
                if (!copied) {
                    break
                }
                readLinearMemoryToByteArray(
                    src = stagingPtr,
                    dst = dst,
                    dstOffset = offset,
                    length = chunkLen,
                )
                offset += chunkLen
            }
        }
    } catch (_: Throwable) {
        // Fall back to per-byte interop for any remaining suffix if linear memory fails.
    }
    return offset
}

@OptIn(UnsafeWasmMemoryApi::class)
private fun readLinearMemoryToByteArray(src: Pointer, dst: ByteArray, dstOffset: Int, length: Int) {
    var i = 0
    val longLimit = length - (length and LONG_ALIGN_MASK)
    while (i < longLimit) {
        val word = (src + i).loadLong()
        val outIdx = dstOffset + i
        dst[outIdx] = word.toByte()
        dst[outIdx + BYTE_OFFSET_1] = (word ushr BYTE_SHIFT_1).toByte()
        dst[outIdx + BYTE_OFFSET_2] = (word ushr BYTE_SHIFT_2).toByte()
        dst[outIdx + BYTE_OFFSET_3] = (word ushr BYTE_SHIFT_3).toByte()
        dst[outIdx + BYTE_OFFSET_4] = (word ushr BYTE_SHIFT_4).toByte()
        dst[outIdx + BYTE_OFFSET_5] = (word ushr BYTE_SHIFT_5).toByte()
        dst[outIdx + BYTE_OFFSET_6] = (word ushr BYTE_SHIFT_6).toByte()
        dst[outIdx + BYTE_OFFSET_7] = (word ushr BYTE_SHIFT_7).toByte()
        i += LONG_BYTE_COUNT
    }
    while (i < length) {
        dst[dstOffset + i] = (src + i).loadByte()
        i++
    }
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
    onRejected: (JsAny?) -> Unit,
): Unit = js("promise.then(onFulfilled, onRejected)")

private fun jsErrorMessage(error: JsAny?): String =
    js(
        "error == null ? 'Unknown JS error' : " +
            "(typeof error === 'string' ? error : " +
            "(error.message ? String(error.message) : String(error)))"
    )

private fun jsArrayBufferToUint8Array(buffer: JsAny): JsAny = js("new Uint8Array(buffer)")

private fun jsUint8ArrayLength(arr: JsAny): Int = js("arr.length | 0")

private fun jsUint8ArrayGet(arr: JsAny, index: Int): Int = js("arr[index] | 0")

private fun jsCopyUint8ArrayChunkToWasmMemory(
    arr: JsAny,
    srcOffset: Int,
    length: Int,
    dstPtr: Int,
    memory: JsAny,
): Boolean =
    js(
        """{
            let buf = null;
            try {
                buf = memory != null ? memory.buffer : null;
            } catch (_e) {
                return false;
            }
            if (buf == null) {
                return false;
            }
            let dst = null;
            try {
                dst = new Uint8Array(buf, dstPtr >>> 0, length);
            } catch (_e) {
                return false;
            }
            const sub = arr.subarray;
            if (typeof sub === 'function') {
                try {
                    dst.set(sub.call(arr, srcOffset, srcOffset + length));
                    return true;
                } catch (_e) {}
            }
            for (let i = 0; i < length; i++) {
                dst[i] = arr[srcOffset + i];
            }
            return true;
        }"""
    )
