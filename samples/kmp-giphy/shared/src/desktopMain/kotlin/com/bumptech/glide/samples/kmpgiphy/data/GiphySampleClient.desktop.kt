@file:Suppress("MatchingDeclarationName")

package com.bumptech.glide.samples.kmpgiphy.data

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.bumptech.glide.compose.resources.installComposeResources
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.withJvmDefaults
import com.bumptech.glide.ktor.installKtor
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import okio.FileSystem
import okio.Path

/** Desktop JVM [GiphyPlatformContext] with optional custom disk [cacheDirectory]. */
class DesktopGiphyPlatformContext(val cacheDirectory: Path? = null) : GiphyPlatformContext

@Composable
actual fun rememberGiphyPlatformContext(): GiphyPlatformContext = remember {
    DesktopGiphyPlatformContext()
}

actual fun createPlatformHttpClientEngine(): HttpClientEngine = CIO.create()

actual fun createPlatformHttpClient(): HttpClient = HttpClient(createPlatformHttpClientEngine())

actual fun createGiphyGlideCore(
    platformContext: GiphyPlatformContext,
    httpClient: HttpClient,
    closeClientOnShutdown: Boolean,
): GlideCore {
    val desktopContext =
        requireNotNull(platformContext as? DesktopGiphyPlatformContext) {
            "Expected DesktopGiphyPlatformContext on Desktop JVM, got $platformContext"
        }
    return GlideCore.Builder()
        .withJvmDefaults(cacheDirectory = desktopContext.cacheDirectory)
        .installKtor(httpClient = httpClient, closeClientOnShutdown = closeClientOnShutdown)
        .installComposeResources()
        .registerModule(GiphyGlideModule)
        .build()
}

internal actual fun platformFileSystem(): FileSystem = FileSystem.SYSTEM
