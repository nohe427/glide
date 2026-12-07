package com.bumptech.glide.parity

import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.JvmPlatformImage
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.engine.cache.NoOpDiskCache
import com.bumptech.glide.core.withJvmDefaults
import com.bumptech.glide.ktor.installKtor
import io.ktor.client.HttpClient
import okio.BufferedSource

internal actual abstract class PlatformParityTestBase

internal actual object ParityPlatformHarness {
    actual val platform: ParityPlatform = ParityPlatform.JVM

    actual val usesPowerOfTwoSubsampling: Boolean = false

    actual fun createGlideCore(
        memoryCacheBytes: Long,
        arrayPoolBytes: Int,
        httpClient: HttpClient?,
    ): GlideCore {
        val builder =
            GlideCore.Builder()
                .withJvmDefaults()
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
        val jvmImage =
            requireNotNull(image as? JvmPlatformImage) {
                "Expected JvmPlatformImage but got ${image::class}"
            }
        val buffered = jvmImage.toBufferedImage()
        val width = buffered.width
        val height = buffered.height
        val pixels = IntArray(width * height)
        buffered.getRGB(0, 0, width, height, pixels, 0, width)
        return DecodedRgbaImage(width = width, height = height, argbPixels = pixels)
    }
}
