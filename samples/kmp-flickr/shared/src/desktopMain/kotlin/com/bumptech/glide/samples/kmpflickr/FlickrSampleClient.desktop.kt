package com.bumptech.glide.samples.kmpflickr

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.bumptech.glide.compose.resources.installComposeResources
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.load.engine.cache.defaultJvmCacheDir
import com.bumptech.glide.core.withJvmDefaults
import com.bumptech.glide.ktor.installKtor
import com.bumptech.glide.samples.kmpflickr.api.FlickrModelLoader
import com.bumptech.glide.samples.kmpflickr.api.FlickrPhoto
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import okio.BufferedSource
import okio.Path

actual fun createPlatformHttpClientEngine(): HttpClientEngine = CIO.create()

/** Desktop JVM [FlickrPlatformContext] with an optional custom [cacheDirectory]. */
class DesktopFlickrPlatformContext(val cacheDirectory: Path? = null) : FlickrPlatformContext

@Composable
actual fun rememberFlickrPlatformContext(): FlickrPlatformContext = remember {
    DesktopFlickrPlatformContext()
}

internal actual fun FlickrPlatformContext.isolatedForMode(
    isOfflineMode: Boolean
): FlickrPlatformContext {
    val desktopContext =
        requireNotNull(this as? DesktopFlickrPlatformContext) {
            "Expected DesktopFlickrPlatformContext on Desktop JVM, got $this"
        }
    val baseDir = desktopContext.cacheDirectory ?: defaultJvmCacheDir()
    val modeDirName = if (isOfflineMode) "offline" else "live"
    val isolatedDir = if (baseDir.name == modeDirName) baseDir else baseDir / modeDirName
    return DesktopFlickrPlatformContext(cacheDirectory = isolatedDir)
}

actual fun createFlickrGlideCore(
    platformContext: FlickrPlatformContext,
    httpClient: HttpClient,
    closeClientOnShutdown: Boolean,
): GlideCore {
    val desktopContext =
        requireNotNull(platformContext as? DesktopFlickrPlatformContext) {
            "Expected DesktopFlickrPlatformContext on Desktop JVM, got $platformContext"
        }
    return GlideCore.Builder()
        .withJvmDefaults(cacheDirectory = desktopContext.cacheDirectory)
        .installKtor(httpClient = httpClient, closeClientOnShutdown = closeClientOnShutdown)
        .installComposeResources()
        .components {
            append(FlickrPhoto::class, BufferedSource::class, FlickrModelLoader.Factory())
        }
        .build()
}
