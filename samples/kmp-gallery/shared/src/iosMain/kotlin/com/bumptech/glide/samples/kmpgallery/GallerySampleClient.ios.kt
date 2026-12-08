package com.bumptech.glide.samples.kmpgallery

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.bumptech.glide.compose.resources.installComposeResources
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.withAppleDefaults
import com.bumptech.glide.ktor.installKtor
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import okio.Path

actual fun createPlatformHttpClient(tracker: GalleryRequestTracker?): HttpClient =
    HttpClient(Darwin).withGalleryRequestTracker(tracker)

class IosGalleryPlatformContext(val cacheDirectory: Path? = null) : GalleryPlatformContext

@Composable
actual fun rememberGalleryPlatformContext(): GalleryPlatformContext = remember {
    IosGalleryPlatformContext()
}

actual fun createSampleGlideCore(
    platformContext: GalleryPlatformContext,
    httpClient: HttpClient,
    closeClientOnShutdown: Boolean,
): GlideCore {
    val iosContext =
        requireNotNull(platformContext as? IosGalleryPlatformContext) {
            "Expected IosGalleryPlatformContext on iOS, got $platformContext"
        }
    return GlideCore.Builder()
        .withAppleDefaults(cacheDirectory = iosContext.cacheDirectory)
        .installKtor(httpClient = httpClient, closeClientOnShutdown = closeClientOnShutdown)
        .installComposeResources()
        .build()
}
