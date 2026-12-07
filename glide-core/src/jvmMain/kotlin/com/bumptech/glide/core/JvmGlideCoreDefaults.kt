package com.bumptech.glide.core

import com.bumptech.glide.core.gifdecoder.GifAnimationPayload
import com.bumptech.glide.core.gifdecoder.JvmGifImageAdapter
import com.bumptech.glide.core.gifdecoder.registerDefaultAnimatedGifDecoders
import com.bumptech.glide.core.load.BufferedSourceEncoder
import com.bumptech.glide.core.load.ByteArrayEncoder
import com.bumptech.glide.core.load.engine.JvmMainFrameScheduler
import com.bumptech.glide.core.load.engine.MainFrameScheduler
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.engine.cache.DEFAULT_JVM_DISK_CACHE_SIZE
import com.bumptech.glide.core.load.engine.cache.JvmMemorySizeCalculator
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.engine.cache.createJvmDiskCache
import com.bumptech.glide.core.load.engine.cache.defaultJvmCacheDir
import com.bumptech.glide.core.load.model.CoreDataUrlModelLoader
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.ExistingFilePathModelLoader
import com.bumptech.glide.core.load.model.HttpUrlConnectionModelLoader
import com.bumptech.glide.core.load.model.HttpUrlStringModelLoader
import com.bumptech.glide.core.load.registerDefaultByteArrayComponents
import com.bumptech.glide.core.load.resource.bitmap.CoreDefaultImageHeaderParser
import com.bumptech.glide.core.load.resource.bitmap.ImageIoByteArrayDecoder
import com.bumptech.glide.core.load.resource.bitmap.ImageIoPathDecoder
import com.bumptech.glide.core.load.resource.bitmap.ImageIoResourceDecoder
import com.bumptech.glide.core.load.resource.bitmap.JvmPlatformImageEncoder
import java.awt.image.BufferedImage
import okio.BufferedSource
import okio.FileSystem
import okio.Path

/**
 * Configures this [GlideCore.Builder] with reflection-free, headless-safe JVM defaults:
 * - Bounded [LruCoreMemoryCache] and [CoreLruArrayPool] sized by [memorySizeCalculator].
 * - Filesystem-backed [createJvmDiskCache] over `okio.FileSystem.SYSTEM` exposing zero-copy
 *   `Snapshot.filePath` (defaulting to [defaultJvmCacheDir]).
 * - Non-AWT [JvmMainFrameScheduler] (customizable via [mainFrameScheduler]).
 * - [CoreDefaultImageHeaderParser] for format, EXIF orientation, and JPEG MPF sniffing.
 * - [HttpUrlConnectionModelLoader] (`CoreGlideUrl` & `http(s)://` `String`),
 *   [CoreDataUrlModelLoader] (`data:image/...;base64,...`), and [ExistingFilePathModelLoader]
 *   (zero-copy disk cache file fast path).
 * - [BufferedSourceEncoder] & [ByteArrayEncoder] source encoders for disk caching.
 * - [ImageIoPathDecoder], [ImageIoResourceDecoder], and [ImageIoByteArrayDecoder] plus
 *   [JvmPlatformImageToBufferedImageTranscoder] so callers can request either [JvmPlatformImage] or
 *   [BufferedImage].
 *
 * Chaining subsequent builder calls (such as [GlideCore.Builder.diskCache],
 * [GlideCore.Builder.memoryCache], or [GlideCore.Builder.components] with
 * [registerJvmImageConverter]) after [withJvmDefaults] overrides or extends the defaults cleanly.
 */
public fun GlideCore.Builder.withJvmDefaults(
    cacheDirectory: Path? = null,
    diskCacheMaxSize: Long = DEFAULT_JVM_DISK_CACHE_SIZE,
    memorySizeCalculator: JvmMemorySizeCalculator = JvmMemorySizeCalculator(),
    mainFrameScheduler: MainFrameScheduler = JvmMainFrameScheduler.DEFAULT,
): GlideCore.Builder {
    memoryCache(LruCoreMemoryCache(memorySizeCalculator.memoryCacheSize))
    arrayPool(CoreLruArrayPool(memorySizeCalculator.arrayPoolSize))
    diskCache(
        createJvmDiskCache(
            directory = cacheDirectory ?: defaultJvmCacheDir(),
            maxSize = diskCacheMaxSize,
        )
    )
    mainFrameScheduler(mainFrameScheduler)
    registerModule(JvmDefaultsGlideCoreModule)
    return this
}

private object JvmDefaultsGlideCoreModule : GlideCoreModule {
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
        registry.append(JvmPlatformImage::class, JvmPlatformImageEncoder())

        registry.registerDefaultByteArrayComponents(FileSystem.SYSTEM)
        registry.registerDefaultAnimatedGifDecoders(
            resourceClass = JvmPlatformImage::class,
            headerParsersProvider = headerParsersProvider,
            arrayPool = core.arrayPool,
            fileSystem = FileSystem.SYSTEM,
        ) { decoded ->
            val buffered = JvmGifImageAdapter.toBufferedImage(decoded.firstFrame)
            decoded.decoder.clear()
            val payload =
                if (decoded.header.frameCount > 1) {
                    GifAnimationPayload(decoded.bytes, decoded.sampleSize)
                } else {
                    null
                }
            JvmPlatformImageResource(JvmPlatformImage(buffered, payload))
        }

        registry.append(
            CoreRegistry.BUCKET_BITMAP,
            Path::class,
            JvmPlatformImage::class,
            ImageIoPathDecoder(headerParsersProvider, core.arrayPool),
        )
        registry.append(
            CoreRegistry.BUCKET_BITMAP,
            BufferedSource::class,
            JvmPlatformImage::class,
            ImageIoResourceDecoder(headerParsersProvider, core.arrayPool),
        )
        registry.append(
            CoreRegistry.BUCKET_BITMAP,
            ByteArray::class,
            JvmPlatformImage::class,
            ImageIoByteArrayDecoder(headerParsersProvider, core.arrayPool),
        )

        registry.register(
            JvmPlatformImage::class,
            BufferedImage::class,
            JvmPlatformImageToBufferedImageTranscoder(),
        )
    }
}
