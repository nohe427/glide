@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.core.load.data

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.jsAbortControllerAbort
import com.bumptech.glide.core.jsAbortControllerSignal
import com.bumptech.glide.core.jsArrayBufferToByteArray
import com.bumptech.glide.core.jsCreateAbortController
import com.bumptech.glide.core.jsCreatePlainObject
import com.bumptech.glide.core.jsErrorMessage
import com.bumptech.glide.core.jsFetch
import com.bumptech.glide.core.jsHasAbortController
import com.bumptech.glide.core.jsHasFetch
import com.bumptech.glide.core.jsPromiseThen
import com.bumptech.glide.core.jsResponseArrayBuffer
import com.bumptech.glide.core.jsResponseOk
import com.bumptech.glide.core.jsResponseStatus
import com.bumptech.glide.core.jsResponseStatusText
import com.bumptech.glide.core.jsSetStringProperty
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreHttpException
import com.bumptech.glide.core.load.model.CoreGlideUrl
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.reflect.KClass
import kotlinx.coroutines.suspendCancellableCoroutine
import okio.Buffer
import okio.BufferedSource

/**
 * WebAssembly [CoreDataFetcher] backed by the browser / Node.js global Fetch API (`fetch()`),
 * returning a [BufferedSource] for a [CoreGlideUrl].
 *
 * Enforces browser Fetch safety and structured cancellation:
 * - Strips browser-forbidden Fetch headers (`User-Agent`, `Cookie`, `Origin`, `Proxy-*`, `Sec-*`,
 *   etc.) via [BrowserFetchHeaderFilter] before attaching headers to `fetch()`.
 * - Attaches an `AbortController.signal` to every request and triggers `abortController.abort()` on
 *   either [cancel] or coroutine cancellation in [fetchBytes].
 * - Translates non-OK HTTP responses (`!response.ok`) into [CoreHttpException] carrying the exact
 *   HTTP status code, while letting [CancellationException] propagate cleanly.
 */
public class WasmFetchDataFetcher(private val glideUrl: CoreGlideUrl) :
    CoreDataFetcher<BufferedSource> {
    private val cancelled = AtomicBoolean(false)
    private var activeAbortController: JsAny? = null
    private var activeSource: BufferedSource? = null

    override val dataClass: KClass<BufferedSource> = BufferedSource::class

    override val dataSource: CoreDataSource = CoreDataSource.REMOTE

    override fun loadData(
        priority: CorePriority,
        callback: CoreDataFetcher.DataCallback<in BufferedSource>,
    ) {
        if (cancelled.value) {
            return
        }
        startFetch(
            onSuccess = { bytes ->
                if (cancelled.value) {
                    return@startFetch
                }
                val buffer = Buffer().write(bytes)
                activeSource = buffer
                callback.onDataReady(buffer)
            },
            onFailure = { error ->
                if (!cancelled.value) {
                    callback.onLoadFailed(error)
                }
            },
            onCancelled = {
                // Request was cancelled; drop late callbacks cleanly.
            },
        )
    }

    /**
     * Suspends until the HTTP response body for [glideUrl] has been fetched as a [ByteArray].
     *
     * Cancelling the calling coroutine immediately invokes `abortController.abort()` and propagates
     * `CancellationException` without wrapping it in [CoreHttpException].
     */
    public suspend fun fetchBytes(priority: CorePriority = CorePriority.NORMAL): ByteArray =
        suspendCancellableCoroutine { continuation ->
            val resumed = AtomicBoolean(false)
            continuation.invokeOnCancellation { cancel() }
            if (!continuation.isActive) {
                return@suspendCancellableCoroutine
            }
            if (cancelled.value) {
                if (resumed.compareAndSet(false, true)) {
                    continuation.cancel()
                }
                return@suspendCancellableCoroutine
            }
            startFetch(
                onSuccess = { bytes ->
                    if (resumed.compareAndSet(false, true) && continuation.isActive) {
                        continuation.resume(bytes)
                    }
                },
                onFailure = { error ->
                    if (resumed.compareAndSet(false, true) && continuation.isActive) {
                        continuation.resumeWithException(error)
                    }
                },
                onCancelled = {
                    if (resumed.compareAndSet(false, true) && continuation.isActive) {
                        continuation.cancel()
                    }
                },
            )
        }

    @Suppress("TooGenericExceptionCaught")
    override fun cleanup() {
        activeAbortController = null
        val sourceToClose = activeSource
        activeSource = null
        try {
            sourceToClose?.close()
        } catch (_: Exception) {
            // Best-effort close.
        }
    }

    @Suppress("TooGenericExceptionCaught")
    override fun cancel() {
        cancelled.value = true
        val controller = activeAbortController
        activeAbortController = null
        abortControllerQuietly(controller)
        val sourceToClose = activeSource
        activeSource = null
        try {
            sourceToClose?.close()
        } catch (_: Exception) {
            // Best-effort close.
        }
    }

    @Suppress("ReturnCount", "TooGenericExceptionCaught")
    private fun startFetch(
        onSuccess: (ByteArray) -> Unit,
        onFailure: (CoreHttpException) -> Unit,
        onCancelled: () -> Unit,
    ) {
        val url = resolveValidatedUrl(glideUrl, cancelled, onFailure, onCancelled) ?: return
        if (!jsHasFetch()) {
            onFailure(
                CoreHttpException("Global fetch API is unavailable", CoreHttpException.UNKNOWN)
            )
            return
        }

        try {
            val jsHeaders = buildFilteredJsHeaders()
            val controller = if (jsHasAbortController()) jsCreateAbortController() else null
            val signal: JsAny? = controller?.let { jsAbortControllerSignal(it) }
            activeAbortController = controller

            if (cancelled.value) {
                activeAbortController = null
                abortControllerQuietly(controller)
                onCancelled()
                return
            }

            val fetchPromise = jsFetch(url, jsHeaders, signal)
            jsPromiseThen(
                promise = fetchPromise,
                onFulfilled = { response ->
                    try {
                        handleFetchResponse(controller, response, onSuccess, onFailure, onCancelled)
                    } catch (t: Throwable) {
                        handleSyncFailure(
                            controller,
                            t,
                            "Failed handling fetch response",
                            onFailure,
                            onCancelled,
                        )
                    }
                },
                onRejected = { error ->
                    handlePromiseRejection(controller, error, onFailure, onCancelled)
                },
            )
        } catch (t: Throwable) {
            handleSyncFailure(
                activeAbortController,
                t,
                "Fetch request failed",
                onFailure,
                onCancelled,
            )
        }
    }

    private fun buildFilteredJsHeaders(): JsAny {
        val filteredHeaders = BrowserFetchHeaderFilter.filterHeaders(glideUrl.getHeaders())
        val jsHeaders = jsCreatePlainObject()
        for ((key, value) in filteredHeaders) {
            jsSetStringProperty(jsHeaders, key, value)
        }
        return jsHeaders
    }

    @Suppress("ReturnCount", "TooGenericExceptionCaught")
    private fun handleFetchResponse(
        controller: JsAny?,
        response: JsAny?,
        onSuccess: (ByteArray) -> Unit,
        onFailure: (CoreHttpException) -> Unit,
        onCancelled: () -> Unit,
    ) {
        if (cancelled.value) {
            clearActiveController(controller)
            onCancelled()
            return
        }
        if (response == null) {
            clearActiveController(controller)
            onFailure(CoreHttpException("Null response from fetch", CoreHttpException.UNKNOWN))
            return
        }
        if (!jsResponseOk(response)) {
            clearActiveController(controller)
            val status = jsResponseStatus(response)
            val statusText = jsResponseStatusText(response)
            val message =
                if (statusText.isNotEmpty()) {
                    "Http request failed: $statusText"
                } else {
                    "Http request failed"
                }
            onFailure(CoreHttpException(message, status))
            return
        }
        readResponseBody(controller, response, onSuccess, onFailure, onCancelled)
    }

    @Suppress("TooGenericExceptionCaught")
    private fun readResponseBody(
        controller: JsAny?,
        response: JsAny,
        onSuccess: (ByteArray) -> Unit,
        onFailure: (CoreHttpException) -> Unit,
        onCancelled: () -> Unit,
    ) {
        try {
            val bodyPromise = jsResponseArrayBuffer(response)
            jsPromiseThen(
                promise = bodyPromise,
                onFulfilled = { arrayBuffer ->
                    try {
                        clearActiveController(controller)
                        when {
                            cancelled.value -> onCancelled()
                            arrayBuffer == null -> onSuccess(ByteArray(0))
                            else -> onSuccess(jsArrayBufferToByteArray(arrayBuffer))
                        }
                    } catch (t: Throwable) {
                        handleSyncFailure(
                            controller,
                            t,
                            "Failed reading fetch response body",
                            onFailure,
                            onCancelled,
                        )
                    }
                },
                onRejected = { error ->
                    handlePromiseRejection(controller, error, onFailure, onCancelled)
                },
            )
        } catch (t: Throwable) {
            handleSyncFailure(
                controller,
                t,
                "Failed reading fetch response body",
                onFailure,
                onCancelled,
            )
        }
    }

    private fun handleSyncFailure(
        controller: JsAny?,
        throwable: Throwable,
        fallbackMessage: String,
        onFailure: (CoreHttpException) -> Unit,
        onCancelled: () -> Unit,
    ) {
        clearActiveController(controller)
        if (cancelled.value) {
            onCancelled()
        } else {
            onFailure(toCoreHttpException(throwable, fallbackMessage))
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun handlePromiseRejection(
        controller: JsAny?,
        error: JsAny?,
        onFailure: (CoreHttpException) -> Unit,
        onCancelled: () -> Unit,
    ) {
        clearActiveController(controller)
        if (cancelled.value) {
            onCancelled()
        } else {
            val message =
                try {
                    jsErrorMessage(error)
                } catch (_: Throwable) {
                    "Unknown JS error"
                }
            onFailure(CoreHttpException(message, CoreHttpException.UNKNOWN))
        }
    }

    private fun clearActiveController(controller: JsAny?) {
        if (controller != null && activeAbortController === controller) {
            activeAbortController = null
        }
    }
}

@Suppress("ReturnCount", "TooGenericExceptionCaught")
private fun resolveValidatedUrl(
    glideUrl: CoreGlideUrl,
    cancelled: AtomicBoolean,
    onFailure: (CoreHttpException) -> Unit,
    onCancelled: () -> Unit,
): String? {
    val url =
        try {
            glideUrl.toStringUrl()
        } catch (t: Throwable) {
            if (cancelled.value) {
                onCancelled()
            } else {
                onFailure(toCoreHttpException(t, "Fetch request failed"))
            }
            return null
        }
    val validationError = HttpRedirectPolicy.validateHttpUrlError(url, "Malformed url")
    if (validationError != null) {
        onFailure(CoreHttpException(validationError, CoreHttpException.UNKNOWN))
        return null
    }
    return url
}

private fun toCoreHttpException(throwable: Throwable, fallbackMessage: String): CoreHttpException =
    CoreHttpException(
        message = throwable.message?.takeIf { it.isNotEmpty() } ?: fallbackMessage,
        statusCode = CoreHttpException.UNKNOWN,
        cause = throwable,
    )

@Suppress("TooGenericExceptionCaught")
private fun abortControllerQuietly(controller: JsAny?) {
    if (controller != null) {
        try {
            jsAbortControllerAbort(controller)
        } catch (_: Throwable) {
            // Best-effort abort.
        }
    }
}
