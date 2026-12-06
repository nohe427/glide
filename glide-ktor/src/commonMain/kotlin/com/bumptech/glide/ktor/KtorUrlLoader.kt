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
 * Shares a single non-redirecting Ktor client derivation (when the supplied [HttpClient] has
 * `followRedirects = true`), an optional [RequestCoalescer], and a supervised coroutine scope
 * across fetches. Closing this loader (or calling [Factory.teardown]) releases only these internal
 * resources and **never** closes the caller-supplied [HttpClient].
 */
public class KtorUrlLoader
internal constructor(
    private val effectiveClient: HttpClient,
    private val config: KtorFetcherConfig,
    private val coalescer: RequestCoalescer?,
    private val loadScope: CoroutineScope,
    private val ownsDerivedClient: Boolean,
    private val ownsCoalescer: Boolean,
    private val ownsLoadScope: Boolean,
) : CoreModelLoader<CoreGlideUrl, BufferedSource>, AutoCloseable {
    /**
     * Creates a [KtorUrlLoader] backed by [httpClient] and [config].
     *
     * Call [close] when disposing of a standalone loader to release its internal coroutine scope,
     * [RequestCoalescer], and any derived non-redirecting client copy.
     */
    public constructor(
        httpClient: HttpClient,
        config: KtorFetcherConfig = KtorFetcherConfig(),
        coalescer: RequestCoalescer? = null,
    ) : this(
        effectiveClient = deriveNoRedirectClientIfNeeded(httpClient),
        config = config,
        coalescer =
            coalescer
                ?: if (config.coalesceRequests) {
                    RequestCoalescer(httpClient.coroutineContext.minusKey(Job))
                } else {
                    null
                },
        loadScope = CoroutineScope(SupervisorJob() + httpClient.coroutineContext.minusKey(Job)),
        ownsDerivedClient = needsNoRedirectDerivation(httpClient),
        ownsCoalescer = coalescer == null && config.coalesceRequests,
        ownsLoadScope = true,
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
                    effectiveClient = effectiveClient,
                    glideUrl = model,
                    config = config,
                    coalescer = coalescer,
                    ownsDerivedClient = false,
                    externalLoadScope = loadScope,
                ),
        )

    /**
     * Releases internal resources owned by this loader (internal [RequestCoalescer], supervisor
     * scope, and derived non-redirecting client if created). Never closes the caller's
     * [HttpClient]. Idempotent.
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
        if (ownsDerivedClient) {
            effectiveClient.close()
        }
    }

    /**
     * [CoreModelLoaderFactory] producing a shared [KtorUrlLoader] backed by [httpClient] and
     * [config].
     *
     * Calling [teardown] or [close] releases the internal [RequestCoalescer], supervisor scope, and
     * derived non-redirecting client without closing the caller's [HttpClient].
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
