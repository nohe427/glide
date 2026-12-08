package com.bumptech.glide.compose.resources

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.BufferedSource

abstract class BaseUriRoutingIntegrationTest {
    @Test
    fun httpAndHttpsComposeResourcesUrlsRouteToHttpLoaderAndRemoteDiskCache() = runTest {
        withTestComposeResourcesEnvironment {
            val pngBytes = TestRes.readBytes("drawable/test_raster.png")
            val requestedUrls = mutableListOf<String>()
            val core = createPlatformTestGlideCore {
                components {
                    replace(
                        CoreGlideUrl::class,
                        BufferedSource::class,
                        fakeRemoteUrlLoaderFactory(pngBytes) { url ->
                            requestedUrls += url.toStringUrl()
                        },
                    )
                }
            }
            core.clearDiskCache()
            core.clearMemory()
            try {
                val urls =
                    listOf(
                        "https://cdn.example.com/composeResources/sample/drawable/test_raster.png",
                        "http://localhost/composeResources/sample/drawable/test_raster.png",
                    )
                for (url in urls) {
                    assertUrlLoadsFromSource(core, url, CoreDataSource.REMOTE)
                }
                assertEquals(urls, requestedUrls)

                core.clearMemory()
                assertUrlLoadsFromSource(core, urls.first(), CoreDataSource.DATA_DISK_CACHE)
                assertEquals(urls, requestedUrls)
            } finally {
                core.clearDiskCache()
                core.shutdown()
            }
        }
    }

    private suspend fun assertUrlLoadsFromSource(
        core: com.bumptech.glide.core.GlideCore,
        url: String,
        expectedSource: CoreDataSource,
    ) {
        val result =
            core.execute(
                ImageRequest.builder(url, PlatformImage::class)
                    .config {
                        override(CoreTarget.SIZE_ORIGINAL)
                        diskCacheStrategy(CoreDiskCacheStrategy.AUTOMATIC)
                    }
                    .build()
            )
        val success = assertIs<GlideResult.Success<PlatformImage>>(result)
        try {
            assertEquals(expectedSource, success.dataSource)
            assertEquals(RASTER_DIM, success.value.width)
        } finally {
            success.release()
        }
    }

    @Test
    fun generalFileUriWithSpacesRoutesThroughCustomFileLoaderWithoutCrash() = runTest {
        withTestComposeResourcesEnvironment {
            val pngBytes = TestRes.readBytes("drawable/test_raster.png")
            val handledUris = mutableListOf<String>()
            val core = createPlatformTestGlideCore {
                components {
                    append(
                        String::class,
                        BufferedSource::class,
                        fakeFileLoaderFactory(pngBytes) { uri -> handledUris += uri },
                    )
                }
            }
            core.clearDiskCache()
            core.clearMemory()
            try {
                val fileUris =
                    listOf(
                        "file:///Users/alice/My Photos/holiday photo.png",
                        "file:/tmp/local folder/sample.png",
                    )
                for (uri in fileUris) {
                    val result =
                        core.execute(
                            ImageRequest.builder(uri, PlatformImage::class)
                                .config { override(CoreTarget.SIZE_ORIGINAL) }
                                .build()
                        )
                    val success = assertIs<GlideResult.Success<PlatformImage>>(result)
                    try {
                        assertEquals(CoreDataSource.LOCAL, success.dataSource)
                        assertTrue(success.value.width > 0)
                    } finally {
                        success.release()
                    }
                }
                assertEquals(fileUris, handledUris)
            } finally {
                core.clearDiskCache()
                core.shutdown()
            }
        }
    }

    @Test
    fun genuineComposeResourceUrisLoadThroughGlideCore() = runTest {
        withTestComposeResourcesEnvironment {
            val core = createPlatformTestGlideCore()
            core.clearDiskCache()
            core.clearMemory()
            try {
                val uris =
                    listOf(
                        TestRes.getUri("drawable/test_raster.png"),
                        "composeResources/glide_test_resources/drawable/test_raster.png",
                        "./composeResources/glide_test_resources/drawable/test_raster.png",
                    )
                for (uri in uris) {
                    val result =
                        core.execute(
                            ImageRequest.builder(uri, PlatformImage::class)
                                .config { override(CoreTarget.SIZE_ORIGINAL) }
                                .build()
                        )
                    val success = assertIs<GlideResult.Success<PlatformImage>>(result)
                    try {
                        assertEquals(RASTER_DIM, success.value.width)
                        assertEquals(RASTER_DIM, success.value.height)
                    } finally {
                        success.release()
                    }
                }
            } finally {
                core.clearDiskCache()
                core.shutdown()
            }
        }
    }

    @Test
    fun unsafeTraversalAndNonLocalFileUrisDoNotMatchComposeLoader() = runTest {
        withTestComposeResourcesEnvironment {
            val core = createPlatformTestGlideCore()
            core.clearDiskCache()
            core.clearMemory()
            try {
                val unsafeUris =
                    listOf(
                        "composeResources/../../drawable/test_raster.png",
                        "./composeResources/%2e%2e/drawable/test_raster.png",
                        "file:///tmp/composeResources/%2e%2e/test_raster.png",
                        "file://attacker.com/composeResources/glide_test_resources/" +
                            "drawable/test_raster.png",
                        "file:////host/share/composeResources/glide_test_resources/" +
                            "drawable/test_raster.png",
                    )
                for (uri in unsafeUris) {
                    assertFailsWith<CoreRegistry.NoModelLoaderAvailableException> {
                        core.registry.getModelLoaders(uri)
                    }
                    val result =
                        core.execute(
                            ImageRequest.builder(uri, PlatformImage::class)
                                .config { override(CoreTarget.SIZE_ORIGINAL) }
                                .build()
                        )
                    assertIs<GlideResult.Failure>(result)
                }
            } finally {
                core.clearDiskCache()
                core.shutdown()
            }
        }
    }

    private fun fakeRemoteUrlLoaderFactory(
        bytes: ByteArray,
        onBuild: (CoreGlideUrl) -> Unit,
    ): CoreModelLoaderFactory<CoreGlideUrl, BufferedSource> =
        object : CoreModelLoaderFactory<CoreGlideUrl, BufferedSource> {
            override fun build(
                multiFactory: CoreMultiModelLoaderFactory
            ): CoreModelLoader<CoreGlideUrl, BufferedSource> =
                object : CoreModelLoader<CoreGlideUrl, BufferedSource> {
                    override fun handles(model: CoreGlideUrl): Boolean = true

                    override fun buildLoadData(
                        model: CoreGlideUrl,
                        width: Int,
                        height: Int,
                        options: CoreOptions,
                    ): CoreModelLoader.LoadData<BufferedSource> =
                        CoreModelLoader.LoadData(
                            sourceKey = model,
                            fetcher =
                                object : CoreDataFetcher<BufferedSource> {
                                    override val dataClass: KClass<BufferedSource> =
                                        BufferedSource::class
                                    override val dataSource: CoreDataSource = CoreDataSource.REMOTE

                                    override fun loadData(
                                        priority: CorePriority,
                                        callback: CoreDataFetcher.DataCallback<in BufferedSource>,
                                    ) {
                                        onBuild(model)
                                        callback.onDataReady(Buffer().write(bytes))
                                    }

                                    override fun cleanup() = Unit

                                    override fun cancel() = Unit
                                },
                        )
                }

            override fun teardown() = Unit
        }

    private fun fakeFileLoaderFactory(
        bytes: ByteArray,
        onBuild: (String) -> Unit,
    ): CoreModelLoaderFactory<String, BufferedSource> =
        object : CoreModelLoaderFactory<String, BufferedSource> {
            override fun build(
                multiFactory: CoreMultiModelLoaderFactory
            ): CoreModelLoader<String, BufferedSource> =
                object : CoreModelLoader<String, BufferedSource> {
                    override fun handles(model: String): Boolean =
                        model.startsWith("file:", ignoreCase = true)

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
                                    override val dataClass: KClass<BufferedSource> =
                                        BufferedSource::class
                                    override val dataSource: CoreDataSource = CoreDataSource.LOCAL

                                    override fun loadData(
                                        priority: CorePriority,
                                        callback: CoreDataFetcher.DataCallback<in BufferedSource>,
                                    ) {
                                        onBuild(model)
                                        callback.onDataReady(Buffer().write(bytes))
                                    }

                                    override fun cleanup() = Unit

                                    override fun cancel() = Unit
                                },
                        )
                }

            override fun teardown() = Unit
        }

    private companion object {
        private const val RASTER_DIM = 2
    }
}
