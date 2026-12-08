@file:OptIn(ExperimentalWasmJsInterop::class)
@file:Suppress("MagicNumber")

package com.bumptech.glide.core

import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreResourceCacheKey
import com.bumptech.glide.core.load.engine.cache.CoreDiskCacheWriteLocker
import com.bumptech.glide.core.load.engine.cache.Sha256Digest
import com.bumptech.glide.core.load.engine.createDefaultMainFrameScheduler
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.resource.CoreUnitTransformation
import com.bumptech.glide.core.registry.createDefaultTypeHierarchy
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.signature.CoreEmptySignature
import com.bumptech.glide.core.util.sha256BytesToHex
import com.bumptech.glide.core.util.stableTypeCacheKey
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import okio.Buffer

private fun saveAllBrowserMocks(): JsAny =
    js(
        """({
            fetch: globalThis.fetch,
            AbortController: globalThis.AbortController,
            createImageBitmap: globalThis.createImageBitmap,
            caches: globalThis.caches,
            Response: globalThis.Response,
            hasDocumentProp: Object.prototype.hasOwnProperty.call(globalThis, 'document'),
            document: globalThis.document,
        })"""
    )

private fun restoreAllBrowserMocks(saved: JsAny): Unit =
    js(
        """{
            globalThis.fetch = saved.fetch;
            globalThis.AbortController = saved.AbortController;
            globalThis.createImageBitmap = saved.createImageBitmap;
            globalThis.caches = saved.caches;
            globalThis.Response = saved.Response;
            if (saved.hasDocumentProp) {
                globalThis.document = saved.document;
            } else {
                delete globalThis.document;
            }
        }"""
    )

@Suppress("LongMethod")
private fun installEndToEndBrowserEnvironment(pngBytes: JsAny): JsAny =
    js(
        """{
            const state = {
                fetchCount: 0,
                decodeCount: 0,
                cachePutCount: 0,
                cacheHitCount: 0,
                bitmapCloseCount: 0,
            };
            const buckets = new Map();
            if (typeof globalThis.Response !== 'function') {
                globalThis.Response = class MockResponse {
                    constructor(body) {
                        this._bytes = body instanceof Uint8Array ? new Uint8Array(body) : new Uint8Array(0);
                    }
                    arrayBuffer() {
                        return Promise.resolve(this._bytes.buffer.slice(
                            this._bytes.byteOffset,
                            this._bytes.byteOffset + this._bytes.byteLength
                        ));
                    }
                };
            }
            globalThis.caches = {
                open: (name) => {
                    let entries = buckets.get(name);
                    if (!entries) {
                        entries = new Map();
                        buckets.set(name, entries);
                    }
                    return Promise.resolve({
                        match: (url) => {
                            const stored = entries.get(String(url));
                            if (!stored) {
                                return Promise.resolve(undefined);
                            }
                            state.cacheHitCount += 1;
                            return Promise.resolve(new globalThis.Response(new Uint8Array(stored)));
                        },
                        put: (url, response) => {
                            state.cachePutCount += 1;
                            return response.arrayBuffer().then((buf) => {
                                entries.set(String(url), new Uint8Array(buf));
                            });
                        },
                        delete: (url) => Promise.resolve(entries.delete(String(url))),
                    });
                },
                delete: (name) => Promise.resolve(buckets.delete(name)),
            };
            globalThis.fetch = () => {
                state.fetchCount += 1;
                return Promise.resolve({
                    ok: true,
                    status: 200,
                    statusText: 'OK',
                    arrayBuffer: () => Promise.resolve(pngBytes.buffer.slice(
                        pngBytes.byteOffset,
                        pngBytes.byteOffset + pngBytes.byteLength
                    )),
                });
            };
            globalThis.createImageBitmap = (source, options) => {
                state.decodeCount += 1;
                const w = (options && options.resizeWidth) ? (options.resizeWidth | 0) : 64;
                const h = (options && options.resizeHeight) ? (options.resizeHeight | 0) : 32;
                return Promise.resolve({
                    width: w,
                    height: h,
                    close: () => {
                        state.bitmapCloseCount += 1;
                    },
                });
            };
            return state;
        }"""
    )

private fun e2eFetchCount(state: JsAny): Int = js("state.fetchCount | 0")

private fun e2eDecodeCount(state: JsAny): Int = js("state.decodeCount | 0")

private fun e2eCachePutCount(state: JsAny): Int = js("state.cachePutCount | 0")

private fun e2eCacheHitCount(state: JsAny): Int = js("state.cacheHitCount | 0")

private fun installMockDocumentCanvasIfMissing(encodedDataUrl: String): Unit =
    js(
        """{
            if (typeof document !== 'undefined' && document !== null &&
                typeof document.createElement === 'function') {
                return;
            }
            globalThis.document = {
                createElement: (tag) => {
                    if (tag !== 'canvas') return null;
                    return {
                        width: 0,
                        height: 0,
                        getContext: (kind) => (kind === '2d'
                            ? { drawImage: () => {}, putImageData: () => {} }
                            : null),
                        toDataURL: () => encodedDataUrl,
                    };
                },
            };
        }"""
    )

private fun buildSamplePngBytes(width: Int, height: Int): ByteArray {
    val out = Buffer()
    out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
    out.writeInt(13)
    out.writeUtf8("IHDR")
    out.writeInt(width)
    out.writeInt(height)
    out.writeByte(8)
    out.writeByte(6)
    out.writeByte(0)
    out.writeByte(0)
    out.writeByte(0)
    out.writeInt(0)
    return out.readByteArray()
}

public class WasmGlideCoreEndToEndTest {
    @Test
    public fun withWasmDefaultsEndToEndFetchDecodeCacheMemoryHitAndPolymorphicPlatformImage() =
        runTest {
            val saved = saveAllBrowserMocks()
            try {
                val pngBytes = buildSamplePngBytes(width = 64, height = 32)
                val state = installEndToEndBrowserEnvironment(pngBytes.toJsUint8Array())

                val core = GlideCore.Builder().withWasmDefaults("glide-e2e-test-v1").build()
                try {
                    val url = "https://cdn.example.com/hero.png"
                    val config =
                        RequestConfig.Builder()
                            .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                            .override(32, 16)
                            .build()

                    val request =
                        ImageRequest(
                            model = url,
                            transcodeClass = PlatformImage::class,
                            config = config,
                        )

                    // 1. First request: fetches via Fetch API, persists in CacheStorage, decodes
                    //    via createImageBitmap, and resolves polymorphically as PlatformImage.
                    val first = core.execute(request)
                    val firstSuccess = assertIs<GlideResult.Success<PlatformImage>>(first)
                    assertEquals(CoreDataSource.REMOTE, firstSuccess.dataSource)
                    val wasmImage = assertIs<WasmPlatformImage>(firstSuccess.value)
                    assertEquals(32, wasmImage.width)
                    assertEquals(16, wasmImage.height)
                    assertEquals(32 * 16 * 4, wasmImage.byteSize)
                    assertEquals(1, e2eFetchCount(state))
                    assertEquals(1, e2eDecodeCount(state))
                    assertEquals(1, e2eCachePutCount(state))
                    assertTrue(e2eCacheHitCount(state) >= 1)

                    // Release back into memory cache.
                    firstSuccess.release()

                    // 2. Second request: synchronous memory cache hit (zero extra fetches/decodes).
                    val second = core.execute(request)
                    val secondSuccess = assertIs<GlideResult.Success<PlatformImage>>(second)
                    assertEquals(CoreDataSource.MEMORY_CACHE, secondSuccess.dataSource)
                    assertEquals(1, e2eFetchCount(state))
                    assertEquals(1, e2eDecodeCount(state))
                    secondSuccess.release()

                    // 3. Clear memory cache; third request hits CacheStorage disk cache without
                    //    re-fetching over network!
                    core.clearMemory()
                    val third = core.execute(request)
                    val thirdSuccess = assertIs<GlideResult.Success<PlatformImage>>(third)
                    assertEquals(CoreDataSource.DATA_DISK_CACHE, thirdSuccess.dataSource)
                    assertEquals(1, e2eFetchCount(state))
                    assertEquals(2, e2eDecodeCount(state))
                    thirdSuccess.release()
                } finally {
                    core.shutdown()
                }
            } finally {
                restoreAllBrowserMocks(saved)
            }
        }

    @Test
    public fun wasmPrimitivesSha256MainFrameSchedulerTypeHierarchyAndWriteLockerConcurrency() =
        runTest {
            // 1. Synchronous pure-Kotlin FIPS 180-4 SHA-256 NIST vector ("abc").
            val digest = Sha256Digest()
            digest.update("abc".encodeToByteArray())
            assertEquals(
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                sha256BytesToHex(digest.digest()),
            )

            // 2. TypeHierarchy & stableTypeCacheKey (zero KClass.qualifiedName exceptions).
            val hierarchy = createDefaultTypeHierarchy()
            assertTrue(hierarchy.isAssignableFrom(PlatformImage::class, WasmPlatformImage::class))
            val key = WasmPlatformImage::class.stableTypeCacheKey()
            assertTrue(key.isNotEmpty())
            assertEquals(key, WasmPlatformImage::class.stableTypeCacheKey())

            // 3. MainFrameScheduler uses non-immediate setTimeout(..., 0) (b/145519760).
            val scheduler = createDefaultMainFrameScheduler()
            val ran = CompletableDeferred<Boolean>()
            var executedSynchronously = false
            scheduler.scheduleNextFrame {
                executedSynchronously = true
                ran.complete(true)
            }
            assertFalse(
                executedSynchronously,
                "MainFrameScheduler must not execute synchronously before returning",
            )
            assertTrue(ran.await())

            // 4. CoreDiskCacheWriteLocker serializes concurrent async writes via Mutex without
            //    re-entry corruption on single-threaded WasmJs.
            val locker = CoreDiskCacheWriteLocker()
            val events = ArrayList<String>()
            val firstAcquired = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()

            val job1 = async {
                locker.withWriteLock("same-key") {
                    events.add("1:start")
                    firstAcquired.complete(Unit)
                    releaseFirst.await()
                    events.add("1:end")
                }
            }
            firstAcquired.await()

            val job2 = async {
                locker.withWriteLock("same-key") {
                    events.add("2:start")
                    events.add("2:end")
                }
            }
            // Give job2 a chance to suspend on the Mutex before releasing job1.
            delay(1)
            assertEquals(listOf("1:start"), events)
            releaseFirst.complete(Unit)
            job1.await()
            job2.await()
            assertEquals(listOf("1:start", "1:end", "2:start", "2:end"), events)
        }

    @Test
    public fun withWasmDefaultsHandlesResourceAndAllDiskCacheStrategiesWithoutThrowing() = runTest {
        val saved = saveAllBrowserMocks()
        try {
            val pngBytes = buildSamplePngBytes(width = 64, height = 32)
            val state = installEndToEndBrowserEnvironment(pngBytes.toJsUint8Array())

            val core = GlideCore.Builder().withWasmDefaults("glide-e2e-res-v1").build()
            try {
                // 1. RESOURCE strategy completes cleanly without NoResultEncoderAvailableException.
                val resourceReq =
                    ImageRequest(
                        model = "https://cdn.example.com/resource-only.png",
                        transcodeClass = PlatformImage::class,
                        config =
                            RequestConfig.Builder()
                                .diskCacheStrategy(CoreDiskCacheStrategy.RESOURCE)
                                .override(32, 16)
                                .build(),
                    )
                val resourceResult =
                    assertIs<GlideResult.Success<PlatformImage>>(core.execute(resourceReq))
                assertEquals(CoreDataSource.REMOTE, resourceResult.dataSource)
                assertEquals(1, e2eFetchCount(state))
                resourceResult.release()

                // 2. ALL strategy completes cleanly, caches source data, and hits DATA_DISK_CACHE.
                val allReq =
                    ImageRequest(
                        model = "https://cdn.example.com/all-strategy.png",
                        transcodeClass = PlatformImage::class,
                        config =
                            RequestConfig.Builder()
                                .diskCacheStrategy(CoreDiskCacheStrategy.ALL)
                                .override(32, 16)
                                .build(),
                    )
                val allFirst = assertIs<GlideResult.Success<PlatformImage>>(core.execute(allReq))
                assertEquals(CoreDataSource.REMOTE, allFirst.dataSource)
                assertEquals(2, e2eFetchCount(state))
                allFirst.release()

                core.clearMemory()
                val allSecond = assertIs<GlideResult.Success<PlatformImage>>(core.execute(allReq))
                assertEquals(CoreDataSource.DATA_DISK_CACHE, allSecond.dataSource)
                assertEquals(2, e2eFetchCount(state))
                allSecond.release()
            } finally {
                core.shutdown()
            }
        } finally {
            restoreAllBrowserMocks(saved)
        }
    }

    @Test
    public fun withWasmDefaultsHitsResourceDiskCacheWhenCanvasAvailable() = runTest {
        val savedMocks = saveAllBrowserMocks()
        try {
            val pngBytes = buildSamplePngBytes(width = 32, height = 16)
            val state = installEndToEndBrowserEnvironment(pngBytes.toJsUint8Array())
            val oneByOnePng =
                "data:image/png;base64," +
                    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4z8AAAAMBAQDJ/pLvAAAAAElFTkSuQmCC"
            installMockDocumentCanvasIfMissing(oneByOnePng)

            val core = GlideCore.Builder().withWasmDefaults("glide-e2e-res-hit-v1").build()
            try {
                val url = "https://cdn.example.com/resource-hit.png"
                val config =
                    RequestConfig.Builder()
                        .diskCacheStrategy(CoreDiskCacheStrategy.RESOURCE)
                        .override(32, 16)
                        .build()
                val request = ImageRequest(url, PlatformImage::class, config = config)

                val first = assertIs<GlideResult.Success<PlatformImage>>(core.execute(request))
                assertEquals(CoreDataSource.REMOTE, first.dataSource)
                assertEquals(1, e2eFetchCount(state))
                first.release()

                val resKey =
                    CoreResourceCacheKey(
                        sourceKey = CoreGlideUrl(url),
                        signature = CoreEmptySignature,
                        width = 32,
                        height = 16,
                        transformation = CoreUnitTransformation.get<WasmPlatformImage>(),
                        decodedResourceClass = WasmPlatformImage::class,
                        options = config.internalOptions,
                    )
                var snapshot = core.diskCache.get(resKey)
                var attempts = 0
                while (snapshot == null && attempts < 200) {
                    delay(10)
                    snapshot = core.diskCache.get(resKey)
                    attempts++
                }
                assertNotNull(snapshot, "Expected RESOURCE disk cache entry on WasmJs")
                snapshot.close()

                core.clearMemory()
                val second = assertIs<GlideResult.Success<PlatformImage>>(core.execute(request))
                assertEquals(CoreDataSource.RESOURCE_DISK_CACHE, second.dataSource)
                assertEquals(1, e2eFetchCount(state))
                second.release()
            } finally {
                core.shutdown()
            }
        } finally {
            restoreAllBrowserMocks(savedMocks)
        }
    }

    @Test
    public fun withWasmDefaultsSupportsAnimatedGifAndByteArrayTarget() = runTest {
        val saved = saveAllBrowserMocks()
        try {
            val animatedGifBytes = loadGifFixture("transparent_disposal_background.gif")
            val state = installEndToEndBrowserEnvironment(animatedGifBytes.toJsUint8Array())
            val core = GlideCore.Builder().withWasmDefaults("glide-e2e-gif-v1").build()
            try {
                val rawResult =
                    assertIs<GlideResult.Success<ByteArray>>(
                        core.execute(
                            ImageRequest.Builder(
                                    "https://cdn.example.com/raw.gif",
                                    ByteArray::class,
                                )
                                .build()
                        )
                    )
                assertContentEquals(animatedGifBytes, rawResult.value)
                assertEquals(1, e2eFetchCount(state))
                rawResult.release()

                val remoteAnim =
                    assertIs<GlideResult.Success<PlatformImage>>(
                        core.execute(
                            ImageRequest.Builder(
                                    "https://cdn.example.com/anim.gif",
                                    PlatformImage::class,
                                )
                                .build()
                        )
                    )
                assertEquals(CoreDataSource.REMOTE, remoteAnim.dataSource)
                val wasmImage = assertIs<WasmPlatformImage>(remoteAnim.value)
                assertTrue(wasmImage.isAnimated)
                val decoder = assertNotNull(CoreGifDecoder.fromPlatformImage(wasmImage))
                assertTrue(decoder.frameCount > 1)
                decoder.clear()
                remoteAnim.release()

                val staticConfig =
                    RequestConfig.Builder()
                        .option(CoreGifDecoder.DISABLE_ANIMATION_OPTION, true)
                        .skipMemoryCache(true)
                        .build()
                val staticResult =
                    assertIs<GlideResult.Success<PlatformImage>>(
                        core.execute(
                            ImageRequest.Builder(animatedGifBytes, PlatformImage::class)
                                .config(staticConfig)
                                .build()
                        )
                    )
                assertFalse(staticResult.value.isAnimated)
                assertNull(CoreGifDecoder.fromPlatformImage(staticResult.value))
                staticResult.release()
            } finally {
                core.shutdown()
            }
        } finally {
            restoreAllBrowserMocks(saved)
        }
    }

    @Test
    public fun withWasmDefaultsEnforcesByteArrayCacheDefaultsUnlessOverridden() = runTest {
        val saved = saveAllBrowserMocks()
        try {
            val animatedGifBytes = loadGifFixture("transparent_disposal_background.gif")
            installEndToEndBrowserEnvironment(animatedGifBytes.toJsUint8Array())
            val core = GlideCore.Builder().withWasmDefaults("glide-e2e-bytes-v1").build()
            try {
                val direct1 =
                    assertIs<GlideResult.Success<PlatformImage>>(
                        core.execute(
                            ImageRequest.Builder(animatedGifBytes, PlatformImage::class).build()
                        )
                    )
                assertEquals(CoreDataSource.LOCAL, direct1.dataSource)
                assertTrue(direct1.value.isAnimated)
                direct1.release()

                val direct2 =
                    assertIs<GlideResult.Success<PlatformImage>>(
                        core.execute(
                            ImageRequest.Builder(animatedGifBytes, PlatformImage::class).build()
                        )
                    )
                assertEquals(CoreDataSource.LOCAL, direct2.dataSource)
                direct2.release()

                val memConfig = RequestConfig.Builder().skipMemoryCache(false).build()
                val memFirst =
                    assertIs<GlideResult.Success<PlatformImage>>(
                        core.execute(
                            ImageRequest.Builder(animatedGifBytes, PlatformImage::class)
                                .config(memConfig)
                                .build()
                        )
                    )
                assertEquals(CoreDataSource.LOCAL, memFirst.dataSource)
                memFirst.release()

                val memHit =
                    assertIs<GlideResult.Success<PlatformImage>>(
                        core.execute(
                            ImageRequest.Builder(animatedGifBytes, PlatformImage::class)
                                .config(memConfig)
                                .build()
                        )
                    )
                assertEquals(CoreDataSource.MEMORY_CACHE, memHit.dataSource)
                memHit.release()
            } finally {
                core.shutdown()
            }
        } finally {
            restoreAllBrowserMocks(saved)
        }
    }
}
