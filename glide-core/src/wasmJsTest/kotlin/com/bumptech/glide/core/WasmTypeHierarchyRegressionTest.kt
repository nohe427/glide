@file:OptIn(ExperimentalWasmJsInterop::class)
@file:Suppress("MagicNumber")

package com.bumptech.glide.core

import com.bumptech.glide.core.load.BufferedSourceEncoder
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreEncoder
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreDecodeHelper
import com.bumptech.glide.core.load.engine.CoreDecodeJob
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.cache.CoreDiskCache
import com.bumptech.glide.core.load.engine.cache.NoOpDiskCache
import com.bumptech.glide.core.load.engine.cache.OkioDiskLruCache
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.registry.DagTypeHierarchy
import com.bumptech.glide.core.registry.createDefaultTypeHierarchy
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.signature.CoreEmptySignature
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import okio.Sink
import okio.Source
import okio.buffer

private fun saveBrowserState(): JsAny =
    js(
        """({
            createImageBitmap: globalThis.createImageBitmap,
            caches: globalThis.caches,
            Response: globalThis.Response,
        })"""
    )

private fun restoreBrowserState(saved: JsAny): Unit =
    js(
        """{
            globalThis.createImageBitmap = saved.createImageBitmap;
            globalThis.caches = saved.caches;
            globalThis.Response = saved.Response;
        }"""
    )

private fun installMockCaches(state: JsAny): Unit =
    js(
        """{
            const buckets = new Map();
            if (typeof globalThis.Response !== 'function') {
                globalThis.Response = class MockResponse {
                    constructor(body) {
                        this._bytes = body instanceof Uint8Array
                            ? new Uint8Array(body) : new Uint8Array(0);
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
                            if (!stored) return Promise.resolve(undefined);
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
        }"""
    )

private fun installMockDecoder(state: JsAny): Unit =
    js(
        """{
            globalThis.createImageBitmap = (source, options) => {
                state.decodeCount += 1;
                const w = (options && options.resizeWidth) ? (options.resizeWidth | 0) : 32;
                const h = (options && options.resizeHeight) ? (options.resizeHeight | 0) : 16;
                return Promise.resolve({ width: w, height: h, close: () => {} });
            };
        }"""
    )

private fun createEnvState(): JsAny = js("({ decodeCount: 0, cachePutCount: 0, cacheHitCount: 0 })")

private fun installStreamingCacheAndDecoderEnv(): JsAny =
    createEnvState().also { state ->
        installMockCaches(state)
        installMockDecoder(state)
    }

private fun wasmRegDecodeCount(state: JsAny): Int = js("state.decodeCount | 0")

private fun wasmRegCachePutCount(state: JsAny): Int = js("state.cachePutCount | 0")

private fun buildTinyPngBytes(): ByteArray {
    val out = Buffer()
    out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
    out.writeInt(13)
    out.writeUtf8("IHDR")
    out.writeInt(32)
    out.writeInt(16)
    out.writeByte(8)
    out.writeByte(6)
    out.writeByte(0)
    out.writeByte(0)
    out.writeByte(0)
    out.writeInt(0)
    return out.readByteArray()
}

public class WasmTypeHierarchyRegressionTest {
    private interface WasmStreamingKey {
        val id: String
    }

    private class CustomWasmStreamingKey(override val id: String) : WasmStreamingKey

    private interface WasmBasePayload {
        val label: String
    }

    private class WasmUnseededSubPayload(override val label: String) : WasmBasePayload

    private class SimpleDecodedText(private val text: String) : CoreResource<String> {
        override val resourceClass: KClass<String> = String::class

        override fun get(): String = text

        override val size: Int = text.length

        override fun recycle() = Unit
    }

    @Test
    public fun wasmDefaultHierarchyResolvesRealBufferedSourceAndSinkForEncodersAndDecoders() {
        val hierarchy = createDefaultTypeHierarchy()
        assertIs<DagTypeHierarchy>(hierarchy)

        val realBufferedSource = (Buffer().writeUtf8("wasm-payload") as Source).buffer()
        val peekBufferedSource = (Buffer().writeUtf8("wasm-peek") as BufferedSource).peek()
        val realBufferedSink = (Buffer() as Sink).buffer()

        assertTrue(hierarchy.isAssignableFrom(BufferedSource::class, realBufferedSource::class))
        assertTrue(hierarchy.isAssignableFrom(Source::class, realBufferedSource::class))
        assertTrue(hierarchy.isAssignableFrom(BufferedSource::class, peekBufferedSource::class))
        assertTrue(hierarchy.isAssignableFrom(BufferedSink::class, realBufferedSink::class))
        assertTrue(hierarchy.isAssignableFrom(Sink::class, realBufferedSink::class))
        assertTrue(
            hierarchy.isAssignableFrom(
                CoreDiskCache.Snapshot::class,
                OkioDiskLruCache.Snapshot::class,
            )
        )

        val registry = CoreRegistry()
        val sourceEncoder = BufferedSourceEncoder()
        val sinkEncoder =
            object : CoreEncoder<BufferedSink> {
                override fun encode(
                    data: BufferedSink,
                    sink: BufferedSink,
                    options: CoreOptions,
                ): Boolean = true
            }
        val textDecoder =
            object : CoreResourceDecoder<BufferedSource, String> {
                override fun handles(source: BufferedSource, options: CoreOptions): Boolean = true

                override fun decode(
                    source: BufferedSource,
                    width: Int,
                    height: Int,
                    options: CoreOptions,
                ): CoreResource<String> = SimpleDecodedText(source.readUtf8())
            }

        registry
            .append(BufferedSource::class, sourceEncoder)
            .append(BufferedSink::class, sinkEncoder)
            .append(BufferedSource::class, String::class, textDecoder)

        assertSame<Any?>(sourceEncoder, registry.getSourceEncoder(realBufferedSource))
        assertSame<Any?>(sourceEncoder, registry.getSourceEncoder(peekBufferedSource))
        assertSame<Any?>(sinkEncoder, registry.getSourceEncoder(realBufferedSink))

        @Suppress("UNCHECKED_CAST")
        val realSourceClass = realBufferedSource::class as KClass<BufferedSource>
        val loadPath = registry.getLoadPath(realSourceClass, String::class, String::class)
        assertNotNull(loadPath)
        val result =
            loadPath.load(
                rewinder = registry.getRewinder(realBufferedSource),
                options = CoreOptions(),
                width = 10,
                height = 10,
                decodeCallback =
                    object :
                        com.bumptech.glide.core.load.engine.CoreDecodePath.DecodeCallback<String> {
                        override fun onResourceDecoded(
                            resource: CoreResource<String>
                        ): CoreResource<String> = resource
                    },
            )
        assertEquals("wasm-payload", result.get())
    }

    @Test
    public fun wasmGlideCoreStreamingRealBufferedSourceDecodesAndCachesEndToEnd() = runTest {
        val saved = saveBrowserState()
        try {
            val state = installStreamingCacheAndDecoderEnv()
            val pngBytes = buildTinyPngBytes()
            var fetchCalls = 0

            val core =
                GlideCore.Builder()
                    .withWasmDefaults("glide-wasm-type-hierarchy-106")
                    .components {
                        append(
                            WasmStreamingKey::class,
                            BufferedSource::class,
                            object : CoreModelLoaderFactory<WasmStreamingKey, BufferedSource> {
                                override fun build(
                                    multiFactory: CoreMultiModelLoaderFactory
                                ): CoreModelLoader<WasmStreamingKey, BufferedSource> =
                                    object : CoreModelLoader<WasmStreamingKey, BufferedSource> {
                                        override fun buildLoadData(
                                            model: WasmStreamingKey,
                                            width: Int,
                                            height: Int,
                                            options: CoreOptions,
                                        ): CoreModelLoader.LoadData<BufferedSource> =
                                            CoreModelLoader.LoadData(
                                                CoreObjectKey(model.id),
                                                object : CoreDataFetcher<BufferedSource> {
                                                    private var open: BufferedSource? = null

                                                    override fun loadData(
                                                        priority: CorePriority,
                                                        callback:
                                                            CoreDataFetcher.DataCallback<
                                                                in BufferedSource
                                                            >,
                                                    ) {
                                                        fetchCalls += 1
                                                        val stream =
                                                            (Buffer().write(pngBytes) as Source)
                                                                .buffer()
                                                        open = stream
                                                        callback.onDataReady(stream)
                                                    }

                                                    override fun cleanup() {
                                                        open?.close()
                                                        open = null
                                                    }

                                                    override fun cancel() = Unit

                                                    override val dataClass: KClass<BufferedSource> =
                                                        BufferedSource::class

                                                    override val dataSource: CoreDataSource =
                                                        CoreDataSource.REMOTE
                                                },
                                            )

                                        override fun handles(model: WasmStreamingKey): Boolean =
                                            true
                                    }

                                override fun teardown() = Unit
                            },
                        )
                    }
                    .build()

            try {
                val model = CustomWasmStreamingKey("stream-106")
                val request =
                    ImageRequest(
                        model = model,
                        transcodeClass = PlatformImage::class,
                        config =
                            RequestConfig.Builder()
                                .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                                .override(32, 16)
                                .build(),
                    )

                // First load: CustomWasmStreamingKey resolves WasmStreamingKey loader via
                // KClass.isInstance fallback, BufferedSourceEncoder encodes RealBufferedSource,
                // and WasmImageDecoder decodes into WasmPlatformImage.
                val first = assertIs<GlideResult.Success<PlatformImage>>(core.execute(request))
                assertEquals(CoreDataSource.REMOTE, first.dataSource)
                assertIs<WasmPlatformImage>(first.value)
                assertEquals(1, fetchCalls)
                assertEquals(1, wasmRegCachePutCount(state))
                assertEquals(1, wasmRegDecodeCount(state))
                first.release()

                core.clearMemory()

                // Second load: hits CacheStorage disk cache without re-fetching.
                val second = assertIs<GlideResult.Success<PlatformImage>>(core.execute(request))
                assertEquals(CoreDataSource.DATA_DISK_CACHE, second.dataSource)
                assertEquals(1, fetchCalls)
                assertEquals(2, wasmRegDecodeCount(state))
                second.release()
            } finally {
                core.shutdown()
            }
        } finally {
            restoreBrowserState(saved)
        }
    }

    @Test
    public fun wasmDecodeFromFetcherLearnsUnseededDataSubtypeWithoutSourceEncoder302() = runTest {
        val registry = createUnseededWasmRegistry()
        assertNull(
            registry.getLoadPath(WasmUnseededSubPayload::class, String::class, String::class)
        )

        var decoded: String? = null
        var failure: CoreGlideException? = null
        val dispatchers =
            GlideDispatchers(
                Dispatchers.Unconfined,
                Dispatchers.Unconfined,
                Dispatchers.Unconfined,
                Dispatchers.Unconfined,
            )
        val helper =
            CoreDecodeHelper(
                registry = registry,
                model = "sub-302",
                signature = CoreEmptySignature,
                width = 16,
                height = 16,
                resourceClass = String::class,
                transcodeClass = String::class,
                transformations = emptyMap(),
                options = CoreOptions(),
                diskCacheStrategy = CoreDiskCacheStrategy.NONE,
                diskCache = NoOpDiskCache(),
                isTransformationRequired = false,
                isScaleOnlyOrNoTransform = true,
                priority = CorePriority.NORMAL,
            )
        CoreDecodeJob(
                decodeHelper = helper,
                dispatchers = dispatchers,
                engineKey = CoreObjectKey("wasm-302"),
                onlyRetrieveFromCache = false,
                useUnlimitedSourcePool = false,
                useAnimationPool = false,
                callback =
                    object : CoreDecodeJob.Callback<String> {
                        override fun onResourceReady(
                            resource: CoreResource<String>,
                            dataSource: CoreDataSource,
                            isLoadedFromAlternateCacheKey: Boolean,
                        ) {
                            decoded = resource.get()
                        }

                        override fun onLoadFailed(e: CoreGlideException) {
                            failure = e
                        }
                    },
            )
            .run()

        assertNull(failure)
        assertEquals("wasm:sub-302", decoded)
        assertTrue(
            registry.typeHierarchy.isAssignableFrom(
                WasmBasePayload::class,
                WasmUnseededSubPayload::class,
            )
        )
    }

    private fun createUnseededWasmRegistry(): CoreRegistry =
        CoreRegistry().apply {
            append(
                String::class,
                WasmBasePayload::class,
                object : CoreModelLoaderFactory<String, WasmBasePayload> {
                    override fun build(
                        multiFactory: CoreMultiModelLoaderFactory
                    ): CoreModelLoader<String, WasmBasePayload> =
                        object : CoreModelLoader<String, WasmBasePayload> {
                            override fun buildLoadData(
                                model: String,
                                width: Int,
                                height: Int,
                                options: CoreOptions,
                            ): CoreModelLoader.LoadData<WasmBasePayload> =
                                CoreModelLoader.LoadData(
                                    CoreObjectKey(model),
                                    object : CoreDataFetcher<WasmBasePayload> {
                                        override fun loadData(
                                            priority: CorePriority,
                                            callback:
                                                CoreDataFetcher.DataCallback<in WasmBasePayload>,
                                        ) = callback.onDataReady(WasmUnseededSubPayload(model))

                                        override fun cleanup() = Unit

                                        override fun cancel() = Unit

                                        override val dataClass: KClass<WasmBasePayload> =
                                            WasmBasePayload::class

                                        override val dataSource: CoreDataSource =
                                            CoreDataSource.LOCAL
                                    },
                                )

                            override fun handles(model: String): Boolean = true
                        }

                    override fun teardown() = Unit
                },
            )
            append(
                WasmBasePayload::class,
                String::class,
                object : CoreResourceDecoder<WasmBasePayload, String> {
                    override fun handles(source: WasmBasePayload, options: CoreOptions): Boolean =
                        true

                    override fun decode(
                        source: WasmBasePayload,
                        width: Int,
                        height: Int,
                        options: CoreOptions,
                    ): CoreResource<String> = SimpleDecodedText("wasm:${source.label}")
                },
            )
        }
}
