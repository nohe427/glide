package com.bumptech.glide.samples.kmpsvg

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.bumptech.glide.compose.resources.installComposeResources
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.withJvmDefaults
import com.bumptech.glide.ktor.installKtor
import com.bumptech.glide.samples.kmpsvg.svg.registerSvgComponents
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import okio.Path

actual fun createPlatformHttpClientEngine(): HttpClientEngine = CIO.create()

actual fun createPlatformHttpClient(): HttpClient = HttpClient(CIO)

/**
 * Desktop JVM [SvgPlatformContext] optionally specifying an isolated disk cache [cacheDirectory].
 */
class DesktopSvgPlatformContext(val cacheDirectory: Path? = null) : SvgPlatformContext

@Composable
actual fun rememberSvgPlatformContext(): SvgPlatformContext = remember {
    DesktopSvgPlatformContext()
}

actual fun createSvgGlideCore(
    platformContext: SvgPlatformContext,
    httpClient: HttpClient,
    closeClientOnShutdown: Boolean,
): GlideCore {
    val desktopContext =
        requireNotNull(platformContext as? DesktopSvgPlatformContext) {
            "Expected DesktopSvgPlatformContext on Desktop JVM, got $platformContext"
        }
    return GlideCore.Builder()
        .withJvmDefaults(cacheDirectory = desktopContext.cacheDirectory)
        .installKtor(httpClient = httpClient, closeClientOnShutdown = closeClientOnShutdown)
        .installComposeResources()
        .components { registerSvgComponents() }
        .build()
}
