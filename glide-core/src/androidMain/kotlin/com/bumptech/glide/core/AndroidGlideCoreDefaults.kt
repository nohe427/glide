package com.bumptech.glide.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import com.bumptech.glide.core.gifdecoder.AndroidGifBitmapBridge
import com.bumptech.glide.core.gifdecoder.CoreGifDrawable
import com.bumptech.glide.core.gifdecoder.registerDefaultAnimatedGifDecoders
import com.bumptech.glide.core.load.BufferedSourceEncoder
import com.bumptech.glide.core.load.ByteArrayEncoder
import com.bumptech.glide.core.load.engine.AndroidDecodePolicyHook
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.engine.cache.AndroidMemorySizeCalculator
import com.bumptech.glide.core.load.engine.cache.DEFAULT_ANDROID_DISK_CACHE_DIR
import com.bumptech.glide.core.load.engine.cache.DEFAULT_ANDROID_DISK_CACHE_SIZE
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.engine.cache.createAndroidDiskCache
import com.bumptech.glide.core.load.model.CoreDataUrlModelLoader
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.ExistingFilePathModelLoader
import com.bumptech.glide.core.load.model.HttpUrlConnectionModelLoader
import com.bumptech.glide.core.load.model.HttpUrlStringModelLoader
import com.bumptech.glide.core.load.registerDefaultByteArrayComponents
import com.bumptech.glide.core.load.resource.bitmap.AndroidBufferedSourceBitmapDecoder
import com.bumptech.glide.core.load.resource.bitmap.AndroidByteArrayBitmapDecoder
import com.bumptech.glide.core.load.resource.bitmap.AndroidPathBitmapDecoder
import com.bumptech.glide.core.load.resource.bitmap.AndroidPlatformImageEncoder
import com.bumptech.glide.core.load.resource.bitmap.AndroidPlatformImageToBitmapTranscoder
import com.bumptech.glide.core.load.resource.bitmap.AndroidPlatformImageToDrawableTranscoder
import com.bumptech.glide.core.load.resource.bitmap.CoreDefaultImageHeaderParser
import okio.BufferedSource
import okio.FileSystem
import okio.Path

/**
 * Configures this [GlideCore.Builder] with reflection-free Android defaults:
 * - Bounded [LruCoreMemoryCache] and [CoreLruArrayPool] sized via [AndroidMemorySizeCalculator]
 *   from `ActivityManager.memoryClass`, `isLowRamDevice`, and display dimensions.
 * - [AndroidDecodePolicyHook] for API 26+ hardware bitmap configuration, transformation bypass, and
 *   scoped OS thread priority overrides.
 * - Filesystem-backed [createAndroidDiskCache] over `okio.FileSystem.SYSTEM` exposing zero-copy
 *   `Snapshot.filePath`.
 * - [CoreDefaultImageHeaderParser] for format, EXIF orientation, and JPEG MPF sniffing.
 * - [HttpUrlConnectionModelLoader] (`CoreGlideUrl` & `http(s)://` `String`),
 *   [CoreDataUrlModelLoader] (`data:image/...;base64,...`), and [ExistingFilePathModelLoader]
 *   (zero-copy disk cache file fast path).
 * - [BufferedSourceEncoder] & [ByteArrayEncoder] source encoders for disk caching.
 * - [AndroidPathBitmapDecoder], [AndroidBufferedSourceBitmapDecoder], and
 *   [AndroidByteArrayBitmapDecoder] plus transcoders to [Bitmap] and [Drawable].
 * - Optional [AndroidMemoryPressureBridge] registered on `context.applicationContext` and
 *   automatically unregistered on [GlideCore.shutdown].
 *
 * Chaining subsequent builder calls (such as [GlideCore.Builder.diskCache],
 * [GlideCore.Builder.memoryCache], [GlideCore.Builder.arrayPool], or
 * [GlideCore.Builder.decodePolicyHook]) after [withAndroidDefaults] overrides the defaults cleanly.
 */
public fun GlideCore.Builder.withAndroidDefaults(
    context: Context,
    diskCacheDirectoryName: String = DEFAULT_ANDROID_DISK_CACHE_DIR,
    diskCacheMaxSize: Long = DEFAULT_ANDROID_DISK_CACHE_SIZE,
    registerMemoryPressureBridge: Boolean = true,
): GlideCore.Builder {
    val appContext = context.applicationContext ?: context
    val memorySizeCalculator = AndroidMemorySizeCalculator.fromContext(appContext)
    memoryCache(LruCoreMemoryCache(memorySizeCalculator.memoryCacheSize))
    arrayPool(CoreLruArrayPool(memorySizeCalculator.arrayPoolSize))
    decodePolicyHook(AndroidDecodePolicyHook())
    diskCache(
        createAndroidDiskCache(
            context = appContext,
            directoryName = diskCacheDirectoryName,
            maxSize = diskCacheMaxSize,
        )
    )
    registerModule(
        AndroidDefaultsGlideCoreModule(
            appContext = appContext,
            registerMemoryPressureBridge = registerMemoryPressureBridge,
        )
    )
    return this
}

private class AndroidDefaultsGlideCoreModule(
    private val appContext: Context,
    private val registerMemoryPressureBridge: Boolean,
) : GlideCoreModule {
    override fun registerComponents(core: GlideCore, registry: CoreRegistry) {
        val headerParsersProvider = { registry.getImageHeaderParsers() }

        registry.register(CoreDefaultImageHeaderParser())

        registry.append(
            CoreGlideUrl::class,
            BufferedSource::class,
            HttpUrlConnectionModelLoader.Factory(),
        )
        registry.append(String::class, BufferedSource::class, HttpUrlStringModelLoader.Factory())
        registry.append(String::class, ByteArray::class, CoreDataUrlModelLoader.Factory())
        registry.append(Path::class, Path::class, ExistingFilePathModelLoader.Factory())

        registry.append(BufferedSource::class, BufferedSourceEncoder())
        registry.append(ByteArray::class, ByteArrayEncoder())
        registry.append(AndroidPlatformImage::class, AndroidPlatformImageEncoder())

        registry.registerDefaultByteArrayComponents(FileSystem.SYSTEM)
        registry.registerDefaultAnimatedGifDecoders(
            resourceClass = AndroidPlatformImage::class,
            headerParsersProvider = headerParsersProvider,
            arrayPool = core.arrayPool,
            fileSystem = FileSystem.SYSTEM,
            resourceBuilder = ::createAnimatedAndroidGifResource,
        )

        registry.append(
            CoreRegistry.BUCKET_BITMAP,
            Path::class,
            AndroidPlatformImage::class,
            AndroidPathBitmapDecoder(headerParsersProvider, core.arrayPool),
        )
        registry.append(
            CoreRegistry.BUCKET_BITMAP,
            BufferedSource::class,
            AndroidPlatformImage::class,
            AndroidBufferedSourceBitmapDecoder(headerParsersProvider, core.arrayPool),
        )
        registry.append(
            CoreRegistry.BUCKET_BITMAP,
            ByteArray::class,
            AndroidPlatformImage::class,
            AndroidByteArrayBitmapDecoder(headerParsersProvider, core.arrayPool),
        )

        registry.register(
            AndroidPlatformImage::class,
            Bitmap::class,
            AndroidPlatformImageToBitmapTranscoder(),
        )
        registry.register(
            AndroidPlatformImage::class,
            Drawable::class,
            AndroidPlatformImageToDrawableTranscoder(appContext.resources),
        )

        if (registerMemoryPressureBridge) {
            val bridge = AndroidMemoryPressureBridge.attach(appContext, core)
            core.registerShutdownHook { bridge.unregister(appContext) }
        }
    }

    private fun createAnimatedAndroidGifResource(
        decoded: com.bumptech.glide.core.gifdecoder.DecodedGifFirstFrame
    ): AndroidPlatformImageResource {
        val firstFrame = AndroidGifBitmapBridge.toBitmap(decoded.firstFrame)
        return if (decoded.header.frameCount <= 1) {
            decoded.decoder.clear()
            AndroidPlatformImageResource(AndroidPlatformImage.BitmapImage(firstFrame))
        } else {
            val drawable = CoreGifDrawable(decoded, firstFrame)
            AndroidPlatformImageResource(AndroidPlatformImage.DrawableImage(drawable)) { image ->
                ((image as? AndroidPlatformImage.DrawableImage)?.drawable as? CoreGifDrawable)
                    ?.recycle()
            }
        }
    }
}
