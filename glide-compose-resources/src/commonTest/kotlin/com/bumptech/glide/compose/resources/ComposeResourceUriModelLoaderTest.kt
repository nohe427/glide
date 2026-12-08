package com.bumptech.glide.compose.resources

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.load.model.HttpUrlStringModelLoader
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.BufferedSource

class ComposeResourceUriModelLoaderTest {
    @Test
    fun isSupportedResourceUriAcceptsOnlyLocalAndPackagedComposeUris() {
        val accepted =
            listOf(
                "file:///android_asset/composeResources/sample/drawable/icon.png",
                "file:///android_asset/custom/icon.png",
                "file:/tmp/build/composeResources/sample/drawable/icon.png",
                "file:///Users/dev/My%20App/composeResources/sample/drawable/icon.png",
                "file:///Users/dev/My App/composeResources/sample/drawable/icon.png",
                "jar:file:/app/lib.jar!/composeResources/sample/drawable/icon.png",
                "jar:file:/app/my dir/lib.jar!/composeResources/sample/drawable/icon.png",
                "composeResources/sample/drawable/icon.png",
                "./composeResources/sample/drawable/icon.png",
                "  composeResources/sample/drawable/icon.png?v=1#top  ",
            )
        for (uri in accepted) {
            assertTrue(
                ComposeResourceUriModelLoader.isSupportedResourceUri(uri),
                "Expected supported Compose resource URI: $uri",
            )
        }

        val rejected =
            listOf(
                "http://localhost/composeResources/sample/drawable/icon.png",
                "https://cdn.example.com/composeResources/sample/drawable/icon.png",
                "HTTP://EXAMPLE.COM/composeResources/sample/drawable/icon.png",
                "https://example.com/icon.png",
                "file:///tmp/photo.png",
                "file:///Users/alice/My Photos/cat.png",
                "file:/tmp/compose/icon.png",
                "file:///tmp/mycomposeResources/icon.png",
                "file:///tmp/composeResources_old/icon.png",
                "file:///tmp/photo.png?redirect=/composeResources/a.png",
                "file:///tmp/photo.png#/composeResources/a.png",
                "jar:file:/app/lib.jar!/assets/icon.png",
                "data:image/png;base64,iVBORw0KGgo=",
                "/tmp/local/file.png",
                "",
                "   ",
            )
        for (uri in rejected) {
            assertFalse(
                ComposeResourceUriModelLoader.isSupportedResourceUri(uri),
                "Expected rejected non-Compose or HTTP URI: $uri",
            )
        }
    }

    @Test
    fun httpAndHttpsComposeResourcesUrlsRouteToHttpLoaderRegardlessOfRegistrationOrder() {
        val urls =
            listOf(
                "http://localhost/composeResources/sample/drawable/icon.png",
                "https://cdn.example.com/composeResources/sample/drawable/icon.png",
                "https://example.com/regular.png",
            )
        for (composeFirst in listOf(false, true)) {
            val uriReaderCalls = mutableListOf<String>()
            val httpUrlCalls = mutableListOf<CoreGlideUrl>()
            val core =
                buildRoutingTestCore(
                    composeFirst = composeFirst,
                    uriReader = { uri ->
                        uriReaderCalls += uri
                        FAKE_BYTES
                    },
                    httpUrlRecorder = { httpUrlCalls += it },
                )
            try {
                for (url in urls) {
                    val loaders = core.registry.getModelLoaders(url)
                    assertEquals(1, loaders.size, "composeFirst=$composeFirst url=$url")
                    assertIs<HttpUrlStringModelLoader>(loaders.single())
                    val loadData =
                        checkNotNull(
                            loaders.single().buildLoadData(url, SIZE_100, SIZE_100, CoreOptions())
                        )
                    assertEquals(CoreDataSource.REMOTE, loadData.fetcher.dataSource)
                }
                assertEquals(urls.map(::CoreGlideUrl), httpUrlCalls)
                assertTrue(uriReaderCalls.isEmpty())
            } finally {
                core.shutdown()
            }
        }
    }

    @Test
    fun generalFileUrisIncludingSpacesRouteToCustomFileLoaderRegardlessOfOrder() {
        val generalFileUris =
            listOf(
                "file:///Users/alice/My Photos/cat.png",
                "file:/tmp/my folder/photo.png",
                "file:/tmp/compose/icon.png",
            )
        for (composeFirst in listOf(false, true)) {
            val customCalls = mutableListOf<String>()
            val uriReaderCalls = mutableListOf<String>()
            val core =
                buildFileRoutingTestCore(
                    composeFirst = composeFirst,
                    uriReader = { uri ->
                        uriReaderCalls += uri
                        FAKE_BYTES
                    },
                    customFileLoaderFactory = recordingFileLoaderFactory { customCalls += it },
                )
            try {
                for (uri in generalFileUris) {
                    val loaders = core.registry.getModelLoaders(uri)
                    assertEquals(1, loaders.size, "composeFirst=$composeFirst uri=$uri")
                    assertFalse(loaders.single() is ComposeResourceUriModelLoader)
                    val loadData =
                        checkNotNull(
                            loaders.single().buildLoadData(uri, SIZE_100, SIZE_100, CoreOptions())
                        )
                    assertEquals(CoreDataSource.LOCAL, loadData.fetcher.dataSource)
                }
                assertEquals(generalFileUris, customCalls)
                assertTrue(uriReaderCalls.isEmpty())
            } finally {
                core.shutdown()
            }
        }
    }

    @Test
    fun composeResourcesModuleAppendsBehindPriorCoreFileLoaders() {
        val customCalls = mutableListOf<String>()
        val core =
            GlideCore.builder()
                .components {
                    // Notice: module components register before builder.components {}, so test
                    // direct registry append order via CoreRegistry directly.
                }
                .build()
        try {
            val registry = core.registry
            registry.append(
                String::class,
                BufferedSource::class,
                recordingFileLoaderFactory { customCalls += it },
            )
            ComposeResourcesGlideModule { FAKE_BYTES }.registerComponents(core, registry)

            val composeFileUri = "file:///tmp/my app/composeResources/sample/drawable/icon.png"
            val loaders = registry.getModelLoaders(composeFileUri)
            assertEquals(EXPECTED_TWO_LOADERS, loaders.size)
            assertFalse(loaders[0] is ComposeResourceUriModelLoader)
            assertIs<ComposeResourceUriModelLoader>(loaders[1])
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun composeBytesFetcherReportsRemoteDataSourceOnlyForHttpFallback() {
        val directLoader =
            ComposeResourceUriModelLoader(uriReader = { FAKE_BYTES }, externalLoadScope = null)
        assertFalse(directLoader.handles("https://example.com/composeResources/app/icon.png"))
        assertNull(
            directLoader.buildLoadData(
                "https://example.com/composeResources/app/icon.png",
                SIZE_100,
                SIZE_100,
                CoreOptions(),
            )
        )

        val localData =
            assertNotNull(
                directLoader.buildLoadData(
                    "file:///android_asset/composeResources/app/icon.png",
                    SIZE_100,
                    SIZE_100,
                    CoreOptions(),
                )
            )
        assertEquals(CoreDataSource.LOCAL, localData.fetcher.dataSource)

        val fallbackLoader =
            ComposeResourceUriModelLoader(
                uriReader = { FAKE_BYTES },
                externalLoadScope = null,
                allowHttpFallback = true,
            )
        assertTrue(fallbackLoader.handles("https://example.com/composeResources/app/icon.png"))
        assertFalse(fallbackLoader.handles("https://example.com/regular.png"))
        val remoteData =
            assertNotNull(
                fallbackLoader.buildLoadData(
                    "https://example.com/composeResources/app/icon.png",
                    SIZE_100,
                    SIZE_100,
                    CoreOptions(),
                )
            )
        assertEquals(CoreDataSource.REMOTE, remoteData.fetcher.dataSource)
    }

    @Test
    fun xmlVectorBufferedSourceDecoderDetectsVectorXmlAndIgnoresSvgAndRaster() {
        val decoder = XmlVectorBufferedSourceDecoder<Any>()
        val vectorXml =
            Buffer()
                .writeUtf8("<vector xmlns:android=\"http://schemas.android.com/apk/res/android\"/>")
        assertTrue(decoder.handles(vectorXml, CoreOptions()))
        assertFailsWith<XmlVectorResourceException> {
            decoder.decode(vectorXml, SIZE_100, SIZE_100, CoreOptions())
        }

        val animatedVectorWithBom =
            Buffer()
                .write(byteArrayOf(BOM_0, BOM_1, BOM_2))
                .writeUtf8("<?xml version=\"1.0\"?><!-- c --><animated-vector/>")
        assertTrue(decoder.handles(animatedVectorWithBom, CoreOptions()))

        val svgXml = Buffer().writeUtf8("<svg xmlns=\"http://www.w3.org/2000/svg\"/>")
        assertFalse(decoder.handles(svgXml, CoreOptions()))

        val pngHeader = Buffer().write(FAKE_BYTES)
        assertFalse(decoder.handles(pngHeader, CoreOptions()))
    }

    @Test
    fun factoryRespectsExistingHttpLoaderWhenBuilding() = runTest {
        val multiFactoryWithHttp = CoreMultiModelLoaderFactory()
        multiFactoryWithHttp.append(
            CoreGlideUrl::class,
            BufferedSource::class,
            fakeRemoteGlideUrlFactory {},
        )
        multiFactoryWithHttp.append(
            String::class,
            BufferedSource::class,
            HttpUrlStringModelLoader.Factory(),
        )
        val loaderFactory = ComposeResourceUriModelLoader.Factory()
        multiFactoryWithHttp.append(String::class, BufferedSource::class, loaderFactory)
        val loaders = multiFactoryWithHttp.build(String::class)
        val uriLoader = loaders.filterIsInstance<ComposeResourceUriModelLoader>().single()
        assertFalse(uriLoader.handles("http://localhost/composeResources/app/icon.png"))
    }

    private fun buildRoutingTestCore(
        composeFirst: Boolean,
        uriReader: ComposeResourceUriReader,
        httpUrlRecorder: (CoreGlideUrl) -> Unit,
    ): GlideCore =
        GlideCore.builder()
            .apply {
                if (composeFirst) {
                    registerModule(ComposeResourcesGlideModule(uriReader))
                }
                components {
                    replace(
                        CoreGlideUrl::class,
                        BufferedSource::class,
                        fakeRemoteGlideUrlFactory(httpUrlRecorder),
                    )
                    append(String::class, BufferedSource::class, HttpUrlStringModelLoader.Factory())
                }
                if (!composeFirst) {
                    registerModule(ComposeResourcesGlideModule(uriReader))
                }
            }
            .build()

    private fun buildFileRoutingTestCore(
        composeFirst: Boolean,
        uriReader: ComposeResourceUriReader,
        customFileLoaderFactory: CoreModelLoaderFactory<String, BufferedSource>,
    ): GlideCore =
        GlideCore.builder()
            .apply {
                if (composeFirst) {
                    registerModule(ComposeResourcesGlideModule(uriReader))
                }
                components { append(String::class, BufferedSource::class, customFileLoaderFactory) }
                if (!composeFirst) {
                    registerModule(ComposeResourcesGlideModule(uriReader))
                }
            }
            .build()

    private fun fakeRemoteGlideUrlFactory(
        recorder: (CoreGlideUrl) -> Unit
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
                    ): CoreModelLoader.LoadData<BufferedSource> {
                        recorder(model)
                        return CoreModelLoader.LoadData(
                            sourceKey = model,
                            fetcher = staticSourceFetcher(CoreDataSource.REMOTE),
                        )
                    }
                }

            override fun teardown() = Unit
        }

    private fun recordingFileLoaderFactory(
        recorder: (String) -> Unit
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
                    ): CoreModelLoader.LoadData<BufferedSource> {
                        recorder(model)
                        return CoreModelLoader.LoadData(
                            sourceKey = CoreObjectKey(model),
                            fetcher = staticSourceFetcher(CoreDataSource.LOCAL),
                        )
                    }
                }

            override fun teardown() = Unit
        }

    private fun staticSourceFetcher(source: CoreDataSource): CoreDataFetcher<BufferedSource> =
        object : CoreDataFetcher<BufferedSource> {
            override val dataClass: KClass<BufferedSource> = BufferedSource::class
            override val dataSource: CoreDataSource = source

            override fun loadData(
                priority: CorePriority,
                callback: CoreDataFetcher.DataCallback<in BufferedSource>,
            ) {
                callback.onDataReady(Buffer().write(FAKE_BYTES))
            }

            override fun cleanup() = Unit

            override fun cancel() = Unit
        }

    private companion object {
        private const val SIZE_100 = 100
        private const val EXPECTED_TWO_LOADERS = 2
        private const val BOM_0 = 0xEF.toByte()
        private const val BOM_1 = 0xBB.toByte()
        private const val BOM_2 = 0xBF.toByte()
        private val FAKE_BYTES =
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    }
}
