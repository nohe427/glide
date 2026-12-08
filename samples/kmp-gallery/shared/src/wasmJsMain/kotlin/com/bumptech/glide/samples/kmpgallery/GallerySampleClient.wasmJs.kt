package com.bumptech.glide.samples.kmpgallery

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.bumptech.glide.compose.resources.installComposeResources
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.load.engine.cache.DEFAULT_WASM_DISK_CACHE_NAME
import com.bumptech.glide.core.load.engine.cache.NoOpDiskCache
import com.bumptech.glide.core.withWasmDefaults
import com.bumptech.glide.ktor.installKtor
import io.ktor.client.HttpClient
import io.ktor.client.engine.js.Js

/**
 * Creates a live browser Fetch-backed Ktor [HttpClient] using Ktor's `Js` engine on WasmJs,
 * optionally wiring [tracker] into Ktor's `HttpSend` pipeline.
 */
actual fun createPlatformHttpClient(tracker: GalleryRequestTracker?): HttpClient =
    HttpClient(Js).withGalleryRequestTracker(tracker)

/** Returns an isolated browser `CacheStorage` bucket name scoped to [modeName]. */
fun wasmCacheNameForMode(
    modeName: String,
    cacheNamePrefix: String = DEFAULT_WASM_DISK_CACHE_NAME,
): String = "$cacheNamePrefix-$modeName"

/**
 * [GalleryPlatformContext] for WasmJs configuring browser `CacheStorage` bucket [cacheName] and
 * whether persistent disk caching is enabled via [useDiskCache].
 */
class WasmGalleryPlatformContext(
    val cacheName: String = DEFAULT_WASM_DISK_CACHE_NAME,
    val useDiskCache: Boolean = true,
) : GalleryPlatformContext

@Composable
actual fun rememberGalleryPlatformContext(): GalleryPlatformContext = remember {
    WasmGalleryPlatformContext()
}

actual fun createSampleGlideCore(
    platformContext: GalleryPlatformContext,
    httpClient: HttpClient,
    closeClientOnShutdown: Boolean,
): GlideCore {
    val wasmContext =
        requireNotNull(platformContext as? WasmGalleryPlatformContext) {
            "Expected WasmGalleryPlatformContext on WasmJs, got $platformContext"
        }
    val builder = GlideCore.Builder().withWasmDefaults(cacheName = wasmContext.cacheName)
    if (!wasmContext.useDiskCache) {
        builder.diskCache(NoOpDiskCache())
    }
    return builder
        .installKtor(httpClient = httpClient, closeClientOnShutdown = closeClientOnShutdown)
        .installComposeResources()
        .build()
}
