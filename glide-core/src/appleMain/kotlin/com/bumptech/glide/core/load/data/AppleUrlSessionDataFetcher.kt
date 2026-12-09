@file:OptIn(ExperimentalForeignApi::class)

package com.bumptech.glide.core.load.data

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreHttpException
import com.bumptech.glide.core.load.model.CoreGlideUrl
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.reflect.KClass
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.suspendCancellableCoroutine
import okio.Buffer
import okio.BufferedSource
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLSessionTaskDelegateProtocol
import platform.Foundation.NSURLSessionTaskPriorityDefault
import platform.Foundation.NSURLSessionTaskPriorityHigh
import platform.Foundation.NSURLSessionTaskPriorityLow
import platform.Foundation.allHTTPHeaderFields
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.setHTTPShouldHandleCookies
import platform.Foundation.setValue
import platform.darwin.NSObject
import platform.posix.memcpy

/**
 * Apple [CoreDataFetcher] backed by [NSURLSession], returning a [BufferedSource] for a
 * [CoreGlideUrl].
 *
 * Enforces Glide's HTTP redirect and cancellation contract:
 * - Manual redirect validation via [NSURLSessionTaskDelegateProtocol]
 *   (`URLSession:task:willPerformHTTPRedirection:newRequest:completionHandler:`) delegating to
 *   [HttpRedirectPolicy]: max 5 redirects, redirect loop detection, and case-insensitive stripping
 *   of `Authorization`, `Proxy-Authorization`, `Cookie`, and `Cookie2` on cross-origin redirects.
 * - Coroutine-cancellable [fetchBytes] via `suspendCancellableCoroutine` invoking
 *   `dataTask.cancel()` in `invokeOnCancellation` and ignoring `NSURLErrorCancelled` after
 *   cancellation.
 * - Zero `NSURLSession` delegate retain cycles: calls `finishTasksAndInvalidate()` after launching
 *   the data task and `invalidateAndCancel()` on [cancel] / [cleanup].
 */
@Suppress("TooManyFunctions")
public class AppleUrlSessionDataFetcher(
    private val glideUrl: CoreGlideUrl,
    private val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
    private val stripSensitiveHeadersOnCrossOriginRedirects: Boolean = true,
) : CoreDataFetcher<BufferedSource> {
    private val stateLock = ReentrantLock()
    private val cancelled = AtomicBoolean(false)
    private var activeSession: NSURLSession? = null
    private var activeTask: NSURLSessionDataTask? = null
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
        startDataTask(
            priority = priority,
            onSuccess = { bytes ->
                if (cancelled.value) {
                    return@startDataTask
                }
                val buffer = Buffer().write(bytes)
                stateLock.withLock { activeSource = buffer }
                callback.onDataReady(buffer)
            },
            onFailure = { error ->
                if (!cancelled.value) {
                    callback.onLoadFailed(error)
                }
            },
            onCancelled = {
                // Request was cancelled; drop late completion callbacks cleanly.
            },
        )
    }

    /**
     * Suspends until the HTTP response body for [glideUrl] has been downloaded as a [ByteArray].
     *
     * Cancelling the calling coroutine immediately cancels the underlying [NSURLSessionDataTask]
     * and invalidates the ephemeral [NSURLSession].
     */
    @Throws(CoreHttpException::class, CancellationException::class)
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
            startDataTask(
                priority = priority,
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

    override fun cleanup() {
        var sourceToClose: BufferedSource? = null
        var sessionToFinish: NSURLSession? = null
        stateLock.withLock {
            sourceToClose = activeSource
            activeSource = null
            sessionToFinish = activeSession
            activeSession = null
            activeTask = null
        }
        try {
            sourceToClose?.close()
        } catch (_: Exception) {
            // Best-effort close.
        }
        sessionToFinish?.finishTasksAndInvalidate()
    }

    override fun cancel() {
        cancelled.value = true
        var taskToCancel: NSURLSessionDataTask? = null
        var sessionToInvalidate: NSURLSession? = null
        var sourceToClose: BufferedSource? = null
        stateLock.withLock {
            taskToCancel = activeTask
            sessionToInvalidate = activeSession
            sourceToClose = activeSource
            activeTask = null
            activeSession = null
            activeSource = null
        }
        taskToCancel?.cancel()
        sessionToInvalidate?.invalidateAndCancel()
        try {
            sourceToClose?.close()
        } catch (_: Exception) {
            // Best-effort close.
        }
    }

    @Suppress("ReturnCount")
    private fun startDataTask(
        priority: CorePriority,
        onSuccess: (ByteArray) -> Unit,
        onFailure: (CoreHttpException) -> Unit,
        onCancelled: () -> Unit,
    ) {
        val urlString = glideUrl.toStringUrl()
        val initialUrlError = HttpRedirectPolicy.validateHttpUrlError(urlString, "Malformed url")
        if (initialUrlError != null) {
            onFailure(CoreHttpException(initialUrlError, INVALID_STATUS_CODE))
            return
        }
        val nsUrl =
            NSURL.URLWithString(urlString)
                ?: run {
                    onFailure(CoreHttpException("Malformed url: $urlString", INVALID_STATUS_CODE))
                    return
                }
        val nsUrlError = validateAppleNsUrl(nsUrl, urlString, "Malformed url")
        if (nsUrlError != null) {
            onFailure(CoreHttpException(nsUrlError, INVALID_STATUS_CODE))
            return
        }

        val initialHeaders = glideUrl.getHeaders()
        val request = buildInitialRequest(nsUrl, initialHeaders, timeoutMs)
        val redirectDelegate =
            RedirectSessionDelegate(
                initialUrl = urlString,
                initialHeaders = initialHeaders,
                stripSensitiveHeadersOnCrossOrigin = stripSensitiveHeadersOnCrossOriginRedirects,
            )

        val config = buildSessionConfiguration(timeoutMs)
        val session =
            NSURLSession.sessionWithConfiguration(
                configuration = config,
                delegate = redirectDelegate,
                delegateQueue = null,
            )

        val dataTask =
            session.dataTaskWithRequest(request) {
                data: NSData?,
                response: NSURLResponse?,
                error: NSError? ->
                clearActiveSession(session)
                handleTaskCompletion(
                    data = data,
                    response = response,
                    error = error,
                    redirectError = redirectDelegate.consumeRedirectError(),
                    onSuccess = onSuccess,
                    onFailure = onFailure,
                    onCancelled = onCancelled,
                )
            }
        dataTask.priority = mapTaskPriority(priority)

        if (!registerActiveTask(session, dataTask)) {
            dataTask.cancel()
            session.invalidateAndCancel()
            onCancelled()
            return
        }

        dataTask.resume()
        // Break the NSURLSession -> delegate retain cycle automatically once this task finishes.
        session.finishTasksAndInvalidate()
    }

    private fun registerActiveTask(session: NSURLSession, dataTask: NSURLSessionDataTask): Boolean =
        stateLock.withLock {
            if (cancelled.value) {
                false
            } else {
                activeSession = session
                activeTask = dataTask
                true
            }
        }

    private fun clearActiveSession(session: NSURLSession) {
        stateLock.withLock {
            if (activeSession === session) {
                activeSession = null
                activeTask = null
            }
        }
    }

    @Suppress("LongParameterList", "ReturnCount")
    private fun handleTaskCompletion(
        data: NSData?,
        response: NSURLResponse?,
        error: NSError?,
        redirectError: CoreHttpException?,
        onSuccess: (ByteArray) -> Unit,
        onFailure: (CoreHttpException) -> Unit,
        onCancelled: () -> Unit,
    ) {
        if (redirectError != null) {
            onFailure(redirectError)
            return
        }
        if (cancelled.value) {
            onCancelled()
            return
        }
        if (error != null) {
            onFailure(CoreHttpException(error.localizedDescription, INVALID_STATUS_CODE))
            return
        }

        val httpResponse = response as? NSHTTPURLResponse
        if (httpResponse == null) {
            onFailure(CoreHttpException("Non-HTTP response received", INVALID_STATUS_CODE))
            return
        }
        val statusCode = httpResponse.statusCode.toInt()
        if (isHttpOk(statusCode)) {
            onSuccess(data?.toByteArray() ?: ByteArray(0))
        } else {
            onFailure(CoreHttpException("Http request failed", statusCode))
        }
    }

    internal class RedirectSessionDelegate(
        initialUrl: String,
        initialHeaders: Map<String, String>,
        private val stripSensitiveHeadersOnCrossOrigin: Boolean,
    ) : NSObject(), NSURLSessionTaskDelegateProtocol {
        private val lock = ReentrantLock()
        private var currentUrl: String = initialUrl
        private var currentHeaders: Map<String, String> = initialHeaders
        private var redirectCount: Int = 0
        private val visitedUrls = HashSet<String>().apply { add(initialUrl) }
        private var redirectError: CoreHttpException? = null

        override fun URLSession(
            session: NSURLSession,
            task: NSURLSessionTask,
            willPerformHTTPRedirection: NSHTTPURLResponse,
            newRequest: NSURLRequest,
            completionHandler: (NSURLRequest?) -> Unit,
        ) {
            completionHandler(evaluateRedirectRequest(newRequest))
        }

        internal fun evaluateRedirectRequest(newRequest: NSURLRequest): NSURLRequest? {
            val nsUrl = newRequest.URL
            val redirectUrl = nsUrl?.absoluteString.orEmpty()
            val decision =
                lock.withLock {
                    val targetError = validateRedirectTarget(nsUrl, redirectUrl)
                    if (targetError != null) {
                        redirectError = CoreHttpException(targetError, INVALID_STATUS_CODE)
                        return@withLock null
                    }
                    val result =
                        HttpRedirectPolicy.evaluateRedirect(
                            currentUrl = currentUrl,
                            redirectUrl = redirectUrl,
                            redirectCount = redirectCount,
                            visitedUrls = visitedUrls,
                            headers = currentHeaders,
                            stripSensitiveHeadersOnCrossOrigin = stripSensitiveHeadersOnCrossOrigin,
                        )
                    when (result) {
                        is HttpRedirectPolicy.RedirectDecision.Abort -> {
                            redirectError = CoreHttpException(result.reason, INVALID_STATUS_CODE)
                            null
                        }
                        is HttpRedirectPolicy.RedirectDecision.Follow -> {
                            val sameOrigin =
                                HttpRedirectPolicy.isSameOrigin(currentUrl, redirectUrl)
                            redirectCount += 1
                            currentUrl = redirectUrl
                            visitedUrls.add(redirectUrl)
                            currentHeaders = result.headers
                            RedirectStep(headers = result.headers, sameOrigin = sameOrigin)
                        }
                    }
                } ?: return null

            return buildSanitizedRedirectRequest(
                newRequest = newRequest,
                sanitizedHeaders = decision.headers,
                stripSensitiveFromNewRequest =
                    stripSensitiveHeadersOnCrossOrigin && !decision.sameOrigin,
            )
        }

        @Suppress("ReturnCount")
        private fun validateRedirectTarget(nsUrl: NSURL?, redirectUrl: String): String? {
            if (nsUrl == null || redirectUrl.isBlank()) {
                return "Received empty or null redirect url"
            }
            return validateAppleNsUrl(nsUrl, redirectUrl, "Bad redirect url")
                ?: HttpRedirectPolicy.validateHttpUrlError(redirectUrl, "Bad redirect url")
        }

        internal fun consumeRedirectError(): CoreHttpException? =
            lock.withLock {
                val error = redirectError
                redirectError = null
                error
            }

        private class RedirectStep(val headers: Map<String, String>, val sameOrigin: Boolean)
    }

    public companion object {
        private const val MILLIS_PER_SECOND = 1000.0
        private const val HTTP_OK_CLASS = 2
        private const val HTTP_STATUS_CLASS_DIVISOR = 100
        private const val PRIORITY_HIGH = 0.75f
        private val SENSITIVE_HEADERS: List<String> =
            listOf("Authorization", "Proxy-Authorization", "Cookie", "Cookie2")

        /** Default request and resource timeout in milliseconds, matching `HttpGlideUrlLoader`. */
        public const val DEFAULT_TIMEOUT_MS: Int = 2500

        /** Maximum number of HTTP redirects followed before aborting. */
        public const val MAX_REDIRECTS: Int = HttpRedirectPolicy.MAX_REDIRECTS

        /** Status code used when no HTTP status code could be obtained. */
        public const val INVALID_STATUS_CODE: Int = CoreHttpException.UNKNOWN

        @Suppress("ReturnCount")
        internal fun validateAppleNsUrl(
            nsUrl: NSURL,
            urlString: String,
            errorPrefix: String,
        ): String? {
            val scheme = nsUrl.scheme
            if (scheme != null && !HttpRedirectPolicy.isSupportedHttpScheme(scheme)) {
                return "Unsupported url scheme: $scheme"
            }
            if (scheme == null || nsUrl.host.isNullOrEmpty()) {
                return "$errorPrefix: $urlString"
            }
            return null
        }

        private fun isHttpOk(statusCode: Int): Boolean =
            statusCode / HTTP_STATUS_CLASS_DIVISOR == HTTP_OK_CLASS

        private fun mapTaskPriority(priority: CorePriority): Float =
            when (priority) {
                CorePriority.IMMEDIATE -> NSURLSessionTaskPriorityHigh
                CorePriority.HIGH -> PRIORITY_HIGH
                CorePriority.NORMAL -> NSURLSessionTaskPriorityDefault
                CorePriority.LOW -> NSURLSessionTaskPriorityLow
            }

        private fun buildInitialRequest(
            nsUrl: NSURL,
            headers: Map<String, String>,
            timeoutMs: Int,
        ): NSMutableURLRequest {
            val timeoutSeconds = timeoutMs.coerceAtLeast(1).toDouble() / MILLIS_PER_SECOND
            val request =
                NSMutableURLRequest.requestWithURL(
                    URL = nsUrl,
                    cachePolicy = NSURLRequestReloadIgnoringLocalCacheData,
                    timeoutInterval = timeoutSeconds,
                )
            request.setHTTPShouldHandleCookies(false)
            for ((key, value) in headers) {
                request.setValue(value, forHTTPHeaderField = key)
            }
            return request
        }

        private fun buildSessionConfiguration(timeoutMs: Int): NSURLSessionConfiguration {
            val config = NSURLSessionConfiguration.ephemeralSessionConfiguration()
            val timeoutSeconds = timeoutMs.coerceAtLeast(1).toDouble() / MILLIS_PER_SECOND
            config.timeoutIntervalForRequest = timeoutSeconds
            config.timeoutIntervalForResource = timeoutSeconds
            config.HTTPShouldSetCookies = false
            config.HTTPCookieStorage = null
            return config
        }

        internal fun buildSanitizedRedirectRequest(
            newRequest: NSURLRequest,
            sanitizedHeaders: Map<String, String>,
            stripSensitiveFromNewRequest: Boolean,
        ): NSMutableURLRequest {
            val mutable =
                (newRequest.mutableCopy() as? NSMutableURLRequest)
                    ?: NSMutableURLRequest.requestWithURL(checkNotNull(newRequest.URL))
            val existingKeys = ArrayList<String>()
            val merged =
                mergeRedirectHeaders(
                    existingFields = newRequest.allHTTPHeaderFields,
                    sanitizedHeaders = sanitizedHeaders,
                    stripSensitiveFromNewRequest = stripSensitiveFromNewRequest,
                    existingKeysOut = existingKeys,
                )
            // Clear and repopulate fields individually via setValue(_:forHTTPHeaderField:) rather
            // than setAllHTTPHeaderFields(kotlinMap) so Darwin CFNetwork deterministically removes
            // pre-populated sensitive headers and applies all string headers without NSDictionary
            // bridging quirks.
            for (key in existingKeys) {
                mutable.setValue(null, forHTTPHeaderField = key)
            }
            if (stripSensitiveFromNewRequest) {
                for (header in SENSITIVE_HEADERS) {
                    mutable.setValue(null, forHTTPHeaderField = header)
                }
            }
            for ((key, value) in merged) {
                mutable.setValue(value, forHTTPHeaderField = key)
            }
            mutable.setHTTPShouldHandleCookies(false)
            return mutable
        }

        private fun mergeRedirectHeaders(
            existingFields: Map<Any?, *>?,
            sanitizedHeaders: Map<String, String>,
            stripSensitiveFromNewRequest: Boolean,
            existingKeysOut: MutableList<String>,
        ): Map<String, String> {
            val merged = LinkedHashMap<String, String>()
            val keyByLowercase = HashMap<String, String>()
            existingFields?.forEach { (rawKey, rawValue) ->
                val key = rawKey as? String
                if (key != null) {
                    existingKeysOut.add(key)
                    val value = rawValue as? String
                    val keepHeader =
                        value != null &&
                            (!stripSensitiveFromNewRequest ||
                                !HttpRedirectPolicy.isSensitiveHeader(key))
                    if (keepHeader) {
                        putCaseInsensitiveHeader(merged, keyByLowercase, key, value)
                    }
                }
            }
            sanitizedHeaders.forEach { (key, value) ->
                putCaseInsensitiveHeader(merged, keyByLowercase, key, value)
            }
            return merged
        }

        private fun putCaseInsensitiveHeader(
            merged: MutableMap<String, String>,
            keyByLowercase: MutableMap<String, String>,
            key: String,
            value: String,
        ) {
            val lower = key.lowercase()
            keyByLowercase[lower]?.let { merged.remove(it) }
            keyByLowercase[lower] = key
            merged[key] = value
        }

        internal fun NSData.toByteArray(): ByteArray {
            val byteLength = length.toInt()
            val sourceBytes = if (byteLength > 0) bytes else null
            return if (sourceBytes == null) {
                ByteArray(0)
            } else {
                ByteArray(byteLength).also { result ->
                    result.usePinned { pinned -> memcpy(pinned.addressOf(0), sourceBytes, length) }
                }
            }
        }
    }
}
