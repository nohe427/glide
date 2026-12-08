@file:OptIn(ExperimentalCoroutinesApi::class)
@file:Suppress("MagicNumber")

package com.bumptech.glide.compose

import androidx.compose.ui.layout.ContentScale
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreEncodeStrategy
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.CoreResourceEncoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.cache.CoreDiskCache
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.registry.MutableTypeHierarchy
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import okio.Path

class ByteArrayRequestDefaultsTest {
    @Test
    fun requestManagerLoadByteArrayDefaultsToNoneAndSkipMemoryCache() {
        val core = GlideCore.Builder().build()
        try {
            val manager = GlideRequestManager(core)
            val bytes = byteArrayOf(1, 2, 3, 4)

            val builder = manager.load(bytes)
            assertEquals(CoreDiskCacheStrategy.NONE, builder.config.diskCacheStrategy)
            assertFalse(builder.config.isMemoryCacheable)

            val imageRequest = builder.buildImageRequest()
            assertEquals(CoreDiskCacheStrategy.NONE, imageRequest.config.diskCacheStrategy)
            assertFalse(imageRequest.config.isMemoryCacheable)
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun builderOverridesAndSubsequentLoadsFollowLegacyContract() {
        val core = GlideCore.Builder().build()
        try {
            val manager = GlideRequestManager(core)
            val bytes = byteArrayOf(5, 6, 7, 8)
            val url = "https://example.com/photo.png"

            val overridden =
                manager
                    .load(bytes)
                    .diskCacheStrategy(CoreDiskCacheStrategy.ALL)
                    .skipMemoryCache(false)
            assertEquals(CoreDiskCacheStrategy.ALL, overridden.config.diskCacheStrategy)
            assertTrue(overridden.config.isMemoryCacheable)

            val reloadedBytesAfterExplicit = overridden.load(byteArrayOf(9, 10))
            assertEquals(
                CoreDiskCacheStrategy.ALL,
                reloadedBytesAfterExplicit.config.diskCacheStrategy,
            )
            assertTrue(reloadedBytesAfterExplicit.config.isMemoryCacheable)

            val reloadedUrlAfterImplicitBytes = manager.load(bytes).load(url)
            assertEquals(
                CoreDiskCacheStrategy.AUTOMATIC,
                reloadedUrlAfterImplicitBytes.config.diskCacheStrategy,
            )
            assertTrue(reloadedUrlAfterImplicitBytes.config.isMemoryCacheable)

            val explicitUrlThenBytes =
                manager
                    .load(url)
                    .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                    .skipMemoryCache(false)
                    .load(bytes)
            assertEquals(CoreDiskCacheStrategy.DATA, explicitUrlThenBytes.config.diskCacheStrategy)
            assertTrue(explicitUrlThenBytes.config.isMemoryCacheable)

            val viaRequestConfig =
                manager.load(bytes).requestConfig {
                    diskCacheStrategy(CoreDiskCacheStrategy.RESOURCE)
                    skipMemoryCache(false)
                }
            assertEquals(CoreDiskCacheStrategy.RESOURCE, viaRequestConfig.config.diskCacheStrategy)
            assertTrue(viaRequestConfig.config.isMemoryCacheable)
            assertEquals(
                CoreDiskCacheStrategy.RESOURCE,
                viaRequestConfig.load(byteArrayOf(11)).config.diskCacheStrategy,
            )
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun applyOptionsAndChildBuildersPreserveAndRestoreByteArrayDefaults() {
        val core = GlideCore.Builder().build()
        try {
            val manager = GlideRequestManager(core)
            val bytes = byteArrayOf(1, 3, 5, 7)

            val defaultOptions = GlideRequestOptions.DEFAULT
            val resizeOnlyOptions = GlideRequestOptions.builder().override(64).build()
            assertEquals(
                CoreDiskCacheStrategy.NONE,
                manager.load(bytes).apply(defaultOptions).config.diskCacheStrategy,
            )
            assertFalse(manager.load(bytes).apply(defaultOptions).config.isMemoryCacheable)
            assertEquals(
                CoreDiskCacheStrategy.NONE,
                manager.load(bytes).apply(resizeOnlyOptions).config.diskCacheStrategy,
            )
            assertFalse(manager.load(bytes).apply(resizeOnlyOptions).config.isMemoryCacheable)

            val overrideCacheOptions =
                GlideRequestOptions.builder()
                    .diskCacheStrategy(CoreDiskCacheStrategy.RESOURCE)
                    .build()
            val appliedOverride = manager.load(bytes).apply(overrideCacheOptions)
            assertEquals(CoreDiskCacheStrategy.RESOURCE, appliedOverride.config.diskCacheStrategy)
            assertEquals(
                CoreDiskCacheStrategy.RESOURCE,
                appliedOverride.load(byteArrayOf(2, 4)).config.diskCacheStrategy,
            )

            val thumbChild = manager.load("https://example.com/main.png").thumbnail(bytes)
            val thumbnailBuilder = assertNotNull(thumbChild.thumbnailBuilder)
            assertEquals(CoreDiskCacheStrategy.NONE, thumbnailBuilder.config.diskCacheStrategy)
            assertFalse(thumbnailBuilder.config.isMemoryCacheable)

            val errorChild = manager.load(bytes).error("https://example.com/err.png")
            val errorBuilder = assertNotNull(errorChild.errorBuilder)
            assertEquals(CoreDiskCacheStrategy.AUTOMATIC, errorBuilder.config.diskCacheStrategy)
            assertTrue(errorBuilder.config.isMemoryCacheable)

            val fallbackChild = manager.load(bytes).fallback("https://example.com/fallback.png")
            val fallbackBuilder = assertNotNull(fallbackChild.fallbackBuilder)
            assertEquals(CoreDiskCacheStrategy.AUTOMATIC, fallbackBuilder.config.diskCacheStrategy)
            assertTrue(fallbackBuilder.config.isMemoryCacheable)
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun requestManagerDefaultConfigRespectsNonDefaultManagerDefaultsForByteArray() {
        val core = GlideCore.Builder().build()
        try {
            val customDefaults =
                RequestConfig.builder()
                    .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                    .skipMemoryCache(true)
                    .build()
            val manager = GlideRequestManager(core, customDefaults)
            val builder = manager.load(byteArrayOf(42, 43))
            assertEquals(CoreDiskCacheStrategy.DATA, builder.config.diskCacheStrategy)
            assertFalse(builder.config.isMemoryCacheable)
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun executeByteArrayRequestSkipsCachesByDefaultAndCachesWhenOverridden() = runTest {
        val memoryCache = LruCoreMemoryCache(64 * 1024L)
        val diskCache = RecordingInMemoryDiskCache()
        var decodeCount = 0
        val core = createBytesTestCore(memoryCache, diskCache, testScheduler) { decodeCount++ }
        try {
            val manager = GlideRequestManager(core)
            val payload = byteArrayOf(7, 8, 9, 10)

            val firstDefault =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(manager.load(payload).buildImageRequest())
                )
            assertEquals(CoreDataSource.LOCAL, firstDefault.dataSource)
            firstDefault.release()
            testScheduler.advanceUntilIdle()
            assertEquals(0L, memoryCache.currentSize)
            assertEquals(0, diskCache.putCount)
            assertEquals(0, diskCache.getCount)

            val secondDefault =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(manager.load(payload).buildImageRequest())
                )
            assertEquals(CoreDataSource.LOCAL, secondDefault.dataSource)
            secondDefault.release()
            testScheduler.advanceUntilIdle()
            assertEquals(2, decodeCount)

            val explicitCachedRequest =
                manager
                    .load(payload)
                    .diskCacheStrategy(CoreDiskCacheStrategy.ALL)
                    .skipMemoryCache(false)
                    .buildImageRequest()
            val thirdOverridden =
                assertIs<GlideResult.Success<PlatformImage>>(core.execute(explicitCachedRequest))
            thirdOverridden.release()
            testScheduler.advanceUntilIdle()
            assertTrue(memoryCache.currentSize > 0L)
            assertTrue(diskCache.putCount > 0)

            val fourthMemoryHit =
                assertIs<GlideResult.Success<PlatformImage>>(core.execute(explicitCachedRequest))
            assertEquals(CoreDataSource.MEMORY_CACHE, fourthMemoryHit.dataSource)
            fourthMemoryHit.release()
            testScheduler.advanceUntilIdle()
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun glideRequestOptions_explicitStandardDefaultsOverrideByteArrayCacheDefaults() {
        val core = GlideCore.Builder().build()
        try {
            val manager = GlideRequestManager(core)
            val bytes = byteArrayOf(12, 13, 14, 15)

            val enableAllCaches = glideRequestOptions {
                diskCacheStrategy(CoreDiskCacheStrategy.AUTOMATIC)
                memoryCacheable(true)
            }
            assertNotEquals(GlideRequestOptions.DEFAULT, enableAllCaches)
            assertFalse(enableAllCaches.isEquivalentTo(GlideRequestOptions.DEFAULT))

            val appliedDirect = manager.load(bytes).apply(enableAllCaches)
            assertEquals(CoreDiskCacheStrategy.AUTOMATIC, appliedDirect.config.diskCacheStrategy)
            assertTrue(appliedDirect.config.isMemoryCacheable)

            val appliedViaApplyTo = enableAllCaches.applyTo(manager.load(bytes))
            assertEquals(
                CoreDiskCacheStrategy.AUTOMATIC,
                appliedViaApplyTo.config.diskCacheStrategy,
            )
            assertTrue(appliedViaApplyTo.config.isMemoryCacheable)

            val appliedLikeCompose =
                manager.load(bytes).applyContentScale(ContentScale.Fit).apply(enableAllCaches)
            assertEquals(
                CoreDiskCacheStrategy.AUTOMATIC,
                appliedLikeCompose.config.diskCacheStrategy,
            )
            assertTrue(appliedLikeCompose.config.isMemoryCacheable)
            assertEquals(
                CoreDiskCacheStrategy.AUTOMATIC,
                appliedLikeCompose.load(byteArrayOf(16)).config.diskCacheStrategy,
            )
            assertTrue(appliedLikeCompose.load(byteArrayOf(16)).config.isMemoryCacheable)
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun glideRequestOptions_partialAndDerivedDefaultsRespectByteArrayDefaults() {
        val core = GlideCore.Builder().build()
        try {
            val manager = GlideRequestManager(core)
            val bytes = byteArrayOf(12, 13, 14, 15)

            val diskOnly = glideRequestOptions {
                diskCacheStrategy(CoreDiskCacheStrategy.AUTOMATIC)
            }
            val appliedDiskOnly = manager.load(bytes).apply(diskOnly)
            assertEquals(CoreDiskCacheStrategy.AUTOMATIC, appliedDiskOnly.config.diskCacheStrategy)
            assertFalse(appliedDiskOnly.config.isMemoryCacheable)

            val memoryOnly = glideRequestOptions { skipMemoryCache(false) }
            val appliedMemoryOnly = manager.load(bytes).apply(memoryOnly)
            assertEquals(CoreDiskCacheStrategy.NONE, appliedMemoryOnly.config.diskCacheStrategy)
            assertTrue(appliedMemoryOnly.config.isMemoryCacheable)

            val derivedOverride = diskOnly.copy { override(48) }
            val appliedDerived = manager.load(bytes).apply(derivedOverride)
            assertEquals(CoreDiskCacheStrategy.AUTOMATIC, appliedDerived.config.diskCacheStrategy)
            assertFalse(appliedDerived.config.isMemoryCacheable)
            assertEquals(48, appliedDerived.config.overrideWidth)

            val thumbOverride =
                manager
                    .load("https://example.com/full.png")
                    .apply(
                        glideRequestOptions {
                            thumbnail(bytes) {
                                diskCacheStrategy(CoreDiskCacheStrategy.AUTOMATIC)
                                memoryCacheable(true)
                            }
                        }
                    )
            val thumbBuilder = assertNotNull(thumbOverride.thumbnailBuilder)
            assertEquals(CoreDiskCacheStrategy.AUTOMATIC, thumbBuilder.config.diskCacheStrategy)
            assertTrue(thumbBuilder.config.isMemoryCacheable)
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun executeByteArrayRequest_cachesWhenGlideRequestOptionsOverridesToStandardDefaults() =
        runTest {
            val memoryCache = LruCoreMemoryCache(64 * 1024L)
            val diskCache = RecordingInMemoryDiskCache()
            var decodeCount = 0
            val core = createBytesTestCore(memoryCache, diskCache, testScheduler) { decodeCount++ }
            try {
                val manager = GlideRequestManager(core)
                val payload = byteArrayOf(21, 22, 23, 24)
                val cacheOptions = glideRequestOptions {
                    diskCacheStrategy(CoreDiskCacheStrategy.AUTOMATIC)
                    memoryCacheable(true)
                }
                val cachedRequest =
                    manager
                        .load(payload)
                        .applyContentScale(ContentScale.Fit)
                        .apply(cacheOptions)
                        .buildImageRequest()

                val first =
                    assertIs<GlideResult.Success<PlatformImage>>(core.execute(cachedRequest))
                assertEquals(CoreDataSource.LOCAL, first.dataSource)
                first.release()
                testScheduler.advanceUntilIdle()
                assertTrue(memoryCache.currentSize > 0L)
                assertTrue(diskCache.putCount > 0)
                assertEquals(1, decodeCount)

                val second =
                    assertIs<GlideResult.Success<PlatformImage>>(core.execute(cachedRequest))
                assertEquals(CoreDataSource.MEMORY_CACHE, second.dataSource)
                second.release()
                testScheduler.advanceUntilIdle()
                assertEquals(1, decodeCount)
            } finally {
                core.shutdown()
            }
        }

    private fun createBytesTestCore(
        memoryCache: LruCoreMemoryCache,
        diskCache: RecordingInMemoryDiskCache,
        scheduler: TestCoroutineScheduler,
        onDecode: () -> Unit,
    ): GlideCore {
        val dispatcher = StandardTestDispatcher(scheduler)
        return GlideCore.Builder()
            .memoryCache(memoryCache)
            .diskCache(diskCache)
            .dispatchers(
                GlideDispatchers(
                    diskDispatcher = dispatcher,
                    sourceDispatcher = dispatcher,
                    sourceUnlimitedDispatcher = dispatcher,
                    animationDispatcher = dispatcher,
                )
            )
            .mainFrameScheduler { action -> action() }
            .components {
                (typeHierarchy as? MutableTypeHierarchy)?.registerSubtype(
                    FakeBytesImage::class,
                    PlatformImage::class,
                )
                append(ByteArray::class, ByteArray::class, PassthroughByteArrayLoaderFactory)
                append(
                    ByteArray::class,
                    FakeBytesImage::class,
                    object : CoreResourceDecoder<ByteArray, FakeBytesImage> {
                        override fun handles(source: ByteArray, options: CoreOptions): Boolean =
                            true

                        override fun decode(
                            source: ByteArray,
                            width: Int,
                            height: Int,
                            options: CoreOptions,
                        ): CoreResource<FakeBytesImage> {
                            onDecode()
                            return FakeBytesResource(FakeBytesImage(32, 32))
                        }
                    },
                )
                append(FakeBytesImage::class, FakeBytesResourceEncoder)
            }
            .build()
    }
}

private class FakeBytesImage(override val width: Int, override val height: Int) : PlatformImage {
    override val byteSize: Int = width * height * 4
}

private class FakeBytesResource(private val image: FakeBytesImage) : CoreResource<FakeBytesImage> {
    override val resourceClass: KClass<FakeBytesImage> = FakeBytesImage::class
    override val size: Int = image.byteSize

    override fun get(): FakeBytesImage = image

    override fun recycle() = Unit
}

private object FakeBytesResourceEncoder : CoreResourceEncoder<FakeBytesImage> {
    override fun getEncodeStrategy(options: CoreOptions): CoreEncodeStrategy =
        CoreEncodeStrategy.TRANSFORMED

    override fun encode(
        data: CoreResource<FakeBytesImage>,
        sink: BufferedSink,
        options: CoreOptions,
    ): Boolean {
        sink.writeInt(data.get().width)
        sink.writeInt(data.get().height)
        return true
    }
}

private object PassthroughByteArrayLoaderFactory : CoreModelLoaderFactory<ByteArray, ByteArray> {
    override fun build(
        multiFactory: CoreMultiModelLoaderFactory
    ): CoreModelLoader<ByteArray, ByteArray> =
        object : CoreModelLoader<ByteArray, ByteArray> {
            override fun handles(model: ByteArray): Boolean = true

            override fun buildLoadData(
                model: ByteArray,
                width: Int,
                height: Int,
                options: CoreOptions,
            ): CoreModelLoader.LoadData<ByteArray> =
                CoreModelLoader.LoadData(
                    sourceKey = CoreObjectKey(model.contentHashCode()),
                    fetcher =
                        object : CoreDataFetcher<ByteArray> {
                            override val dataClass: KClass<ByteArray> = ByteArray::class
                            override val dataSource: CoreDataSource = CoreDataSource.LOCAL

                            override fun loadData(
                                priority: com.bumptech.glide.core.CorePriority,
                                callback: CoreDataFetcher.DataCallback<in ByteArray>,
                            ) {
                                callback.onDataReady(model)
                            }

                            override fun cleanup() = Unit

                            override fun cancel() = Unit
                        },
                )
        }

    override fun teardown() = Unit
}

private class RecordingInMemoryDiskCache : CoreDiskCache {
    private val entries = LinkedHashMap<CoreKey, ByteArray>()
    var getCount: Int = 0
        private set

    var putCount: Int = 0
        private set

    override suspend fun get(key: CoreKey): CoreDiskCache.Snapshot? {
        getCount++
        val bytes = entries[key] ?: return null
        return object : CoreDiskCache.Snapshot {
            override val filePath: Path? = null

            override fun openSource(): BufferedSource = Buffer().write(bytes)

            override fun close() = Unit
        }
    }

    override suspend fun put(key: CoreKey, writer: suspend (BufferedSink) -> Boolean) {
        putCount++
        val buffer = Buffer()
        if (writer(buffer)) {
            entries[key] = buffer.readByteArray()
        }
    }

    override suspend fun delete(key: CoreKey) {
        entries.remove(key)
    }

    override suspend fun clear() {
        entries.clear()
    }
}
