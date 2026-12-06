package com.bumptech.glide.ktor

import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideCoreModule
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.HttpUrlStringModelLoader
import io.ktor.client.HttpClient
import okio.BufferedSource

/**
 * Installs Ktor-backed HTTP/HTTPS networking on this [GlideCore.Builder] without reflection.
 *
 * Replaces any default `CoreGlideUrl -> BufferedSource` loader (such as `HttpUrlConnection`,
 * `NSURLSession`, or browser `fetch()`) regardless of builder call order, ensures `http(s)://`
 * [String] URLs delegate through [HttpUrlStringModelLoader], and registers a
 * [GlideCore.registerShutdownHook] callback that tears down internal `:glide-ktor` resources on
 * [GlideCore.shutdown].
 *
 * The caller retains ownership of [httpClient] unless [KtorFetcherConfig.closeClientOnShutdown] is
 * explicitly set to `true`.
 */
public fun GlideCore.Builder.installKtor(
    httpClient: HttpClient,
    config: KtorFetcherConfig,
): GlideCore.Builder {
    val factory = KtorUrlLoader.Factory(httpClient = httpClient, config = config)
    registerModule(
        KtorShutdownGlideCoreModule(
            factory = factory,
            httpClient = httpClient,
            closeClientOnShutdown = config.closeClientOnShutdown,
        )
    )
    components {
        replace(CoreGlideUrl::class, BufferedSource::class, factory)
        ensureHttpUrlStringModelLoader()
    }
    return this
}

/**
 * Convenience overload for [installKtor] configuring common options directly.
 *
 * @param httpClient Caller-supplied Ktor [HttpClient].
 * @param stripSensitiveHeadersOnCrossOriginRedirects When `true` (default), strips credential and
 *   cookie headers across cross-origin redirects while preserving them on same-origin redirects.
 * @param coalesceRequests When `true` (default), deduplicates concurrent in-flight fetches for
 *   identical canonical URL + headers via [RequestCoalescer].
 * @param closeClientOnShutdown When `true`, closes [httpClient] when [GlideCore.shutdown] runs.
 *   Defaults to `false`.
 */
public fun GlideCore.Builder.installKtor(
    httpClient: HttpClient,
    stripSensitiveHeadersOnCrossOriginRedirects: Boolean = true,
    coalesceRequests: Boolean = true,
    closeClientOnShutdown: Boolean = false,
): GlideCore.Builder =
    installKtor(
        httpClient = httpClient,
        config =
            KtorFetcherConfig(
                stripSensitiveHeadersOnCrossOriginRedirects =
                    stripSensitiveHeadersOnCrossOriginRedirects,
                coalesceRequests = coalesceRequests,
                closeClientOnShutdown = closeClientOnShutdown,
            ),
    )

private fun CoreRegistry.ensureHttpUrlStringModelLoader() {
    val hasHttpStringLoader =
        try {
            getModelLoaders(PROBE_HTTP_URL).any { it is HttpUrlStringModelLoader }
        } catch (_: CoreRegistry.NoModelLoaderAvailableException) {
            false
        }
    if (!hasHttpStringLoader) {
        append(String::class, BufferedSource::class, HttpUrlStringModelLoader.Factory())
    }
}

private const val PROBE_HTTP_URL = "https://example.com"

private class KtorShutdownGlideCoreModule(
    private val factory: KtorUrlLoader.Factory,
    private val httpClient: HttpClient,
    private val closeClientOnShutdown: Boolean,
) : GlideCoreModule {
    override fun registerComponents(core: GlideCore, registry: CoreRegistry) {
        core.registerShutdownHook {
            factory.teardown()
            if (closeClientOnShutdown) {
                httpClient.close()
            }
        }
    }
}
