package com.bumptech.glide.compose.resources

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.request.target.CoreTarget
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.BufferedSource
import okio.FileSystem
import okio.Path.Companion.toPath

class AppleUriRoutingIntegrationTest : BaseUriRoutingIntegrationTest()

class AppleComposeResourceUriReaderTest {
    @Test
    fun appleUriReaderLoadsComposeFileUrisWithSpacesAndRejectsHttpOrGeneralFile() = runTest {
        val bytes = TestRes.readBytes("drawable/test_raster.png")
        val fs = FileSystem.SYSTEM
        val tempRoot =
            (FileSystem.SYSTEM_TEMPORARY_DIRECTORY.toString() + "/glide_apple_spaces_test").toPath()
        val resourceDir = tempRoot / "my app" / "composeResources" / "sample" / "drawable"
        val imagePath = resourceDir / "test_raster.png"
        fs.createDirectories(resourceDir)
        fs.write(imagePath) { write(bytes) }
        try {
            val reader = createDefaultComposeResourceUriReader()
            val unencodedUri = "file://$imagePath"
            val encodedUri = "file://${imagePath.toString().replace(" ", "%20")}"

            assertContentEquals(bytes, reader.readUriBytes(unencodedUri))
            assertContentEquals(bytes, reader.readUriBytes(encodedUri))

            val core = createPlatformTestGlideCore()
            try {
                for (uri in listOf(unencodedUri, encodedUri)) {
                    val result =
                        core.execute(
                            ImageRequest.builder(uri, PlatformImage::class)
                                .config { override(CoreTarget.SIZE_ORIGINAL) }
                                .build()
                        )
                    val success = assertIs<GlideResult.Success<PlatformImage>>(result)
                    try {
                        assertEquals(CoreDataSource.LOCAL, success.dataSource)
                        assertEquals(RASTER_DIM, success.value.width)
                    } finally {
                        success.release()
                    }
                }
            } finally {
                core.clearDiskCache()
                core.shutdown()
            }

            assertFailsWith<IllegalArgumentException> {
                reader.readUriBytes("http://localhost/composeResources/sample/drawable/test.png")
            }
            assertFailsWith<IllegalArgumentException> {
                reader.readUriBytes("https://example.com/composeResources/sample/drawable/test.png")
            }
            assertFailsWith<IllegalArgumentException> {
                reader.readUriBytes("file:///tmp/my photos/image.png")
            }
        } finally {
            fs.deleteRecursively(tempRoot)
        }
    }

    @Test
    fun appleUriReaderDecodesMixedPercentSequencesHandlesBracketsAndRejectsUnsafeUris() = runTest {
        val bytes = TestRes.readBytes("drawable/test_raster.png")
        val fs = FileSystem.SYSTEM
        val tempRoot =
            (FileSystem.SYSTEM_TEMPORARY_DIRECTORY.toString() + "/glide_apple_brackets_test")
                .toPath()
        val resourceDir =
            tempRoot / "my app [1]" / "my sub" / "composeResources" / "sample" / "drawable"
        val imagePath = resourceDir / "test_raster.png"
        fs.createDirectories(resourceDir)
        fs.write(imagePath) { write(bytes) }
        try {
            val reader = createDefaultComposeResourceUriReader()
            val mixedUri =
                "file://$tempRoot/my app [1]/my%20sub/" +
                    "composeResources/sample/drawable/test_raster.png"
            val localhostUri =
                "file://localhost$tempRoot/my%20app%20%5B1%5D/my%20sub/" +
                    "composeResources/sample/drawable/test_raster.png"
            assertContentEquals(bytes, reader.readUriBytes(mixedUri))
            assertContentEquals(bytes, reader.readUriBytes(localhostUri))

            val unsafeUris =
                listOf(
                    "file://attacker.com/composeResources/sample/drawable/test_raster.png",
                    "file:////host/share/composeResources/sample/drawable/test_raster.png",
                    "file:///%2fhost/share/composeResources/sample/drawable/test_raster.png",
                    "file://$tempRoot/composeResources/../../etc/passwd",
                    "file://$tempRoot/composeResources/%2e%2e/etc/passwd",
                    "file://$tempRoot/composeResources/a\\b.png",
                )
            for (unsafe in unsafeUris) {
                assertFailsWith<IllegalArgumentException>("Expected rejection for $unsafe") {
                    reader.readUriBytes(unsafe)
                }
            }
        } finally {
            fs.deleteRecursively(tempRoot)
        }
    }

    @Test
    fun appleXmlVectorPathDecoderSurfacesExceptionDirectlyAndFromDiskCache() = runTest {
        val fs = FileSystem.SYSTEM
        val tempRoot =
            (FileSystem.SYSTEM_TEMPORARY_DIRECTORY.toString() + "/glide_apple_xml_path_test")
                .toPath()
        fs.createDirectories(tempRoot)
        val vectorBytes = TestRes.readBytes("drawable/test_vector.xml")
        val animatedBytes =
            "<animated-vector xmlns:android=\"http://schemas.android.com/apk/res/android\"/>"
                .encodeToByteArray()
        val vectorPath = (tempRoot / "vector.xml").also { p -> fs.write(p) { write(vectorBytes) } }
        val animatedPath =
            (tempRoot / "animated.xml").also { p -> fs.write(p) { write(animatedBytes) } }

        val core = createPlatformTestGlideCore {
            components {
                replace(
                    CoreGlideUrl::class,
                    BufferedSource::class,
                    fakeRemoteUrlLoaderFactory(vectorBytes),
                )
            }
        }
        core.clearDiskCache()
        core.clearMemory()
        try {
            verifyXmlVectorPathsAndDiskCache(core, listOf(vectorPath, animatedPath))
        } finally {
            core.clearDiskCache()
            core.shutdown()
            fs.deleteRecursively(tempRoot)
        }
    }

    private suspend fun verifyXmlVectorPathsAndDiskCache(
        core: com.bumptech.glide.core.GlideCore,
        xmlPaths: List<okio.Path>,
    ) {
        for (xmlPath in xmlPaths) {
            val failure =
                assertIs<GlideResult.Failure>(
                    core.execute(
                        ImageRequest.builder(xmlPath, PlatformImage::class)
                            .config { override(CoreTarget.SIZE_ORIGINAL) }
                            .build()
                    )
                )
            assertXmlVectorRootCause(failure.exception)
        }
        val remoteUrl = CoreGlideUrl("https://example.com/compose/vector.xml")
        val remoteRequest =
            ImageRequest.builder(remoteUrl, PlatformImage::class)
                .config {
                    override(CoreTarget.SIZE_ORIGINAL)
                    diskCacheStrategy(CoreDiskCacheStrategy.AUTOMATIC)
                }
                .build()
        val firstFailure = assertIs<GlideResult.Failure>(core.execute(remoteRequest))
        assertXmlVectorRootCause(firstFailure.exception)
        core.clearMemory()
        val cachedFailure = assertIs<GlideResult.Failure>(core.execute(remoteRequest))
        assertXmlVectorRootCause(cachedFailure.exception)
    }

    private fun assertXmlVectorRootCause(exception: CoreGlideException) {
        val causes = exception.getRootCauses().filterIsInstance<XmlVectorResourceException>()
        assertTrue(causes.isNotEmpty(), "Expected XmlVectorResourceException in $exception")
    }

    private fun fakeRemoteUrlLoaderFactory(
        bytes: ByteArray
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
