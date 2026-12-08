package com.bumptech.glide.parity

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.withAndroidDefaults
import com.bumptech.glide.ktor.installKtor
import io.ktor.client.HttpClient
import java.io.File
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicInteger
import okio.BufferedSource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class) internal actual abstract class PlatformParityTestBase

internal actual object ParityPlatformHarness {
    actual val platform: ParityPlatform = ParityPlatform.ANDROID

    actual val usesPowerOfTwoSubsampling: Boolean = false

    actual val expectsRealDiskCache: Boolean = true

    private val cacheDirCounter = AtomicInteger(0)
    private val cacheDirLock = Any()
    private val isolatedCacheDirs = IdentityHashMap<GlideCore, File>()

    actual fun createGlideCore(
        memoryCacheBytes: Long?,
        arrayPoolBytes: Int?,
        httpClient: HttpClient?,
    ): GlideCore {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appContext = context.applicationContext ?: context
        val dirName = "parity_disk_cache_${cacheDirCounter.incrementAndGet()}_${System.nanoTime()}"
        val builder =
            GlideCore.Builder()
                .withAndroidDefaults(context = context, diskCacheDirectoryName = dirName)
                .components {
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
            synchronized(cacheDirLock) {
                isolatedCacheDirs[core] = File(appContext.cacheDir, dirName)
            }
        }
    }

    actual fun createProductionDefaultsGlideCore(): GlideCore {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return GlideCore.Builder().withAndroidDefaults(context).build()
    }

    actual fun shutdown(glideCore: GlideCore) {
        val cacheDir = synchronized(cacheDirLock) { isolatedCacheDirs.remove(glideCore) }
        try {
            glideCore.shutdown()
        } finally {
            cacheDir?.let(::deleteTempCacheDirWithRetry)
        }
    }

    actual fun extractRgbaPixels(image: PlatformImage): DecodedRgbaImage {
        val androidImage =
            requireNotNull(image as? AndroidPlatformImage) {
                "Expected AndroidPlatformImage but got ${image::class}"
            }
        return when (androidImage) {
            is AndroidPlatformImage.BitmapImage -> extractBitmapPixels(androidImage.bitmap)
            is AndroidPlatformImage.DrawableImage -> extractDrawablePixels(androidImage.drawable)
        }
    }

    private fun extractBitmapPixels(bitmap: Bitmap): DecodedRgbaImage {
        val softwareCopy =
            if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    bitmap.config == Bitmap.Config.HARDWARE
            ) {
                bitmap.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                null
            }
        val source = softwareCopy ?: bitmap
        try {
            val width = source.width
            val height = source.height
            val pixels = IntArray(width * height)
            source.getPixels(pixels, 0, width, 0, 0, width, height)
            return DecodedRgbaImage(width = width, height = height, argbPixels = pixels)
        } finally {
            softwareCopy?.recycle()
        }
    }

    private fun extractDrawablePixels(drawable: Drawable): DecodedRgbaImage {
        if (drawable is BitmapDrawable) {
            drawable.bitmap?.let { bitmap ->
                return extractBitmapPixels(bitmap)
            }
        }
        val width =
            if (drawable.intrinsicWidth > 0) {
                drawable.intrinsicWidth
            } else {
                drawable.bounds.width()
            }
        val height =
            if (drawable.intrinsicHeight > 0) {
                drawable.intrinsicHeight
            } else {
                drawable.bounds.height()
            }
        require(width > 0 && height > 0) {
            "Expected positive drawable bounds/intrinsic dimensions for ${drawable::class}, " +
                "got ${width}x$height"
        }
        val previousBounds = Rect(drawable.bounds)
        val rendered = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            drawable.setBounds(0, 0, width, height)
            drawable.draw(Canvas(rendered))
            return extractBitmapPixels(rendered)
        } finally {
            drawable.bounds = previousBounds
            rendered.recycle()
        }
    }
}
