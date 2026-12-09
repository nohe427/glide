@file:OptIn(ExperimentalWasmJsInterop::class)
@file:Suppress("TooManyFunctions")

package com.bumptech.glide.core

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
import kotlinx.coroutines.suspendCancellableCoroutine

private const val BYTE_MASK = 0xFF
private const val BYTE_MASK_LONG = 0xFFL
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

internal var wasmLinearMemoryProvider: () -> JsAny? = ::defaultWasmMemory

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
        wasmLinearMemoryProvider()
    } catch (_: Throwable) {
        null
    }

internal fun ByteArray.toJsUint8Array(): JsAny {
    val result = jsNewUint8Array(size)
    if (isNotEmpty()) {
        val memory = resolveWasmMemory()
        val copiedOffset =
            if (memory != null) {
                copyByteArrayViaLinearMemory(this, result, size, memory)
            } else {
                0
            }
        for (i in copiedOffset until size) {
            jsUint8ArraySet(result, i, this[i].toInt() and BYTE_MASK)
        }
    }
    return result
}

internal fun jsUint8ArrayToByteArray(uint8Array: JsAny): ByteArray {
    val length = jsUint8ArrayLength(uint8Array)
    if (length == 0) {
        return ByteArray(0)
    }
    val out = ByteArray(length)
    val memory = resolveWasmMemory()
    val copiedOffset =
        if (memory != null) {
            copyUint8ArrayViaLinearMemory(uint8Array, out, length, memory)
        } else {
            0
        }
    for (index in copiedOffset until length) {
        out[index] = jsUint8ArrayGet(uint8Array, index).toByte()
    }
    return out
}

internal fun jsArrayBufferToByteArray(arrayBuffer: JsAny): ByteArray =
    jsUint8ArrayToByteArray(jsArrayBufferToUint8Array(arrayBuffer))

@OptIn(UnsafeWasmMemoryApi::class)
@Suppress("TooGenericExceptionCaught")
private inline fun runChunkedLinearMemoryCopy(
    totalBytes: Int,
    copyChunk: (stagingPtr: Pointer, stagingAddress: Int, offset: Int, chunkLen: Int) -> Boolean,
): Int {
    var offset = 0
    val chunkSize = minOf(totalBytes, WASM_STAGING_BUFFER_BYTES)
    try {
        withScopedMemoryAllocator { allocator ->
            val stagingPtr = allocator.allocate(chunkSize)
            val stagingAddress = stagingPtr.address.toInt()
            while (offset < totalBytes) {
                val chunkLen = minOf(chunkSize, totalBytes - offset)
                if (!copyChunk(stagingPtr, stagingAddress, offset, chunkLen)) {
                    break
                }
                offset += chunkLen
            }
        }
    } catch (_: Throwable) {
        // Fall back to per-byte interop for any remaining suffix if linear memory fails.
    }
    return offset
}

@OptIn(UnsafeWasmMemoryApi::class)
private fun copyByteArrayViaLinearMemory(
    src: ByteArray,
    dst: JsAny,
    totalBytes: Int,
    memory: JsAny,
): Int =
    runChunkedLinearMemoryCopy(totalBytes) { stagingPtr, stagingAddress, offset, chunkLen ->
        writeByteArrayToLinearMemory(
            src = src,
            srcOffset = offset,
            dst = stagingPtr,
            length = chunkLen,
        )
        jsCopyWasmMemoryChunkToUint8Array(
            memory = memory,
            srcPtr = stagingAddress,
            dst = dst,
            dstOffset = offset,
            length = chunkLen,
        )
    }

@OptIn(UnsafeWasmMemoryApi::class)
private fun copyUint8ArrayViaLinearMemory(
    src: JsAny,
    dst: ByteArray,
    totalBytes: Int,
    memory: JsAny,
): Int =
    runChunkedLinearMemoryCopy(totalBytes) { stagingPtr, stagingAddress, offset, chunkLen ->
        val copied =
            jsCopyUint8ArrayChunkToWasmMemory(
                arr = src,
                srcOffset = offset,
                length = chunkLen,
                dstPtr = stagingAddress,
                memory = memory,
            )
        if (copied) {
            readLinearMemoryToByteArray(
                src = stagingPtr,
                dst = dst,
                dstOffset = offset,
                length = chunkLen,
            )
        }
        copied
    }

@OptIn(UnsafeWasmMemoryApi::class)
private fun writeByteArrayToLinearMemory(
    src: ByteArray,
    srcOffset: Int,
    dst: Pointer,
    length: Int,
) {
    var i = 0
    val longLimit = length - (length and LONG_ALIGN_MASK)
    while (i < longLimit) {
        val inIdx = srcOffset + i
        val word =
            (src[inIdx].toLong() and BYTE_MASK_LONG) or
                ((src[inIdx + BYTE_OFFSET_1].toLong() and BYTE_MASK_LONG) shl BYTE_SHIFT_1) or
                ((src[inIdx + BYTE_OFFSET_2].toLong() and BYTE_MASK_LONG) shl BYTE_SHIFT_2) or
                ((src[inIdx + BYTE_OFFSET_3].toLong() and BYTE_MASK_LONG) shl BYTE_SHIFT_3) or
                ((src[inIdx + BYTE_OFFSET_4].toLong() and BYTE_MASK_LONG) shl BYTE_SHIFT_4) or
                ((src[inIdx + BYTE_OFFSET_5].toLong() and BYTE_MASK_LONG) shl BYTE_SHIFT_5) or
                ((src[inIdx + BYTE_OFFSET_6].toLong() and BYTE_MASK_LONG) shl BYTE_SHIFT_6) or
                ((src[inIdx + BYTE_OFFSET_7].toLong() and BYTE_MASK_LONG) shl BYTE_SHIFT_7)
        (dst + i).storeLong(word)
        i += LONG_BYTE_COUNT
    }
    while (i < length) {
        (dst + i).storeByte(src[srcOffset + i])
        i++
    }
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

private fun jsCopyWasmMemoryChunkToUint8Array(
    memory: JsAny,
    srcPtr: Int,
    dst: JsAny,
    dstOffset: Int,
    length: Int,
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
            let src = null;
            try {
                src = new Uint8Array(buf, srcPtr >>> 0, length);
            } catch (_e) {
                return false;
            }
            try {
                dst.set(src, dstOffset);
                return true;
            } catch (_e) {
                return false;
            }
        }"""
    )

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
