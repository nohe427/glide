package com.bumptech.glide.samples.kmpflickr

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.bumptech.glide.compose.resources.installComposeResources
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.withAndroidDefaults
import com.bumptech.glide.ktor.installKtor
import com.bumptech.glide.samples.kmpflickr.api.FlickrModelLoader
import com.bumptech.glide.samples.kmpflickr.api.FlickrPhoto
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import okio.BufferedSource

internal fun createAndroidLiveHttpClientEngine(
    delegate: HttpClientEngine = CIO.create()
): HttpClientEngine = delegate.requireHttpsEngine()

actual fun createPlatformHttpClientEngine(): HttpClientEngine = createAndroidLiveHttpClientEngine()

/** Android [FlickrPlatformContext] wrapping an application [Context] and disk cache directory. */
class AndroidFlickrPlatformContext(
    val context: Context,
    val diskCacheDirectoryName: String = DEFAULT_FLICKR_DISK_CACHE_DIR,
) : FlickrPlatformContext

@Composable
actual fun rememberFlickrPlatformContext(): FlickrPlatformContext {
    val context = LocalContext.current
    return remember(context) { AndroidFlickrPlatformContext(context.applicationContext ?: context) }
}

internal actual fun FlickrPlatformContext.isolatedForMode(
    isOfflineMode: Boolean
): FlickrPlatformContext {
    val androidContext =
        requireNotNull(this as? AndroidFlickrPlatformContext) {
            "Expected AndroidFlickrPlatformContext on Android, got $this"
        }
    val suffix = if (isOfflineMode) "_offline" else "_live"
    val baseName = androidContext.diskCacheDirectoryName
    val isolatedName = if (baseName.endsWith(suffix)) baseName else "$baseName$suffix"
    return AndroidFlickrPlatformContext(
        context = androidContext.context,
        diskCacheDirectoryName = isolatedName,
    )
}

actual fun createFlickrGlideCore(
    platformContext: FlickrPlatformContext,
    httpClient: HttpClient,
    closeClientOnShutdown: Boolean,
): GlideCore {
    val androidContext =
        requireNotNull(platformContext as? AndroidFlickrPlatformContext) {
            "Expected AndroidFlickrPlatformContext on Android, got $platformContext"
        }
    return GlideCore.Builder()
        .withAndroidDefaults(
            context = androidContext.context,
            diskCacheDirectoryName = androidContext.diskCacheDirectoryName,
        )
        .installKtor(httpClient = httpClient, closeClientOnShutdown = closeClientOnShutdown)
        .installComposeResources(androidContext.context)
        .components {
            append(FlickrPhoto::class, BufferedSource::class, FlickrModelLoader.Factory())
        }
        .build()
}

private const val DEFAULT_FLICKR_DISK_CACHE_DIR = "kmp_flickr_disk_cache"
