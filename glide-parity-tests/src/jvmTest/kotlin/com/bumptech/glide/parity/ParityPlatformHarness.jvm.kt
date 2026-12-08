package com.bumptech.glide.parity

import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.JvmPlatformImage
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.withJvmDefaults
import com.bumptech.glide.ktor.installKtor
import io.ktor.client.HttpClient
import java.io.File
import java.nio.file.Files
import java.util.IdentityHashMap
import okio.BufferedSource
import okio.Path.Companion.toOkioPath

internal actual abstract class PlatformParityTestBase

internal actual object ParityPlatformHarness {
    actual val platform: ParityPlatform = ParityPlatform.JVM

    actual val usesPowerOfTwoSubsampling: Boolean = false

    actual val expectsRealDiskCache: Boolean = true

    private val cacheDirLock = Any()
    private val isolatedCacheDirs = IdentityHashMap<GlideCore, File>()

    actual fun createGlideCore(
        memoryCacheBytes: Long?,
        arrayPoolBytes: Int?,
        httpClient: HttpClient?,
    ): GlideCore {
        val tempDir = Files.createTempDirectory("glide-parity-jvm-cache-").toFile()
        val builder =
            GlideCore.Builder().withJvmDefaults(cacheDirectory = tempDir.toOkioPath()).components {
                append(
                    ParityBytePayload::class,
                    BufferedSource::class,
                    ParityBytePayloadModelLoader.Factory(),
                )
            }
        if (memoryCacheBytes != null) {
            builder.memoryCache(LruCoreMemoryCache(memoryCacheBytes))
        }
        if (arrayPoolBytes != null) {
            builder.arrayPool(CoreLruArrayPool(arrayPoolBytes))
        }
        if (httpClient != null) {
            builder.installKtor(httpClient)
        }
        return builder.build().also { core ->
            synchronized(cacheDirLock) { isolatedCacheDirs[core] = tempDir }
        }
    }

    actual fun createProductionDefaultsGlideCore(): GlideCore =
        GlideCore.Builder().withJvmDefaults().build()

    actual fun shutdown(glideCore: GlideCore) {
        val cacheDir = synchronized(cacheDirLock) { isolatedCacheDirs.remove(glideCore) }
        try {
            glideCore.shutdown()
        } finally {
            cacheDir?.let(::deleteTempCacheDirWithRetry)
        }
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
