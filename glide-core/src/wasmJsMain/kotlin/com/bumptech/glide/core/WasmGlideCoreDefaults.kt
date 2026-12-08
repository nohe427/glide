package com.bumptech.glide.core

import com.bumptech.glide.core.gifdecoder.GifAnimationPayload
import com.bumptech.glide.core.gifdecoder.registerDefaultAnimatedGifDecoders
import com.bumptech.glide.core.load.BufferedSourceEncoder
import com.bumptech.glide.core.load.ByteArrayEncoder
import com.bumptech.glide.core.load.engine.cache.DEFAULT_WASM_DISK_CACHE_NAME
import com.bumptech.glide.core.load.engine.cache.createWasmDiskCache
import com.bumptech.glide.core.load.model.CoreDataUrlModelLoader
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.HttpUrlStringModelLoader
import com.bumptech.glide.core.load.model.WasmFetchModelLoader
import com.bumptech.glide.core.load.registerDefaultByteArrayComponents
import com.bumptech.glide.core.load.resource.bitmap.CoreDefaultImageHeaderParser
import com.bumptech.glide.core.load.resource.bitmap.WasmByteArrayImageDecoder
import com.bumptech.glide.core.load.resource.bitmap.WasmImageDecoder
import com.bumptech.glide.core.load.resource.bitmap.WasmPlatformImageEncoder
import com.bumptech.glide.core.registry.MutableTypeHierarchy
import okio.BufferedSource

/**
 * Configures this [GlideCore.Builder] with reflection-free WebAssembly (`wasmJs`) defaults:
 * - Asynchronous [createWasmDiskCache] backed by browser `CacheStorage`
 *   (`globalThis.caches.open(cacheName)`) with automatic fallback to
 *   [com.bumptech.glide.core.load.engine.cache.NoOpDiskCache] when `CacheStorage` is unavailable.
 * - [CoreDefaultImageHeaderParser] for format, EXIF orientation, and JPEG MPF sniffing.
 * - [WasmFetchModelLoader] (`CoreGlideUrl`), [HttpUrlStringModelLoader] (`http(s)://` `String`),
 *   and [CoreDataUrlModelLoader] (`data:image/...;base64,...`) with browser-forbidden Fetch header
 *   filtering and `AbortController` cancellation.
 * - [BufferedSourceEncoder], [ByteArrayEncoder], and [WasmPlatformImageEncoder] encoders for disk
 *   caching.
 * - [WasmImageDecoder] and [WasmByteArrayImageDecoder] backed by browser `createImageBitmap` with
 *   [com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy] resizing and idempotent
 *   `imageBitmap.close()` recycling.
 * - Explicit [WasmPlatformImage] -> [PlatformImage] subtype edge in [CoreRegistry.typeHierarchy].
 *
 * Chaining subsequent builder calls (such as [GlideCore.Builder.diskCache] or
 * [GlideCore.Builder.memoryCache]) after [withWasmDefaults] overrides the defaults cleanly.
 */
public fun GlideCore.Builder.withWasmDefaults(
    cacheName: String = DEFAULT_WASM_DISK_CACHE_NAME
): GlideCore.Builder {
    diskCache(createWasmDiskCache(cacheName))
    registerModule(WasmDefaultsGlideCoreModule)
    return this
}

private object WasmDefaultsGlideCoreModule : GlideCoreModule {
    override fun registerComponents(core: GlideCore, registry: CoreRegistry) {
        (registry.typeHierarchy as? MutableTypeHierarchy)?.registerSubtype(
            WasmPlatformImage::class,
            PlatformImage::class,
        )
        val headerParsersProvider = { registry.getImageHeaderParsers() }

        registry.register(CoreDefaultImageHeaderParser())

        registry.append(CoreGlideUrl::class, BufferedSource::class, WasmFetchModelLoader.Factory())
        registry.append(String::class, BufferedSource::class, HttpUrlStringModelLoader.Factory())
        registry.append(String::class, ByteArray::class, CoreDataUrlModelLoader.Factory())

        registry.append(BufferedSource::class, BufferedSourceEncoder())
        registry.append(ByteArray::class, ByteArrayEncoder())
        registry.append(WasmPlatformImage::class, WasmPlatformImageEncoder())

        registry.registerDefaultByteArrayComponents()
        registry.registerDefaultAnimatedGifDecoders(
            resourceClass = WasmPlatformImage::class,
            headerParsersProvider = headerParsersProvider,
            arrayPool = core.arrayPool,
        ) { decoded ->
            val first = decoded.firstFrame
            decoded.decoder.clear()
            val payload =
                if (decoded.header.frameCount > 1) {
                    GifAnimationPayload(decoded.bytes, decoded.sampleSize)
                } else {
                    null
                }
            val image =
                WasmPlatformImage.fromPixelsWithAnimation(
                    width = first.width,
                    height = first.height,
                    pixels = first.pixels,
                    hasAlpha = first.hasAlpha,
                    animatedGif = payload,
                )
            WasmPlatformImageResource(image)
        }

        registry.append(
            CoreRegistry.BUCKET_BITMAP,
            BufferedSource::class,
            WasmPlatformImage::class,
            WasmImageDecoder(headerParsersProvider, core.arrayPool),
        )
        registry.append(
            CoreRegistry.BUCKET_BITMAP,
            ByteArray::class,
            WasmPlatformImage::class,
            WasmByteArrayImageDecoder(headerParsersProvider, core.arrayPool),
        )
    }
}
