package com.bumptech.glide.samples.kmpgallery

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.bumptech.glide.compose.resources.installComposeResources
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.withJvmDefaults
import com.bumptech.glide.ktor.installKtor
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import okio.Path

actual fun createPlatformHttpClient(tracker: GalleryRequestTracker?): HttpClient =
    HttpClient(CIO).withGalleryRequestTracker(tracker)

class DesktopGalleryPlatformContext(val cacheDirectory: Path? = null) : GalleryPlatformContext

@Composable
actual fun rememberGalleryPlatformContext(): GalleryPlatformContext = remember {
    DesktopGalleryPlatformContext()
}

actual fun createSampleGlideCore(
    platformContext: GalleryPlatformContext,
    httpClient: HttpClient,
    closeClientOnShutdown: Boolean,
): GlideCore {
    val desktopContext =
        requireNotNull(platformContext as? DesktopGalleryPlatformContext) {
            "Expected DesktopGalleryPlatformContext on Desktop JVM, got $platformContext"
        }
    return GlideCore.Builder()
        .withJvmDefaults(cacheDirectory = desktopContext.cacheDirectory)
        .installKtor(httpClient = httpClient, closeClientOnShutdown = closeClientOnShutdown)
        .installComposeResources()
        .build()
}
