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
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.pluginOrNull
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpHeaders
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
 * - Always executes with automatic redirect following disabled (`followRedirects = false`),
 *   deriving a lightweight non-redirecting client copy sharing the underlying engine when the
 *   supplied [HttpClient] has `followRedirects = true` (never closing the caller's [HttpClient]).
 * - Enforces [KtorFetcherConfig.maxRedirects] (default `5`), rejecting the `(maxRedirects + 1)`-th
 *   redirect hop with [CoreHttpException].
 * - Detects immediate self-loops and multi-hop redirect cycles and rejects empty/blank, malformed,
 *   or non-`http`/`https` `Location` headers with [CoreHttpException].
 * - On every 3xx hop (`301`, `302`, `303`, `307`, `308`, etc.), compares `(scheme, host,
 *   effectivePort)` via [HttpRedirectPolicy.isSameOrigin] (`http` -> `80`, `https` -> `443`). When
 *   crossing origins and [KtorFetcherConfig.stripSensitiveHeadersOnCrossOriginRedirects] is `true`,
 *   strips `Authorization`, `Proxy-Authorization`, `Cookie`, and `Cookie2` (case-insensitive) while
 *   retaining non-sensitive headers; on same-origin redirects, retains all headers.
 * - Releases Ktor response bodies promptly on redirects, errors, [cleanup], and [cancel], and lets
 *   [CancellationException] propagate cleanly without wrapping it in [CoreHttpException].
 *
 * **Browser `wasmJs` CORS redirect opacity note:** In browser environments using the Fetch API with
 * manual redirects, cross-origin redirects whose CORS policy disallows exposing redirect metadata
 * return an opaque response (status `0` and no readable `Location` header). [KtorFetcher]
 * translates such opaque responses into a descriptive [CoreHttpException] rather than crashing.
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
     * If [httpClient] has `followRedirects == true`, an internal derived client with
     * `followRedirects = false` (sharing the same engine) is created and closed during [cleanup] or
     * [cancel]; the caller's [httpClient] is never closed.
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
                            HttpRedirectPolicy.filterRedirectHeaders(
                                currentUrl = currentUrl,
                                redirectUrl = nextUrl,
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

internal fun needsNoRedirectDerivation(httpClient: HttpClient): Boolean =
    httpClient.pluginOrNull(HttpRedirect) != null

internal fun deriveNoRedirectClientIfNeeded(httpClient: HttpClient): HttpClient =
    if (needsNoRedirectDerivation(httpClient)) {
        httpClient.config { followRedirects = false }
    } else {
        httpClient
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
