@file:OptIn(ExperimentalCoroutinesApi::class)

package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.concurrent.AtomicInt
import com.bumptech.glide.core.load.BufferedSourceEncoder
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreEncodeStrategy
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.CoreResourceEncoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.cache.CoreDiskCache
import com.bumptech.glide.core.load.engine.cache.CoreDiskLruCacheWrapper
import com.bumptech.glide.core.load.engine.cache.NoOpDiskCache
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.signature.CoreEmptySignature
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import okio.use

@Suppress("TooManyFunctions")
public class CoreDataCacheGeneratorTest {
    private class StringResource(private val text: String) : CoreResource<String> {
        override val resourceClass: KClass<String> = String::class

        override fun get(): String = text

        override val size: Int = text.length

        override fun recycle() = Unit
    }

    private class FakeSnapshot(private val payload: String, override val filePath: Path?) :
        CoreDiskCache.Snapshot {
        override fun openSource(): BufferedSource = Buffer().writeUtf8(payload)

        override fun close() = Unit
    }

    private class PathPassthroughModelLoader(private val fileSystem: FileSystem) :
        CoreModelLoader<Path, Path> {
        override fun buildLoadData(
            model: Path,
            width: Int,
            height: Int,
            options: CoreOptions,
        ): CoreModelLoader.LoadData<Path> =
            CoreModelLoader.LoadData(
                sourceKey = CoreObjectKey(model.toString()),
                fetcher = PathFetcher(model),
            )

        override fun handles(model: Path): Boolean = fileSystem.exists(model)

        class Factory(private val fileSystem: FileSystem) : CoreModelLoaderFactory<Path, Path> {
            override fun build(
                multiFactory: CoreMultiModelLoaderFactory
            ): CoreModelLoader<Path, Path> = PathPassthroughModelLoader(fileSystem)

            override fun teardown() = Unit
        }
    }

    private class PathFetcher(private val path: Path) : CoreDataFetcher<Path> {
        override fun loadData(
            priority: CorePriority,
            callback: CoreDataFetcher.DataCallback<in Path>,
        ) {
            callback.onDataReady(path)
        }

        override fun cleanup() = Unit

        override fun cancel() = Unit

        override val dataClass: KClass<Path> = Path::class

        override val dataSource: CoreDataSource = CoreDataSource.LOCAL
    }

    private class SnapshotIdentityModelLoader : CoreModelLoader<CoreDiskCache.Snapshot, String> {
        override fun buildLoadData(
            model: CoreDiskCache.Snapshot,
            width: Int,
            height: Int,
            options: CoreOptions,
        ): CoreModelLoader.LoadData<String> =
            CoreModelLoader.LoadData(
                sourceKey = CoreObjectKey("snapshot"),
                fetcher =
                    object : CoreDataFetcher<String> {
                        override fun loadData(
                            priority: CorePriority,
                            callback: CoreDataFetcher.DataCallback<in String>,
                        ) {
                            callback.onDataReady(model.openSource().use { it.readUtf8() })
                        }

                        override fun cleanup() = Unit

                        override fun cancel() = Unit

                        override val dataClass: KClass<String> = String::class

                        override val dataSource: CoreDataSource = CoreDataSource.DATA_DISK_CACHE
                    },
            )

        override fun handles(model: CoreDiskCache.Snapshot): Boolean = true

        class Factory : CoreModelLoaderFactory<CoreDiskCache.Snapshot, String> {
            override fun build(
                multiFactory: CoreMultiModelLoaderFactory
            ): CoreModelLoader<CoreDiskCache.Snapshot, String> = SnapshotIdentityModelLoader()

            override fun teardown() = Unit
        }
    }

    private fun createHelper(
        registry: CoreRegistry,
        model: Any = "model",
    ): CoreDecodeHelper<String> =
        CoreDecodeHelper(
            registry = registry,
            model = model,
            signature = CoreEmptySignature,
            width = TEST_DIM,
            height = TEST_DIM,
            resourceClass = String::class,
            transcodeClass = String::class,
            transformations = emptyMap(),
            options = CoreOptions(),
            diskCacheStrategy = CoreDiskCacheStrategy.DATA,
            diskCache = NoOpDiskCache(),
            isTransformationRequired = false,
            isScaleOnlyOrNoTransform = true,
            priority = CorePriority.NORMAL,
        )

    @Test
    public fun buildSnapshotCandidateFetchersReturnsEmptyAndSingleCleanly() {
        val fs = FakeFileSystem()
        val path = "/cached.0".toPath()
        fs.write(path) { writeUtf8("payload") }
        val snapshotWithPath = FakeSnapshot("payload", path)
        val snapshotWithoutPath = FakeSnapshot("payload", null)

        val emptyFetchers =
            buildSnapshotCandidateFetchers(
                snapshotWithPath,
                createHelper(CoreRegistry()),
                CoreDataSource.DATA_DISK_CACHE,
            )
        assertSame(emptyList(), emptyFetchers)

        val singleRegistry =
            CoreRegistry().apply {
                append(
                    BufferedSource::class,
                    String::class,
                    object : CoreResourceDecoder<BufferedSource, String> {
                        override fun handles(
                            source: BufferedSource,
                            options: CoreOptions,
                        ): Boolean = true

                        override fun decode(
                            source: BufferedSource,
                            width: Int,
                            height: Int,
                            options: CoreOptions,
                        ): CoreResource<String> = StringResource(source.readUtf8())
                    },
                )
            }
        val singleFetchers =
            buildSnapshotCandidateFetchers(
                snapshotWithoutPath,
                createHelper(singleRegistry),
                CoreDataSource.DATA_DISK_CACHE,
            )
        assertEquals(listOf(BufferedSource::class), singleFetchers.map { it.dataClass })
    }

    private fun <T : Any> CoreRegistry.appendConstDecoder(dataClass: KClass<T>, decoded: String) {
        append(
            dataClass,
            String::class,
            object : CoreResourceDecoder<T, String> {
                override fun handles(source: T, options: CoreOptions): Boolean = true

                override fun decode(
                    source: T,
                    width: Int,
                    height: Int,
                    options: CoreOptions,
                ): CoreResource<String> = StringResource(decoded)
            },
        )
    }

    @Test
    public fun buildSnapshotCandidateFetchersPreservesFallbacksAndPriorityOrder() {
        val fs = FakeFileSystem()
        val path = "/cached.0".toPath()
        fs.write(path) { writeUtf8("payload") }
        val snapshotWithPath = FakeSnapshot("payload", path)

        val fullRegistry =
            CoreRegistry().apply {
                append(
                    CoreDiskCache.Snapshot::class,
                    String::class,
                    SnapshotIdentityModelLoader.Factory(),
                )
                append(Path::class, Path::class, PathPassthroughModelLoader.Factory(fs))
                appendConstDecoder(String::class, "snapshot")
                appendConstDecoder(Path::class, "path")
                appendConstDecoder(BufferedSource::class, "source")
                appendConstDecoder(ByteArray::class, "bytes")
            }
        val orderedFetchers =
            buildSnapshotCandidateFetchers(
                snapshotWithPath,
                createHelper(fullRegistry),
                CoreDataSource.DATA_DISK_CACHE,
            )
        assertEquals(
            listOf(String::class, Path::class, BufferedSource::class, ByteArray::class),
            orderedFetchers.map { it.dataClass },
        )
    }

    @Test
    @Suppress("LongMethod")
    public fun diskCacheFallsBackToBufferedSourceAndByteArrayWhenPathDecoderDeclines() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val diskCache =
            CoreDiskLruCacheWrapper(
                fileSystem = fs,
                directory = "/data-cache-fallback".toPath(),
                maxSize = DISK_CACHE_BYTES,
                dispatcher = dispatcher,
            )
        val remoteFetchCount = AtomicInt(0)
        val pathDecodeCount = AtomicInt(0)
        val bufferedDecodeCount = AtomicInt(0)
        val byteArrayDecodeCount = AtomicInt(0)

        val core =
            GlideCore.Builder()
                .dispatchers(dispatchers)
                .diskCache(diskCache)
                .components {
                    append(
                        String::class,
                        BufferedSource::class,
                        object : CoreModelLoaderFactory<String, BufferedSource> {
                            override fun build(
                                multiFactory: CoreMultiModelLoaderFactory
                            ): CoreModelLoader<String, BufferedSource> =
                                object : CoreModelLoader<String, BufferedSource> {
                                    override fun buildLoadData(
                                        model: String,
                                        width: Int,
                                        height: Int,
                                        options: CoreOptions,
                                    ): CoreModelLoader.LoadData<BufferedSource> =
                                        CoreModelLoader.LoadData(
                                            sourceKey = CoreObjectKey(model),
                                            fetcher =
                                                object : CoreDataFetcher<BufferedSource> {
                                                    override fun loadData(
                                                        priority: CorePriority,
                                                        callback:
                                                            CoreDataFetcher.DataCallback<
                                                                in BufferedSource
                                                            >,
                                                    ) {
                                                        remoteFetchCount.incrementAndGet()
                                                        callback.onDataReady(
                                                            Buffer().writeUtf8(model)
                                                        )
                                                    }

                                                    override fun cleanup() = Unit

                                                    override fun cancel() = Unit

                                                    override val dataClass: KClass<BufferedSource> =
                                                        BufferedSource::class

                                                    override val dataSource: CoreDataSource =
                                                        CoreDataSource.REMOTE
                                                },
                                        )

                                    override fun handles(model: String): Boolean = true
                                }

                            override fun teardown() = Unit
                        },
                    )
                    append(Path::class, Path::class, PathPassthroughModelLoader.Factory(fs))
                    append(BufferedSource::class, BufferedSourceEncoder())
                    append(
                        Path::class,
                        String::class,
                        object : CoreResourceDecoder<Path, String> {
                            override fun handles(source: Path, options: CoreOptions): Boolean =
                                fs.read(source) { readUtf8().startsWith("PATH:") }

                            override fun decode(
                                source: Path,
                                width: Int,
                                height: Int,
                                options: CoreOptions,
                            ): CoreResource<String> {
                                pathDecodeCount.incrementAndGet()
                                return StringResource("path:${fs.read(source) { readUtf8() }}")
                            }
                        },
                    )
                    append(
                        BufferedSource::class,
                        String::class,
                        object : CoreResourceDecoder<BufferedSource, String> {
                            override fun handles(
                                source: BufferedSource,
                                options: CoreOptions,
                            ): Boolean = source.peek().readUtf8().startsWith("SVG:")

                            override fun decode(
                                source: BufferedSource,
                                width: Int,
                                height: Int,
                                options: CoreOptions,
                            ): CoreResource<String> {
                                bufferedDecodeCount.incrementAndGet()
                                return StringResource("svg:${source.readUtf8()}")
                            }
                        },
                    )
                    append(
                        ByteArray::class,
                        String::class,
                        object : CoreResourceDecoder<ByteArray, String> {
                            override fun handles(source: ByteArray, options: CoreOptions): Boolean =
                                source.decodeToString().startsWith("RAW:")

                            override fun decode(
                                source: ByteArray,
                                width: Int,
                                height: Int,
                                options: CoreOptions,
                            ): CoreResource<String> {
                                byteArrayDecodeCount.incrementAndGet()
                                return StringResource("raw:${source.decodeToString()}")
                            }
                        },
                    )
                }
                .build()

        try {
            val dataConfig =
                RequestConfig.Builder().diskCacheStrategy(CoreDiskCacheStrategy.DATA).build()

            // 1. Custom BufferedSource format (SVG) passes through OkioDiskLruCache (filePath !=
            //    null), declines Path decoder, and falls back to SnapshotBufferedSourceFetcher.
            val svgRemote =
                assertIs<GlideResult.Success<String>>(
                    core.execute(
                        ImageRequest.Builder("SVG:circle", String::class).config(dataConfig).build()
                    )
                )
            assertEquals("svg:SVG:circle", svgRemote.value)
            assertEquals(CoreDataSource.REMOTE, svgRemote.dataSource)
            svgRemote.release()

            core.clearMemory()
            val svgCached =
                assertIs<GlideResult.Success<String>>(
                    core.execute(
                        ImageRequest.Builder("SVG:circle", String::class).config(dataConfig).build()
                    )
                )
            assertEquals("svg:SVG:circle", svgCached.value)
            assertEquals(CoreDataSource.DATA_DISK_CACHE, svgCached.dataSource)
            svgCached.release()
            assertEquals(1, remoteFetchCount.value)
            assertEquals(0, pathDecodeCount.value)
            assertEquals(2, bufferedDecodeCount.value)

            // 2. Custom ByteArray format (RAW) declines both Path and BufferedSource decoders and
            //    falls back to SnapshotByteArrayFetcher.
            val rawRemote =
                assertIs<GlideResult.Success<String>>(
                    core.execute(
                        ImageRequest.Builder("RAW:bytes", String::class).config(dataConfig).build()
                    )
                )
            assertEquals("raw:RAW:bytes", rawRemote.value)
            assertEquals(CoreDataSource.REMOTE, rawRemote.dataSource)
            rawRemote.release()

            core.clearMemory()
            val rawCached =
                assertIs<GlideResult.Success<String>>(
                    core.execute(
                        ImageRequest.Builder("RAW:bytes", String::class).config(dataConfig).build()
                    )
                )
            assertEquals("raw:RAW:bytes", rawCached.value)
            assertEquals(CoreDataSource.DATA_DISK_CACHE, rawCached.dataSource)
            rawCached.release()
            assertEquals(2, byteArrayDecodeCount.value)

            // 3. Standard Path-handled format uses Path fetcher first without touching fallbacks.
            val pathRemote =
                assertIs<GlideResult.Success<String>>(
                    core.execute(
                        ImageRequest.Builder("PATH:raster", String::class)
                            .config(dataConfig)
                            .build()
                    )
                )
            assertEquals("path:PATH:raster", pathRemote.value)
            pathRemote.release()
            assertEquals(1, pathDecodeCount.value)
            assertEquals(2, bufferedDecodeCount.value)
            assertEquals(2, byteArrayDecodeCount.value)
        } finally {
            core.shutdown()
            diskCache.close()
            fs.checkNoOpenFiles()
        }
    }

    @Test
    @Suppress("LongMethod")
    public fun resourceCacheFallsBackToBufferedSourceWhenPathDecoderDeclines() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val diskCache =
            CoreDiskLruCacheWrapper(
                fileSystem = fs,
                directory = "/resource-cache-fallback".toPath(),
                maxSize = DISK_CACHE_BYTES,
                dispatcher = dispatcher,
            )
        val remoteFetchCount = AtomicInt(0)

        val core =
            GlideCore.Builder()
                .dispatchers(dispatchers)
                .diskCache(diskCache)
                .components {
                    append(
                        String::class,
                        BufferedSource::class,
                        object : CoreModelLoaderFactory<String, BufferedSource> {
                            override fun build(
                                multiFactory: CoreMultiModelLoaderFactory
                            ): CoreModelLoader<String, BufferedSource> =
                                object : CoreModelLoader<String, BufferedSource> {
                                    override fun buildLoadData(
                                        model: String,
                                        width: Int,
                                        height: Int,
                                        options: CoreOptions,
                                    ): CoreModelLoader.LoadData<BufferedSource> =
                                        CoreModelLoader.LoadData(
                                            sourceKey = CoreObjectKey(model),
                                            fetcher =
                                                object : CoreDataFetcher<BufferedSource> {
                                                    override fun loadData(
                                                        priority: CorePriority,
                                                        callback:
                                                            CoreDataFetcher.DataCallback<
                                                                in BufferedSource
                                                            >,
                                                    ) {
                                                        remoteFetchCount.incrementAndGet()
                                                        callback.onDataReady(
                                                            Buffer().writeUtf8(model)
                                                        )
                                                    }

                                                    override fun cleanup() = Unit

                                                    override fun cancel() = Unit

                                                    override val dataClass: KClass<BufferedSource> =
                                                        BufferedSource::class

                                                    override val dataSource: CoreDataSource =
                                                        CoreDataSource.REMOTE
                                                },
                                        )

                                    override fun handles(model: String): Boolean = true
                                }

                            override fun teardown() = Unit
                        },
                    )
                    append(Path::class, Path::class, PathPassthroughModelLoader.Factory(fs))
                    append(
                        Path::class,
                        String::class,
                        object : CoreResourceDecoder<Path, String> {
                            override fun handles(source: Path, options: CoreOptions): Boolean =
                                false

                            override fun decode(
                                source: Path,
                                width: Int,
                                height: Int,
                                options: CoreOptions,
                            ): CoreResource<String>? = null
                        },
                    )
                    append(
                        BufferedSource::class,
                        String::class,
                        object : CoreResourceDecoder<BufferedSource, String> {
                            override fun handles(
                                source: BufferedSource,
                                options: CoreOptions,
                            ): Boolean = !source.peek().exhausted()

                            override fun decode(
                                source: BufferedSource,
                                width: Int,
                                height: Int,
                                options: CoreOptions,
                            ): CoreResource<String> = StringResource(source.readUtf8())
                        },
                    )
                    append(
                        String::class,
                        object : CoreResourceEncoder<String> {
                            override fun getEncodeStrategy(
                                options: CoreOptions
                            ): CoreEncodeStrategy = CoreEncodeStrategy.TRANSFORMED

                            override fun encode(
                                data: CoreResource<String>,
                                sink: BufferedSink,
                                options: CoreOptions,
                            ): Boolean {
                                sink.writeUtf8("cached:${data.get()}")
                                return true
                            }
                        },
                    )
                }
                .build()

        try {
            val resourceConfig =
                RequestConfig.Builder().diskCacheStrategy(CoreDiskCacheStrategy.RESOURCE).build()
            val first =
                assertIs<GlideResult.Success<String>>(
                    core.execute(
                        ImageRequest.Builder("res-svg", String::class)
                            .config(resourceConfig)
                            .build()
                    )
                )
            assertEquals("res-svg", first.value)
            assertEquals(CoreDataSource.REMOTE, first.dataSource)
            first.release()

            core.clearMemory()
            val second =
                assertIs<GlideResult.Success<String>>(
                    core.execute(
                        ImageRequest.Builder("res-svg", String::class)
                            .config(resourceConfig)
                            .build()
                    )
                )
            assertEquals("cached:res-svg", second.value)
            assertEquals(CoreDataSource.RESOURCE_DISK_CACHE, second.dataSource)
            second.release()
            assertEquals(1, remoteFetchCount.value)
        } finally {
            core.shutdown()
            diskCache.close()
            fs.checkNoOpenFiles()
        }
    }

    private companion object {
        private const val TEST_DIM = 64
        private const val DISK_CACHE_BYTES = 1024L * 1024L
    }
}
