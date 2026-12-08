package com.bumptech.glide.core

import com.bumptech.glide.core.gifdecoder.registerDefaultAnimatedGifDecoders
import com.bumptech.glide.core.load.BufferedSourceEncoder
import com.bumptech.glide.core.load.ByteArrayEncoder
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.engine.cache.AppleMemorySizeCalculator
import com.bumptech.glide.core.load.engine.cache.DEFAULT_APPLE_DISK_CACHE_SIZE
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.engine.cache.createAppleDiskCache
import com.bumptech.glide.core.load.engine.cache.defaultAppleCacheDir
import com.bumptech.glide.core.load.model.AppleExistingFilePathModelLoader
import com.bumptech.glide.core.load.model.AppleUrlSessionModelLoader
import com.bumptech.glide.core.load.model.CoreDataUrlModelLoader
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.HttpUrlStringModelLoader
import com.bumptech.glide.core.load.registerDefaultByteArrayComponents
import com.bumptech.glide.core.load.resource.bitmap.AppleImageIoByteArrayDecoder
import com.bumptech.glide.core.load.resource.bitmap.AppleImageIoDecoder
import com.bumptech.glide.core.load.resource.bitmap.AppleImageIoPathDecoder
import com.bumptech.glide.core.load.resource.bitmap.ApplePlatformImageEncoder
import com.bumptech.glide.core.load.resource.bitmap.CoreDefaultImageHeaderParser
import com.bumptech.glide.core.registry.MutableTypeHierarchy
import okio.BufferedSource
import okio.FileSystem
import okio.Path

/**
 * Configures this [GlideCore.Builder] with reflection-free, zero-Skiko Apple defaults:
 * - Bounded [LruCoreMemoryCache] and [CoreLruArrayPool] sized via [AppleMemorySizeCalculator] from
 *   `NSProcessInfo.physicalMemory`.
 * - Filesystem-backed [createAppleDiskCache] over `okio.FileSystem.SYSTEM` under
 *   `NSCachesDirectory` (customizable via [cacheDirectory]) exposing zero-copy `Snapshot.filePath`.
 * - [CoreDefaultImageHeaderParser] for format, EXIF orientation, and JPEG MPF sniffing.
 * - [AppleUrlSessionModelLoader] (`CoreGlideUrl`), [HttpUrlStringModelLoader] (`http(s)://`
 *   `String`), [CoreDataUrlModelLoader] (`data:image/...;base64,...`), and
 *   [AppleExistingFilePathModelLoader] (zero-copy disk cache file fast path).
 * - [BufferedSourceEncoder], [ByteArrayEncoder], and [ApplePlatformImageEncoder] (ImageIO
 *   `CGImageDestination` PNG/JPEG) encoders for disk caching.
 * - [AppleImageIoPathDecoder], [AppleImageIoDecoder], and [AppleImageIoByteArrayDecoder] backed by
 *   CoreGraphics / ImageIO (`CGImageSourceCreateThumbnailAtIndex` with immediate caching and EXIF
 *   transform normalization).
 * - Platform image transcoders (`ApplePlatformImage -> UIImage` on iOS, `ApplePlatformImage ->
 *   NSImage` on macOS).
 * - Optional [AppleMemoryWarningObserver] for iOS Jetsam notifications and macOS
 *   `DISPATCH_SOURCE_TYPE_MEMORYPRESSURE` protection, automatically unregistered on
 *   [GlideCore.shutdown].
 *
 * Chaining subsequent builder calls (such as [GlideCore.Builder.diskCache],
 * [GlideCore.Builder.memoryCache], or [GlideCore.Builder.arrayPool]) after [withAppleDefaults]
 * overrides the defaults cleanly.
 */
public fun GlideCore.Builder.withAppleDefaults(
    cacheDirectory: Path? = null,
    diskCacheMaxSize: Long = DEFAULT_APPLE_DISK_CACHE_SIZE,
    registerMemoryWarningObserver: Boolean = true,
): GlideCore.Builder {
    val memorySizeCalculator = AppleMemorySizeCalculator()
    memoryCache(LruCoreMemoryCache(memorySizeCalculator.memoryCacheSize))
    arrayPool(CoreLruArrayPool(memorySizeCalculator.arrayPoolSize))
    diskCache(
        createAppleDiskCache(
            directory = cacheDirectory ?: defaultAppleCacheDir(),
            maxSize = diskCacheMaxSize,
        )
    )
    registerModule(
        AppleDefaultsGlideCoreModule(registerMemoryWarningObserver = registerMemoryWarningObserver)
    )
    return this
}

private class AppleDefaultsGlideCoreModule(private val registerMemoryWarningObserver: Boolean) :
    GlideCoreModule {
    override fun registerComponents(core: GlideCore, registry: CoreRegistry) {
        (registry.typeHierarchy as? MutableTypeHierarchy)?.registerSubtype(
            ApplePlatformImage::class,
            PlatformImage::class,
        )
        val headerParsersProvider = { registry.getImageHeaderParsers() }
        registry.register(CoreDefaultImageHeaderParser())

        registry.append(
            CoreGlideUrl::class,
            BufferedSource::class,
            AppleUrlSessionModelLoader.Factory(),
        )
        registry.append(String::class, BufferedSource::class, HttpUrlStringModelLoader.Factory())
        registry.append(String::class, ByteArray::class, CoreDataUrlModelLoader.Factory())
        registry.append(Path::class, Path::class, AppleExistingFilePathModelLoader.Factory())

        registry.append(BufferedSource::class, BufferedSourceEncoder())
        registry.append(ByteArray::class, ByteArrayEncoder())
        registry.append(ApplePlatformImage::class, ApplePlatformImageEncoder())

        registry.registerDefaultByteArrayComponents(FileSystem.SYSTEM)
        registry.registerDefaultAnimatedGifDecoders(
            resourceClass = ApplePlatformImage::class,
            headerParsersProvider = headerParsersProvider,
            arrayPool = core.arrayPool,
            fileSystem = FileSystem.SYSTEM,
        ) { decoded ->
            createAnimatedAppleGifResource(decoded)
        }

        registry.append(
            CoreRegistry.BUCKET_BITMAP,
            Path::class,
            ApplePlatformImage::class,
            AppleImageIoPathDecoder(),
        )
        registry.append(
            CoreRegistry.BUCKET_BITMAP,
            BufferedSource::class,
            ApplePlatformImage::class,
            AppleImageIoDecoder(),
        )
        registry.append(
            CoreRegistry.BUCKET_BITMAP,
            ByteArray::class,
            ApplePlatformImage::class,
            AppleImageIoByteArrayDecoder(),
        )

        registerApplePlatformTranscoders(registry)

        if (registerMemoryWarningObserver) {
            val observer = AppleMemoryWarningObserver.attach(core)
            core.registerShutdownHook { observer.unregister() }
        }
    }
}
