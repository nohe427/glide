package com.bumptech.glide.ktor

import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okio.BufferedSource

/**
 * Multiplatform [CoreModelLoader] translating [CoreGlideUrl] into an [okio.BufferedSource] via
 * [KtorFetcher].
 *
 * Shares a single [HttpClient] (with per-request Glide pipeline hooks installed once), an optional
 * [RequestCoalescer], and a supervised coroutine scope across fetches. Closing this loader (or
 * calling [Factory.teardown]) releases only these internal resources and **never** mutates redirect
 * behavior for caller requests or closes the caller-supplied [HttpClient] or its plugins.
 */
public class KtorUrlLoader
internal constructor(
    private val httpClient: HttpClient,
    private val config: KtorFetcherConfig,
    private val coalescer: RequestCoalescer?,
    private val loadScope: CoroutineScope,
    private val ownsCoalescer: Boolean,
    private val ownsLoadScope: Boolean,
    private val needsRedirectMasking: Boolean = needsNoRedirectDerivation(httpClient),
) : CoreModelLoader<CoreGlideUrl, BufferedSource>, AutoCloseable {
    /**
     * Creates a [KtorUrlLoader] backed by [httpClient] and [config].
     *
     * Call [close] when disposing of a standalone loader to release its internal coroutine scope
     * and [RequestCoalescer]. Never closes [httpClient] or its installed plugins.
     */
    public constructor(
        httpClient: HttpClient,
        config: KtorFetcherConfig = KtorFetcherConfig(),
        coalescer: RequestCoalescer? = null,
    ) : this(
        httpClient = deriveNoRedirectClientIfNeeded(httpClient),
        config = config,
        coalescer =
            coalescer
                ?: if (config.coalesceRequests) {
                    RequestCoalescer(httpClient.coroutineContext.minusKey(Job))
                } else {
                    null
                },
        loadScope = CoroutineScope(SupervisorJob() + httpClient.coroutineContext.minusKey(Job)),
        ownsCoalescer = coalescer == null && config.coalesceRequests,
        ownsLoadScope = true,
        needsRedirectMasking = needsNoRedirectDerivation(httpClient),
    )

    private val closed = AtomicBoolean(false)

    override fun handles(model: CoreGlideUrl): Boolean = true

    override fun buildLoadData(
        model: CoreGlideUrl,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreModelLoader.LoadData<BufferedSource> =
        CoreModelLoader.LoadData(
            sourceKey = model,
            fetcher =
                KtorFetcher(
                    httpClient = httpClient,
                    glideUrl = model,
                    config = config,
                    coalescer = coalescer,
                    externalLoadScope = loadScope,
                    needsRedirectMasking = needsRedirectMasking,
                ),
        )

    /**
     * Releases internal resources owned by this loader (internal [RequestCoalescer] and supervisor
     * scope). Never closes the caller's [HttpClient] or its plugins. Idempotent.
     */
    override fun close() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        if (ownsCoalescer) {
            coalescer?.close()
        }
        if (ownsLoadScope) {
            loadScope.cancel()
        }
    }

    /**
     * [CoreModelLoaderFactory] producing a shared [KtorUrlLoader] backed by [httpClient] and
     * [config].
     *
     * Calling [teardown] or [close] releases the internal [RequestCoalescer] and supervisor scope
     * without closing the caller's [HttpClient] or its plugins.
     */
    public class Factory(httpClient: HttpClient, config: KtorFetcherConfig = KtorFetcherConfig()) :
        CoreModelLoaderFactory<CoreGlideUrl, BufferedSource>, AutoCloseable {
        private val loader = KtorUrlLoader(httpClient = httpClient, config = config)

        override fun build(
            multiFactory: CoreMultiModelLoaderFactory
        ): CoreModelLoader<CoreGlideUrl, BufferedSource> = loader

        override fun teardown() {
            loader.close()
        }

        override fun close() {
            teardown()
        }
    }
}
