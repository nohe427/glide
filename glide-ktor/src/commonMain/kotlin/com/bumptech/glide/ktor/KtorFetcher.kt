package com.bumptech.glide.ktor

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreHttpException
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.data.HttpRedirectPolicy
import com.bumptech.glide.core.load.model.CoreGlideUrl
import io.ktor.client.HttpClient
import io.ktor.client.call.HttpClientCall
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.plugins.pluginOrNull
import io.ktor.client.request.HttpRequestPipeline
import io.ktor.client.request.HttpSendPipeline
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.readRawBytes
import io.ktor.http.Headers
import io.ktor.http.HeadersBuilder
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.util.AttributeKey
import io.ktor.util.date.GMTDate
import io.ktor.util.pipeline.PipelinePhase
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.reflect.KClass
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okio.Buffer
import okio.BufferedSource

/**
 * Multiplatform [CoreDataFetcher] backed by Ktor [HttpClient], returning an [okio.BufferedSource]
 * for a [CoreGlideUrl].
 *
 * Enforces strict security and redirect parity with Android Glide's `HttpUrlFetcher`:
 * - On non-JS engines (and `MockEngine`), always executes with manual per-hop redirect enforcement
 *   even when Ktor's [HttpRedirect] plugin is installed, using per-request pipeline attributes on
 *   [httpClient] rather than duplicating `httpClient.config` or closing any caller-owned
 *   client/plugin resources. Caller's direct `httpClient.get()` calls continue following redirects
 *   normally. Always sets `expectSuccess = false` per request so 3xx redirects and 4xx/5xx
 *   responses produce exact [CoreHttpException] status codes instead of throwing Ktor response
 *   validation exceptions.
 * - Enforces [KtorFetcherConfig.maxRedirects] (default `5`), rejecting the `(maxRedirects + 1)`-th
 *   redirect hop with [CoreHttpException].
 * - Detects immediate self-loops and multi-hop redirect cycles and rejects empty/blank, malformed,
 *   or non-`http`/`https` `Location` headers with [CoreHttpException].
 * - On every 3xx hop (`301`, `302`, `303`, `307`, `308`, etc.), compares `(scheme, host,
 *   effectivePort)` via [HttpRedirectPolicy.isSameOrigin] and cross-checks via `io.ktor.http.Url`
 *   (`protocol`, normalized `host`, `port`, rejecting authority backslashes). When crossing origins
 *   and [KtorFetcherConfig.stripSensitiveHeadersOnCrossOriginRedirects] is `true`, strips
 *   `Authorization`, `Proxy-Authorization`, `Cookie`, and `Cookie2` (case-insensitive) while
 *   retaining non-sensitive headers; on same-origin redirects, retains all headers.
 * - Releases Ktor response bodies promptly on redirects, errors, [cleanup], and [cancel], and lets
 *   [CancellationException] propagate cleanly without wrapping it in [CoreHttpException].
 *
 * **Browser/Node `wasmJs` Fetch redirect note:** On `wasmJs` targets backed by Ktor's JS Fetch
 * engine (`JsClientEngineConfig`), automatic redirect following is kept enabled (`redirect =
 * "follow"`) per request via `fetchOptions` because Fetch with `redirect = "manual"` returns
 * unreadable opaque responses (`status = 0` with no readable `Location` header) in browsers. Even
 * if the supplied `JsClientEngineConfig` client set `followRedirects = false` (with or without
 * explicit [HttpRedirect]), [KtorFetcher] leaves the caller's [HttpClient] unmutated and ensures
 * `redirect = "follow"` on each Fetch request. In that mode, the browser/Fetch runtime follows
 * redirects natively using browser CORS and credential rules, while non-JS engines and `MockEngine`
 * retain manual per-hop redirect enforcement and cross-origin header stripping. If Fetch still
 * returns status `0` (for example on a CORS-blocked or network failure), [KtorFetcher] translates
 * it into a descriptive [CoreHttpException] rather than crashing.
 */
public class KtorFetcher
internal constructor(
    private val httpClient: HttpClient,
    private val glideUrl: CoreGlideUrl,
    private val config: KtorFetcherConfig,
    private val coalescer: RequestCoalescer?,
    private val externalLoadScope: CoroutineScope?,
    private val needsRedirectMasking: Boolean = needsNoRedirectDerivation(httpClient),
) : CoreDataFetcher<BufferedSource> {
    /**
     * Creates a standalone [KtorFetcher] for [glideUrl] using [httpClient] and [config].
     *
     * Executes requests directly on [httpClient] using per-request attributes so caller-owned
     * plugins, cookies storage, engines, and direct [HttpClient] redirect behavior are preserved
     * and never closed during [cleanup] or [cancel].
     */
    public constructor(
        httpClient: HttpClient,
        glideUrl: CoreGlideUrl,
        config: KtorFetcherConfig = KtorFetcherConfig(),
        coalescer: RequestCoalescer? = null,
    ) : this(
        httpClient = deriveNoRedirectClientIfNeeded(httpClient),
        glideUrl = glideUrl,
        config = config,
        coalescer = coalescer,
        externalLoadScope = null,
        needsRedirectMasking = needsNoRedirectDerivation(httpClient),
    )

    private sealed interface StepOutcome {
        class Success(val bytes: ByteArray) : StepOutcome

        class Redirect(val statusCode: Int, val location: String?) : StepOutcome

        class OpaqueResponse(val statusCode: Int) : StepOutcome

        class HttpError(val statusCode: Int, val description: String) : StepOutcome
    }

    private val stateLock = ReentrantLock()
    private val cancelled = AtomicBoolean(false)
    private var activeJob: Job? = null
    private var activeSource: BufferedSource? = null
    private var ownedLoadScope: CoroutineScope? = null

    override val dataClass: KClass<BufferedSource> = BufferedSource::class

    override val dataSource: CoreDataSource = CoreDataSource.REMOTE

    /**
     * Suspends until the HTTP response body for [glideUrl] is fetched and returns its raw bytes.
     *
     * Respects [KtorFetcherConfig.requestTimeoutMillis] and routes through the configured
     * [RequestCoalescer] when [KtorFetcherConfig.coalesceRequests] is enabled.
     */
    @Throws(CoreHttpException::class, CancellationException::class)
    public suspend fun fetchBytes(): ByteArray {
        currentCoroutineContext().ensureActive()
        if (cancelled.value) {
            throw CancellationException("KtorFetcher was cancelled")
        }
        return runCancellableFetch {
            fetchViaOptionalCoalescer(
                coalesced = { key, timeoutMillis, block -> coalesce(key, timeoutMillis, block) },
                direct = { it },
            )
        }
    }

    /**
     * Suspends until the HTTP response body for [glideUrl] is fetched and returns an independent
     * [BufferedSource].
     *
     * Respects [KtorFetcherConfig.requestTimeoutMillis] and routes through the configured
     * [RequestCoalescer] when [KtorFetcherConfig.coalesceRequests] is enabled.
     */
    @Throws(CoreHttpException::class, CancellationException::class)
    public suspend fun fetchSource(): BufferedSource {
        currentCoroutineContext().ensureActive()
        if (cancelled.value) {
            throw CancellationException("KtorFetcher was cancelled")
        }
        return runCancellableFetch {
            fetchViaOptionalCoalescer(
                coalesced = { key, timeoutMillis, block ->
                    coalesceSource(key, timeoutMillis, block)
                },
                direct = { Buffer().write(it) },
            )
        }
    }

    @Suppress("TooGenericExceptionCaught", "ReturnCount")
    override fun loadData(
        priority: CorePriority,
        callback: CoreDataFetcher.DataCallback<in BufferedSource>,
    ) {
        if (cancelled.value) {
            return
        }
        val callbackNotified = AtomicBoolean(false)
        val scope = resolveLoadScope()
        val inactiveReason =
            when {
                httpClient.coroutineContext[Job]?.isActive == false ->
                    "HTTP request aborted: HttpClient is inactive"
                !scope.isActive -> "HTTP request aborted: load scope is inactive"
                else -> null
            }
        if (inactiveReason != null) {
            KtorFetcherHelpers.notifyLoadFailedIfActive(
                stateLock = stateLock,
                cancelled = cancelled,
                callback = callback,
                callbackNotified = callbackNotified,
                exception = CoreHttpException(inactiveReason, CoreHttpException.UNKNOWN),
            )
            return
        }
        val launchedJob = launchLoadJob(scope, callback, callbackNotified)
        val shouldStart =
            stateLock.withLock {
                if (cancelled.value) {
                    false
                } else {
                    activeJob = launchedJob
                    true
                }
            }
        if (shouldStart) {
            if (!launchedJob.start() && launchedJob.isCancelled && !cancelled.value) {
                KtorFetcherHelpers.notifyLoadFailedIfActive(
                    stateLock = stateLock,
                    cancelled = cancelled,
                    callback = callback,
                    callbackNotified = callbackNotified,
                    exception =
                        CoreHttpException(
                            "HTTP request cancelled before starting",
                            CoreHttpException.UNKNOWN,
                        ),
                )
            }
        } else {
            launchedJob.cancel()
        }
    }

    override fun cleanup() {
        var sourceToClose: BufferedSource? = null
        var scopeToCancel: CoroutineScope? = null
        stateLock.withLock {
            sourceToClose = activeSource
            activeSource = null
            scopeToCancel = ownedLoadScope
            ownedLoadScope = null
        }
        KtorFetcherHelpers.closeQuietly(sourceToClose)
        scopeToCancel?.cancel()
    }

    override fun cancel() {
        cancelled.value = true
        var jobToCancel: Job? = null
        var sourceToClose: BufferedSource? = null
        var scopeToCancel: CoroutineScope? = null
        stateLock.withLock {
            jobToCancel = activeJob
            activeJob = null
            sourceToClose = activeSource
            activeSource = null
            scopeToCancel = ownedLoadScope
            ownedLoadScope = null
        }
        jobToCancel?.cancel()
        KtorFetcherHelpers.closeQuietly(sourceToClose)
        scopeToCancel?.cancel()
    }

    @Suppress("TooGenericExceptionCaught")
    private fun launchLoadJob(
        scope: CoroutineScope,
        callback: CoreDataFetcher.DataCallback<in BufferedSource>,
        callbackNotified: AtomicBoolean,
    ): Job {
        val launchedJob =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val source = fetchSource()
                    val delivered =
                        stateLock.withLock {
                            if (!cancelled.value && callbackNotified.compareAndSet(false, true)) {
                                activeSource = source
                                true
                            } else {
                                false
                            }
                        }
                    if (delivered) {
                        callback.onDataReady(source)
                    } else {
                        KtorFetcherHelpers.closeQuietly(source)
                    }
                } catch (t: Throwable) {
                    val failure =
                        KtorFetcherHelpers.mapLoadThrowable(t, glideUrl.toStringUrl()) ?: throw t
                    KtorFetcherHelpers.notifyLoadFailedIfActive(
                        stateLock,
                        cancelled,
                        callback,
                        callbackNotified,
                        failure,
                    )
                    if (t is CancellationException) {
                        throw t
                    }
                }
            }
        launchedJob.invokeOnCompletion { cause ->
            stateLock.withLock {
                if (activeJob === launchedJob) {
                    activeJob = null
                }
            }
            if (cause != null && !cancelled.value) {
                KtorFetcherHelpers.mapLoadThrowable(cause, glideUrl.toStringUrl())?.let { failure ->
                    KtorFetcherHelpers.notifyLoadFailedIfActive(
                        stateLock,
                        cancelled,
                        callback,
                        callbackNotified,
                        failure,
                    )
                }
            }
        }
        return launchedJob
    }

    private suspend fun <T> runCancellableFetch(block: suspend () -> T): T = coroutineScope {
        val childDeferred = async { block() }
        val (previousJob, shouldCancelImmediately) =
            stateLock.withLock {
                if (cancelled.value) {
                    null to true
                } else {
                    val prior = activeJob
                    activeJob = childDeferred
                    prior to false
                }
            }
        if (shouldCancelImmediately) {
            childDeferred.cancel()
        }
        try {
            childDeferred.await()
        } finally {
            stateLock.withLock {
                if (activeJob === childDeferred) {
                    activeJob = previousJob
                }
            }
        }
    }

    private suspend fun <T> fetchViaOptionalCoalescer(
        coalesced:
            suspend RequestCoalescer.(
                RequestCoalescer.ScopedRequestKey, Long?, suspend () -> ByteArray,
            ) -> T,
        direct: (ByteArray) -> T,
    ): T {
        val initialUrl = glideUrl.toStringUrl()
        val initialHeaders = KtorUrlUtils.mergeHeaders(config.defaultHeaders, glideUrl.getHeaders())
        val activeCoalescer = coalescer
        return if (config.coalesceRequests && activeCoalescer != null) {
            val key =
                RequestCoalescer.ScopedRequestKey.from(
                    url = initialUrl,
                    headers = initialHeaders,
                    maxRedirects = config.maxRedirects,
                    stripSensitiveHeadersOnCrossOriginRedirects =
                        config.stripSensitiveHeadersOnCrossOriginRedirects,
                )
            activeCoalescer.coalesced(key, config.requestTimeoutMillis) {
                fetchWithRedirects(initialUrl, initialHeaders)
            }
        } else {
            val timeout = config.requestTimeoutMillis
            val bytes =
                if (timeout != null) {
                    withTimeoutOrNull(timeout) { fetchWithRedirects(initialUrl, initialHeaders) }
                        ?: throw CoreHttpException(
                            "HTTP request timed out after $timeout ms",
                            CoreHttpException.UNKNOWN,
                        )
                } else {
                    fetchWithRedirects(initialUrl, initialHeaders)
                }
            direct(bytes)
        }
    }

    @Suppress("ThrowsCount")
    private suspend fun fetchWithRedirects(
        initialUrl: String,
        initialHeaders: Map<String, String>,
    ): ByteArray {
        var currentUrl =
            KtorUrlUtils.validateHttpUrl(
                rawUrl = initialUrl,
                diagnosticLocation = initialUrl,
                statusCode = CoreHttpException.UNKNOWN,
            )
        var currentHeaders = initialHeaders
        var visitedUrls: HashSet<String>? = null
        var normalizedCurrent: String? = null
        var redirectCount = 0
        var stripSensitiveOnHop = false

        while (true) {
            currentCoroutineContext().ensureActive()
            when (val step = executeSingleHop(currentUrl, currentHeaders, stripSensitiveOnHop)) {
                is StepOutcome.Success -> return step.bytes
                is StepOutcome.OpaqueResponse ->
                    throw CoreHttpException(
                        "Opaque or CORS-blocked HTTP response (browser redirect opacity)",
                        step.statusCode,
                    )
                is StepOutcome.HttpError ->
                    throw CoreHttpException(step.description, step.statusCode)
                is StepOutcome.Redirect -> {
                    if (redirectCount >= config.maxRedirects) {
                        throw CoreHttpException(
                            "Too many (> ${config.maxRedirects}) redirects!",
                            CoreHttpException.UNKNOWN,
                        )
                    }
                    val nextUrl =
                        KtorUrlUtils.resolveRedirectUrl(
                            currentUrl = currentUrl,
                            location = step.location,
                            statusCode = step.statusCode,
                        )
                    val currentNormalized =
                        normalizedCurrent ?: KtorUrlUtils.normalizeUrl(currentUrl)
                    val normalizedNext = KtorUrlUtils.normalizeUrl(nextUrl)
                    val visited = visitedUrls ?: HashSet<String>().also { visitedUrls = it }
                    if (normalizedNext == currentNormalized || normalizedNext in visited) {
                        throw CoreHttpException("In re-direct loop", CoreHttpException.UNKNOWN)
                    }
                    visited.add(currentNormalized)
                    if (
                        config.stripSensitiveHeadersOnCrossOriginRedirects &&
                            !KtorUrlUtils.isSameOrigin(currentUrl, nextUrl)
                    ) {
                        stripSensitiveOnHop = true
                        currentHeaders =
                            KtorFetcherHelpers.stripSensitiveHeadersFromMap(currentHeaders)
                    }
                    currentUrl = nextUrl
                    normalizedCurrent = normalizedNext
                    redirectCount++
                }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun executeSingleHop(
        url: String,
        requestHeaders: Map<String, String>,
        stripSensitiveHeaders: Boolean,
    ): StepOutcome =
        try {
            httpClient
                .prepareGet(url) {
                    expectSuccess = false
                    if (needsRedirectMasking) {
                        attributes.put(KtorPipelineHooks.directHopKey, Unit)
                    }
                    if (stripSensitiveHeaders) {
                        attributes.put(KtorPipelineHooks.stripSensitiveHeadersKey, Unit)
                    }
                    configurePlatformSingleHopRequest(this, httpClient)
                    for ((name, value) in requestHeaders) {
                        headers[name] = value
                    }
                }
                .execute { response ->
                    val statusCode = response.status.value
                    when {
                        KtorFetcherHelpers.isHttpOk(statusCode) ->
                            StepOutcome.Success(response.readRawBytes())
                        KtorFetcherHelpers.isHttpRedirect(statusCode) ->
                            StepOutcome.Redirect(
                                statusCode = statusCode,
                                location = response.headers[HttpHeaders.Location],
                            )
                        statusCode == 0 -> StepOutcome.OpaqueResponse(statusCode)
                        else ->
                            StepOutcome.HttpError(
                                statusCode = statusCode,
                                description =
                                    response.status.description.ifBlank { "Http request failed" },
                            )
                    }
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: CoreHttpException) {
            throw e
        } catch (e: Exception) {
            throw CoreHttpException("Failed to fetch $url", CoreHttpException.UNKNOWN, e)
        } catch (t: Throwable) {
            throw mapPlatformFetchThrowable(t, url) ?: t
        }

    private fun resolveLoadScope(): CoroutineScope {
        if (externalLoadScope != null) {
            return externalLoadScope
        }
        return stateLock.withLock {
            val existing = ownedLoadScope
            if (existing != null) {
                existing
            } else {
                val created =
                    CoroutineScope(SupervisorJob() + httpClient.coroutineContext.minusKey(Job))
                ownedLoadScope = created
                created
            }
        }
    }
}

internal fun needsNoRedirectDerivation(httpClient: HttpClient): Boolean =
    !isBrowserFetchEngine(httpClient) && httpClient.pluginOrNull(HttpRedirect) != null

internal fun deriveNoRedirectClientIfNeeded(httpClient: HttpClient): HttpClient =
    httpClient.also { KtorPipelineHooks.ensureInstalled(it) }

internal fun filterRedirectHeadersForHop(
    currentUrl: String,
    nextUrl: String,
    headers: Map<String, String>,
): Map<String, String> =
    if (headers.isEmpty() || KtorUrlUtils.isSameOrigin(currentUrl, nextUrl)) {
        headers
    } else {
        KtorFetcherHelpers.stripSensitiveHeadersFromMap(headers)
    }

private object KtorPipelineHooks {
    private val hooksInstalledKey = AttributeKey<Unit>("GlideKtorPipelineHooksInstalled")
    val directHopKey = AttributeKey<Unit>("GlideKtorDirectHop")
    val stripSensitiveHeadersKey = AttributeKey<Unit>("GlideKtorStripSensitiveHeaders")

    private val stripBeforeCookiesRequestPhase = PipelinePhase("GlideStripBeforeCookies")
    private val unmaskRedirectRequestPhase = PipelinePhase("GlideUnmaskRedirect")
    private val stripSensitiveHeadersSendPhase = PipelinePhase("GlideStripSensitiveHeaders")
    private val maskRedirectSendPhase = PipelinePhase("GlideMaskRedirect")
    private val installLock = ReentrantLock()

    fun ensureInstalled(httpClient: HttpClient) {
        if (isBrowserFetchEngine(httpClient) || httpClient.attributes.contains(hooksInstalledKey)) {
            return
        }
        installLock.withLock {
            if (!httpClient.attributes.contains(hooksInstalledKey)) {
                installSensitiveHeaderStrippingHooks(httpClient)
                if (httpClient.pluginOrNull(HttpRedirect) != null) {
                    installRedirectMaskingHooks(httpClient)
                }
                httpClient.attributes.put(hooksInstalledKey, Unit)
            }
        }
    }

    private fun installSensitiveHeaderStrippingHooks(httpClient: HttpClient) {
        httpClient.requestPipeline.insertPhaseBefore(
            HttpRequestPipeline.Phases.State,
            stripBeforeCookiesRequestPhase,
        )
        httpClient.requestPipeline.intercept(stripBeforeCookiesRequestPhase) {
            if (context.attributes.contains(stripSensitiveHeadersKey)) {
                stripSensitiveHeaders(context.headers)
            }
        }

        httpClient.sendPipeline.insertPhaseBefore(
            HttpSendPipeline.Phases.Engine,
            stripSensitiveHeadersSendPhase,
        )
        httpClient.sendPipeline.intercept(stripSensitiveHeadersSendPhase) {
            if (context.attributes.contains(stripSensitiveHeadersKey)) {
                stripSensitiveHeaders(context.headers)
            }
        }
    }

    private fun installRedirectMaskingHooks(httpClient: HttpClient) {
        httpClient.sendPipeline.insertPhaseAfter(
            HttpSendPipeline.Phases.Receive,
            maskRedirectSendPhase,
        )
        httpClient.sendPipeline.intercept(maskRedirectSendPhase) { subject ->
            if (
                context.attributes.contains(directHopKey) &&
                    subject is HttpClientCall &&
                    isKtorRedirectStatus(subject.response.status.value)
            ) {
                proceedWith(RedirectMaskedHttpClientCall(httpClient, subject))
            }
        }

        httpClient.requestPipeline.insertPhaseAfter(
            HttpRequestPipeline.Phases.Send,
            unmaskRedirectRequestPhase,
        )
        httpClient.requestPipeline.intercept(unmaskRedirectRequestPhase) { subject ->
            if (subject is RedirectMaskedHttpClientCall) {
                proceedWith(subject.originalCall)
            }
        }
    }

    private fun stripSensitiveHeaders(headers: HeadersBuilder) {
        if (headers.isEmpty()) {
            return
        }
        headers.remove(HttpHeaders.Authorization)
        headers.remove(HttpHeaders.ProxyAuthorization)
        headers.remove(HttpHeaders.Cookie)
        headers.remove("Cookie2")
    }

    private fun isKtorRedirectStatus(statusCode: Int): Boolean =
        statusCode == HttpStatusCode.MovedPermanently.value ||
            statusCode == HttpStatusCode.Found.value ||
            statusCode == HttpStatusCode.SeeOther.value ||
            statusCode == HttpStatusCode.TemporaryRedirect.value ||
            statusCode == HttpStatusCode.PermanentRedirect.value
}

private object KtorFetcherHelpers {
    private const val HTTP_OK_CLASS = 2
    private const val HTTP_REDIRECT_CLASS = 3
    private const val HTTP_STATUS_CLASS_DIVISOR = 100

    fun isHttpOk(statusCode: Int): Boolean = statusCode / HTTP_STATUS_CLASS_DIVISOR == HTTP_OK_CLASS

    fun isHttpRedirect(statusCode: Int): Boolean =
        statusCode / HTTP_STATUS_CLASS_DIVISOR == HTTP_REDIRECT_CLASS

    fun toExternalCancellationException(cause: CancellationException): CoreHttpException =
        CoreHttpException(
            cause.message ?: "HTTP request was cancelled",
            CoreHttpException.UNKNOWN,
            cause,
        )

    fun mapLoadThrowable(cause: Throwable, url: String): Exception? =
        when (cause) {
            is CoreHttpException -> cause
            is CancellationException -> toExternalCancellationException(cause)
            is Exception -> cause
            else -> mapPlatformFetchThrowable(cause, url)
        }

    fun stripSensitiveHeadersFromMap(headers: Map<String, String>): Map<String, String> {
        if (headers.isEmpty() || headers.keys.none(HttpRedirectPolicy::isSensitiveHeader)) {
            return headers
        }
        val sanitized = LinkedHashMap<String, String>(headers.size)
        for ((name, value) in headers) {
            if (!HttpRedirectPolicy.isSensitiveHeader(name)) {
                sanitized[name] = value
            }
        }
        return sanitized
    }

    fun notifyLoadFailedIfActive(
        stateLock: ReentrantLock,
        cancelled: AtomicBoolean,
        callback: CoreDataFetcher.DataCallback<in BufferedSource>,
        callbackNotified: AtomicBoolean,
        exception: Exception,
    ) {
        val shouldNotify =
            stateLock.withLock { !cancelled.value && callbackNotified.compareAndSet(false, true) }
        if (shouldNotify) {
            callback.onLoadFailed(exception)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun closeQuietly(source: BufferedSource?) {
        if (source != null) {
            try {
                source.close()
            } catch (_: Exception) {
                // Best-effort close.
            }
        }
    }
}

private class RedirectMaskedHttpClientCall(client: HttpClient, val originalCall: HttpClientCall) :
    HttpClientCall(client) {
    init {
        request = originalCall.request
        response = RedirectMaskedHttpResponse(this, originalCall.response)
    }

    override val coroutineContext: CoroutineContext
        get() = originalCall.coroutineContext
}

@OptIn(InternalAPI::class)
private class RedirectMaskedHttpResponse(
    override val call: HttpClientCall,
    private val originalResponse: HttpResponse,
) : HttpResponse() {
    override val status: HttpStatusCode = HttpStatusCode.OK
    override val version: HttpProtocolVersion
        get() = originalResponse.version

    override val requestTime: GMTDate
        get() = originalResponse.requestTime

    override val responseTime: GMTDate
        get() = originalResponse.responseTime

    override val rawContent: ByteReadChannel
        get() = originalResponse.rawContent

    override val headers: Headers
        get() = originalResponse.headers

    override val coroutineContext: CoroutineContext
        get() = originalResponse.coroutineContext
}
