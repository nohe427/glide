package com.bumptech.glide.parity

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.engine.cache.NoOpDiskCache
import com.bumptech.glide.core.withAndroidDefaults
import com.bumptech.glide.ktor.installKtor
import io.ktor.client.HttpClient
import okio.BufferedSource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class) internal actual abstract class PlatformParityTestBase

internal actual object ParityPlatformHarness {
    actual val platform: ParityPlatform = ParityPlatform.ANDROID

    actual val usesPowerOfTwoSubsampling: Boolean = false

    actual fun createGlideCore(
        memoryCacheBytes: Long,
        arrayPoolBytes: Int,
        httpClient: HttpClient?,
    ): GlideCore {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val builder =
            GlideCore.Builder()
                .withAndroidDefaults(
                    context = context,
                    diskCacheDirectoryName = "parity_disk_cache_${System.nanoTime()}",
                    registerMemoryPressureBridge = false,
                )
                .memoryCache(LruCoreMemoryCache(memoryCacheBytes))
                .arrayPool(CoreLruArrayPool(arrayPoolBytes))
                .diskCache(NoOpDiskCache())
                .components {
                    append(
                        ParityBytePayload::class,
                        BufferedSource::class,
                        ParityBytePayloadModelLoader.Factory(),
                    )
                }
        if (httpClient != null) {
            builder.installKtor(httpClient)
        }
        return builder.build()
    }

    actual fun extractRgbaPixels(image: PlatformImage): DecodedRgbaImage {
        val bitmapImage =
            requireNotNull(image as? AndroidPlatformImage.BitmapImage) {
                "Expected AndroidPlatformImage.BitmapImage but got ${image::class}"
            }
        val bitmap = bitmapImage.bitmap
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        return DecodedRgbaImage(width = width, height = height, argbPixels = pixels)
    }
}
