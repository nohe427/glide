package com.bumptech.glide.samples.kmpsvg

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.bumptech.glide.compose.resources.installComposeResources
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.withAndroidDefaults
import com.bumptech.glide.ktor.installKtor
import com.bumptech.glide.samples.kmpsvg.svg.registerSvgComponents
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO

internal fun createAndroidLiveHttpClientEngine(
    delegate: HttpClientEngine = CIO.create()
): HttpClientEngine = delegate.requireHttpsEngine()

actual fun createPlatformHttpClientEngine(): HttpClientEngine = createAndroidLiveHttpClientEngine()

actual fun createPlatformHttpClient(): HttpClient = HttpClient(createPlatformHttpClientEngine())

/** Android [SvgPlatformContext] providing an application [Context] and disk cache directory. */
class AndroidSvgPlatformContext(
    val context: Context,
    val diskCacheDirectoryName: String = DEFAULT_SVG_DISK_CACHE_DIR,
) : SvgPlatformContext

@Composable
actual fun rememberSvgPlatformContext(): SvgPlatformContext {
    val context = LocalContext.current
    return remember(context) { AndroidSvgPlatformContext(context.applicationContext ?: context) }
}

actual fun createSvgGlideCore(
    platformContext: SvgPlatformContext,
    httpClient: HttpClient,
    closeClientOnShutdown: Boolean,
): GlideCore {
    val androidContext =
        requireNotNull(platformContext as? AndroidSvgPlatformContext) {
            "Expected AndroidSvgPlatformContext on Android, got $platformContext"
        }
    return GlideCore.Builder()
        .withAndroidDefaults(
            context = androidContext.context,
            diskCacheDirectoryName = androidContext.diskCacheDirectoryName,
        )
        .installKtor(httpClient = httpClient, closeClientOnShutdown = closeClientOnShutdown)
        .installComposeResources(androidContext.context)
        .components { registerSvgComponents() }
        .build()
}

private const val DEFAULT_SVG_DISK_CACHE_DIR = "kmp_svg_disk_cache"
