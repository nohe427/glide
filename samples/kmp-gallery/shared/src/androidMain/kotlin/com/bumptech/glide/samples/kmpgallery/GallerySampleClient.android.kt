package com.bumptech.glide.samples.kmpgallery

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.bumptech.glide.compose.resources.installComposeResources
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.withAndroidDefaults
import com.bumptech.glide.ktor.installKtor
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO

actual fun createPlatformHttpClient(tracker: GalleryRequestTracker?): HttpClient =
    HttpClient(CIO).withGalleryRequestTracker(tracker)

class AndroidGalleryPlatformContext(
    val context: Context,
    val diskCacheDirectoryName: String = DEFAULT_SAMPLE_DISK_CACHE_DIR,
) : GalleryPlatformContext

@Composable
actual fun rememberGalleryPlatformContext(): GalleryPlatformContext {
    val context = LocalContext.current
    return remember(context) {
        AndroidGalleryPlatformContext(context.applicationContext ?: context)
    }
}

actual fun createSampleGlideCore(
    platformContext: GalleryPlatformContext,
    httpClient: HttpClient,
    closeClientOnShutdown: Boolean,
): GlideCore {
    val androidContext =
        requireNotNull(platformContext as? AndroidGalleryPlatformContext) {
            "Expected AndroidGalleryPlatformContext on Android, got $platformContext"
        }
    return GlideCore.Builder()
        .withAndroidDefaults(
            context = androidContext.context,
            diskCacheDirectoryName = androidContext.diskCacheDirectoryName,
        )
        .installKtor(httpClient = httpClient, closeClientOnShutdown = closeClientOnShutdown)
        .installComposeResources(androidContext.context)
        .build()
}

private const val DEFAULT_SAMPLE_DISK_CACHE_DIR = "kmp_gallery_disk_cache"
