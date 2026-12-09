@file:Suppress("MatchingDeclarationName")

package com.bumptech.glide.samples.kmpgiphy.data

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.bumptech.glide.compose.resources.installComposeResources
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.withAndroidDefaults
import com.bumptech.glide.ktor.installKtor
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import okio.FileSystem

/** Android [GiphyPlatformContext] holding application [context] and [diskCacheDirectoryName]. */
class AndroidGiphyPlatformContext(
    val context: Context,
    val diskCacheDirectoryName: String = DEFAULT_GIPHY_DISK_CACHE_DIR,
) : GiphyPlatformContext

@Composable
actual fun rememberGiphyPlatformContext(): GiphyPlatformContext {
    val context = LocalContext.current
    return remember(context) { AndroidGiphyPlatformContext(context.applicationContext ?: context) }
}

internal fun createAndroidLiveHttpClientEngine(
    delegate: HttpClientEngine = CIO.create()
): HttpClientEngine = delegate.requireHttpsEngine()

actual fun createPlatformHttpClientEngine(): HttpClientEngine = createAndroidLiveHttpClientEngine()

actual fun createPlatformHttpClient(): HttpClient = HttpClient(createPlatformHttpClientEngine())

actual fun createGiphyGlideCore(
    platformContext: GiphyPlatformContext,
    httpClient: HttpClient,
    closeClientOnShutdown: Boolean,
): GlideCore {
    val androidContext =
        requireNotNull(platformContext as? AndroidGiphyPlatformContext) {
            "Expected AndroidGiphyPlatformContext on Android, got $platformContext"
        }
    return GlideCore.Builder()
        .withAndroidDefaults(
            context = androidContext.context,
            diskCacheDirectoryName = androidContext.diskCacheDirectoryName,
        )
        .installKtor(httpClient = httpClient, closeClientOnShutdown = closeClientOnShutdown)
        .installComposeResources(androidContext.context)
        .registerModule(GiphyGlideModule)
        .build()
}

internal actual fun platformFileSystem(): FileSystem = FileSystem.SYSTEM

private const val DEFAULT_GIPHY_DISK_CACHE_DIR = "kmp_giphy_disk_cache"
