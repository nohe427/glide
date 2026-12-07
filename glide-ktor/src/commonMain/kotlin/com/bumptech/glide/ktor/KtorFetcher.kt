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
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okio.Buffer
import okio.BufferedSource

/**
 * Multiplatform [CoreDataFetcher] backed by Ktor [HttpClient], returning an [okio.BufferedSource]
 * for a [CoreGlideUrl].
 *
 * Enforces strict security and redirect parity with Android Glide's `HttpUrlFetcher`:
 * - On non-JS engines (and `MockEngine`), always executes with automatic redirect following
 *   disabled (`followRedirects = false` and Ktor's [HttpRedirect] plugin neutralized even when
 *   explicitly installed), deriving a lightweight client copy sharing the underlying engine when
 *   [HttpRedirect] is installed (never mutating or closing the caller's [HttpClient]). Always sets
 *   `expectSuccess = false` per request so 3xx redirects and 4xx/5xx responses produce exact
 *   [CoreHttpException] status codes instead of throwing Ktor response validation exceptions.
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
    private val effectiveClient: HttpClient,
    private val glideUrl: CoreGlideUrl,
    private val config: KtorFetcherConfig,
    private val coalescer: RequestCoalescer?,
    private val ownsDerivedClient: Boolean,
    private val externalLoadScope: CoroutineScope?,
) : CoreDataFetcher<BufferedSource> {
    /**
     * Creates a standalone [KtorFetcher] for [glideUrl] using [httpClient] and [config].
     *
     * If [httpClient] has [HttpRedirect] installed on a non-Fetch engine, an internal derived
     * client with manual redirect enforcement and `expectSuccess = false` (sharing the same engine)
     * is created and closed during [cleanup] or [cancel]; the caller's [httpClient] is never
     * mutated or closed.
     */
    public constructor(
        httpClient: HttpClient,
        glideUrl: CoreGlideUrl,
        config: KtorFetcherConfig = KtorFetcherConfig(),
        coalescer: RequestCoalescer? = null,
    ) : this(
        effectiveClient = deriveNoRedirectClientIfNeeded(httpClient),
        glideUrl = glideUrl,
        config = config,
        coalescer = coalescer,
        ownsDerivedClient = needsNoRedirectDerivation(httpClient),
        externalLoadScope = null,
    )

    private sealed interface StepOutcome {
        class Success(val bytes: ByteArray) : StepOutcome

        class Redirect(val statusCode: Int, val location: String?) : StepOutcome

        class OpaqueResponse(val statusCode: Int) : StepOutcome

        class HttpError(val statusCode: Int, val description: String) : StepOutcome
    }

    private val stateLock = ReentrantLock()
    private val cancelled = AtomicBoolean(false)
    private val derivedClientClosed = AtomicBoolean(false)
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
                coalesced = { key, block -> coalesce(key, block) },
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
                coalesced = { key, block -> coalesceSource(key, block) },
                direct = { Buffer().write(it) },
            )
        }
    }

    @Suppress("TooGenericExceptionCaught")
    override fun loadData(
        priority: CorePriority,
        callback: CoreDataFetcher.DataCallback<in BufferedSource>,
    ) {
        if (cancelled.value) {
            return
        }
        val scope = resolveLoadScope()
        val launchedJob =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val source = fetchSource()
                    val shouldDeliver =
                        stateLock.withLock {
                            if (cancelled.value) {
                                false
                            } else {
                                activeSource = source
                                true
                            }
                        }
                    if (shouldDeliver) {
                        callback.onDataReady(source)
                    } else {
                        closeQuietly(source)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!cancelled.value) {
                        callback.onLoadFailed(e)
                    }
                }
            }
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
            launchedJob.start()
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
        closeQuietly(sourceToClose)
        scopeToCancel?.cancel()
        closeDerivedClientIfOwned()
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
        closeQuietly(sourceToClose)
        scopeToCancel?.cancel()
        closeDerivedClientIfOwned()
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
            suspend RequestCoalescer.(RequestCoalescer.RequestKey, suspend () -> ByteArray) -> T,
        direct: (ByteArray) -> T,
    ): T {
        val initialUrl = glideUrl.toStringUrl()
        val initialHeaders = KtorUrlUtils.mergeHeaders(config.defaultHeaders, glideUrl.getHeaders())
        val fetchBlock: suspend () -> ByteArray = {
            val timeout = config.requestTimeoutMillis
            if (timeout != null) {
                withTimeoutOrNull(timeout) { fetchWithRedirects(initialUrl, initialHeaders) }
                    ?: throw CoreHttpException(
                        "HTTP request timed out after $timeout ms",
                        CoreHttpException.UNKNOWN,
                    )
            } else {
                fetchWithRedirects(initialUrl, initialHeaders)
            }
        }
        val activeCoalescer = coalescer
        return if (config.coalesceRequests && activeCoalescer != null) {
            val key = RequestCoalescer.RequestKey.from(initialUrl, initialHeaders)
            activeCoalescer.coalesced(key, fetchBlock)
        } else {
            direct(fetchBlock())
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
        val visitedUrls = HashSet<String>()
        var redirectCount = 0

        while (true) {
            currentCoroutineContext().ensureActive()
            val normalizedCurrent = KtorUrlUtils.normalizeUrl(currentUrl)
            when (val step = executeSingleHop(currentUrl, currentHeaders)) {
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
                    val normalizedNext = KtorUrlUtils.normalizeUrl(nextUrl)
                    if (normalizedNext == normalizedCurrent || normalizedNext in visitedUrls) {
                        throw CoreHttpException("In re-direct loop", CoreHttpException.UNKNOWN)
                    }
                    visitedUrls.add(normalizedCurrent)
                    currentHeaders =
                        if (config.stripSensitiveHeadersOnCrossOriginRedirects) {
                            filterRedirectHeadersForHop(
                                currentUrl = currentUrl,
                                nextUrl = nextUrl,
                                headers = currentHeaders,
                            )
                        } else {
                            currentHeaders
                        }
                    currentUrl = nextUrl
                    redirectCount++
                }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun executeSingleHop(
        url: String,
        requestHeaders: Map<String, String>,
    ): StepOutcome =
        try {
            effectiveClient
                .prepareGet(url) {
                    expectSuccess = false
                    configurePlatformSingleHopRequest(this, effectiveClient)
                    for ((name, value) in requestHeaders) {
                        headers[name] = value
                    }
                }
                .execute { response ->
                    val statusCode = response.status.value
                    when {
                        isHttpOk(statusCode) -> StepOutcome.Success(response.readRawBytes())
                        isHttpRedirect(statusCode) ->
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
                    CoroutineScope(SupervisorJob() + effectiveClient.coroutineContext.minusKey(Job))
                ownedLoadScope = created
                created
            }
        }
    }

    private fun closeDerivedClientIfOwned() {
        if (ownsDerivedClient && derivedClientClosed.compareAndSet(false, true)) {
            effectiveClient.close()
        }
    }
}

private val MaskRedirectSendPhase = PipelinePhase("GlideMaskRedirect")
private val UnmaskRedirectRequestPhase = PipelinePhase("GlideUnmaskRedirect")

internal fun needsNoRedirectDerivation(httpClient: HttpClient): Boolean =
    !isBrowserFetchEngine(httpClient) && httpClient.pluginOrNull(HttpRedirect) != null

internal fun deriveNoRedirectClientIfNeeded(httpClient: HttpClient): HttpClient =
    if (!needsNoRedirectDerivation(httpClient)) {
        httpClient
    } else {
        httpClient
            .config {
                followRedirects = false
                expectSuccess = false
            }
            .also { derived ->
                if (derived.pluginOrNull(HttpRedirect) != null) {
                    neutralizeHttpRedirectPlugin(derived)
                }
            }
    }

internal fun filterRedirectHeadersForHop(
    currentUrl: String,
    nextUrl: String,
    headers: Map<String, String>,
): Map<String, String> {
    val policyFiltered =
        HttpRedirectPolicy.filterRedirectHeaders(
            currentUrl = currentUrl,
            redirectUrl = nextUrl,
            headers = headers,
        )
    return if (KtorUrlUtils.isSameOrigin(currentUrl, nextUrl)) {
        policyFiltered
    } else {
        policyFiltered.filterKeys { name -> !HttpRedirectPolicy.isSensitiveHeader(name) }
    }
}

private fun neutralizeHttpRedirectPlugin(client: HttpClient) {
    client.sendPipeline.insertPhaseAfter(HttpSendPipeline.Phases.Receive, MaskRedirectSendPhase)
    client.sendPipeline.intercept(MaskRedirectSendPhase) { subject ->
        if (subject is HttpClientCall && isKtorRedirectStatus(subject.response.status.value)) {
            proceedWith(RedirectMaskedHttpClientCall(client, subject))
        }
    }

    client.requestPipeline.insertPhaseAfter(
        HttpRequestPipeline.Phases.Send,
        UnmaskRedirectRequestPhase,
    )
    client.requestPipeline.intercept(UnmaskRedirectRequestPhase) { subject ->
        if (subject is RedirectMaskedHttpClientCall) {
            proceedWith(subject.originalCall)
        }
    }
}

private fun isKtorRedirectStatus(statusCode: Int): Boolean =
    statusCode == HttpStatusCode.MovedPermanently.value ||
        statusCode == HttpStatusCode.Found.value ||
        statusCode == HttpStatusCode.SeeOther.value ||
        statusCode == HttpStatusCode.TemporaryRedirect.value ||
        statusCode == HttpStatusCode.PermanentRedirect.value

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

private const val HTTP_OK_CLASS = 2
private const val HTTP_REDIRECT_CLASS = 3
private const val HTTP_STATUS_CLASS_DIVISOR = 100

private fun isHttpOk(statusCode: Int): Boolean =
    statusCode / HTTP_STATUS_CLASS_DIVISOR == HTTP_OK_CLASS

private fun isHttpRedirect(statusCode: Int): Boolean =
    statusCode / HTTP_STATUS_CLASS_DIVISOR == HTTP_REDIRECT_CLASS

@Suppress("TooGenericExceptionCaught")
private fun closeQuietly(source: BufferedSource?) {
    if (source != null) {
        try {
            source.close()
        } catch (_: Exception) {
            // Best-effort close.
        }
    }
}
