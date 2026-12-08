@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.parity

import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.WasmPlatformImage
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.engine.cache.isCacheStorageAvailable
import com.bumptech.glide.core.withWasmDefaults
import com.bumptech.glide.ktor.installKtor
import io.ktor.client.HttpClient
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import okio.BufferedSource

internal actual abstract class PlatformParityTestBase

private fun jsExtractImageBitmapArgb(imageBitmap: JsAny, width: Int, height: Int): JsAny =
    js(
        """{
            let canvas;
            if (typeof OffscreenCanvas === 'function') {
                canvas = new OffscreenCanvas(width, height);
            } else {
                canvas = document.createElement('canvas');
                canvas.width = width;
                canvas.height = height;
            }
            const ctx = canvas.getContext('2d');
            ctx.drawImage(imageBitmap, 0, 0);
            const data = ctx.getImageData(0, 0, width, height).data;
            const count = width * height;
            const out = new Int32Array(count);
            for (let i = 0; i < count; i++) {
                const o = i * 4;
                out[i] = ((data[o + 3] << 24) | (data[o] << 16) | (data[o + 1] << 8) | data[o + 2]) | 0;
            }
            return out;
        }"""
    )

private fun jsInt32ArrayGet(arr: JsAny, index: Int): Int = js("arr[index] | 0")

private fun jsDeleteCacheBucket(cacheName: String): Unit =
    js(
        """{
            try {
                if (typeof globalThis.caches?.delete === 'function') {
                    void globalThis.caches.delete(cacheName);
                }
            } catch (ignored) {}
        }"""
    )

internal actual object ParityPlatformHarness {
    actual val platform: ParityPlatform = ParityPlatform.WASM_JS

    actual val usesPowerOfTwoSubsampling: Boolean = false

    actual val expectsRealDiskCache: Boolean
        get() = isCacheStorageAvailable()

    private var cacheBucketCounter = 0L
    private val isolatedCacheNames = mutableMapOf<GlideCore, String>()

    actual fun createGlideCore(
        memoryCacheBytes: Long?,
        arrayPoolBytes: Int?,
        httpClient: HttpClient?,
    ): GlideCore {
        cacheBucketCounter++
        val cacheName = "glide-parity-wasm-$cacheBucketCounter"
        val builder =
            GlideCore.Builder().withWasmDefaults(cacheName = cacheName).components {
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
        return builder.build().also { core -> isolatedCacheNames[core] = cacheName }
    }

    actual fun createProductionDefaultsGlideCore(): GlideCore =
        GlideCore.Builder().withWasmDefaults().build()

    actual fun shutdown(glideCore: GlideCore) {
        val cacheName = isolatedCacheNames.remove(glideCore)
        try {
            glideCore.shutdown()
        } finally {
            if (cacheName != null) {
                jsDeleteCacheBucket(cacheName)
            }
        }
    }

    actual fun extractRgbaPixels(image: PlatformImage): DecodedRgbaImage {
        val wasmImage =
            requireNotNull(image as? WasmPlatformImage) {
                "Expected WasmPlatformImage but got ${image::class}"
            }
        val width = wasmImage.width
        val height = wasmImage.height
        val directPixels = wasmImage.pixels
        if (directPixels != null) {
            return DecodedRgbaImage(
                width = width,
                height = height,
                argbPixels = directPixels.copyOf(),
            )
        }
        val bitmap =
            requireNotNull(wasmImage.imageBitmap) {
                "WasmPlatformImage has neither pixel buffer nor ImageBitmap"
            }
        val jsArgb = jsExtractImageBitmapArgb(bitmap, width, height)
        val count = width * height
        val pixels = IntArray(count) { idx -> jsInt32ArrayGet(jsArgb, idx) }
        return DecodedRgbaImage(width = width, height = height, argbPixels = pixels)
    }
}
