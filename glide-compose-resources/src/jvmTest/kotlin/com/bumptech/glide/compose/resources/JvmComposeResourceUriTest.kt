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
import com.bumptech.glide.core.load.engine.cache.Sha256Digest
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.request.target.CoreTarget
import java.nio.file.Files
import java.util.Locale
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.BufferedSource
import okio.Path.Companion.toOkioPath
import org.jetbrains.compose.resources.getSystemResourceEnvironment

class JvmUriRoutingIntegrationTest : BaseUriRoutingIntegrationTest()

class JvmComposeResourceUriReaderTest {
    @Test
    fun jvmUriReaderLoadsComposeResourcesWithSpacesWithoutUriCreateCrash() = runTest {
        val tempRoot = Files.createTempDirectory("glide compose spaces ")
        try {
            val bytes = TestRes.readBytes("drawable/test_raster.png")
            val resourceDir = tempRoot.resolve("my app/composeResources/sample/drawable")
            resourceDir.createDirectories()
            val imageFile = resourceDir.resolve("test_raster.png")
            imageFile.writeBytes(bytes)

            val reader = createDefaultComposeResourceUriReader()
            val encodedUri = imageFile.toUri().toString()
            val rawTripleSlashUri = "file://${imageFile.toAbsolutePath()}"
            val rawSingleSlashUri = "file:${imageFile.toAbsolutePath()}"

            assertContentEquals(bytes, reader.readUriBytes(encodedUri))
            assertContentEquals(bytes, reader.readUriBytes(rawTripleSlashUri))
            assertContentEquals(bytes, reader.readUriBytes(rawSingleSlashUri))

            val core = createPlatformTestGlideCore()
            try {
                for (uri in listOf(encodedUri, rawTripleSlashUri, rawSingleSlashUri)) {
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
        } finally {
            tempRoot.toFile().deleteRecursively()
        }
    }

    @Test
    fun jvmUriReaderLoadsJarComposeResourceWithSpacesAndRejectsHttpOrGeneralFile() = runTest {
        val tempRoot = Files.createTempDirectory("glide jar spaces ")
        try {
            val bytes = TestRes.readBytes("drawable/test_raster.png")
            val jarDir = tempRoot.resolve("jar dir").also { it.createDirectories() }
            val jarPath = jarDir.resolve("resources.jar")
            JarOutputStream(Files.newOutputStream(jarPath)).use { jar ->
                jar.putNextEntry(JarEntry("composeResources/sample/drawable/test_raster.png"))
                jar.write(bytes)
                jar.closeEntry()
            }

            val reader = createDefaultComposeResourceUriReader()
            val encodedJarUri =
                "jar:${jarPath.toUri()}!/composeResources/sample/drawable/test_raster.png"
            val unencodedJarUri =
                "jar:file:${jarPath.toAbsolutePath()}!/composeResources/sample/drawable/test_raster.png"
            assertContentEquals(bytes, reader.readUriBytes(encodedJarUri))
            assertContentEquals(bytes, reader.readUriBytes(unencodedJarUri))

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
            tempRoot.toFile().deleteRecursively()
        }
    }

    @Test
    fun jvmSystemQualifiersMatchSystemEnvironmentAcrossLocales() = runTest {
        val previousLocale = Locale.getDefault()
        try {
            val locales =
                listOf(
                    Locale.US,
                    Locale.FRANCE,
                    Locale.Builder().setLanguage("zh").setScript("Hans").setRegion("CN").build(),
                )
            for (locale in locales) {
                Locale.setDefault(locale)
                val systemEnv = getSystemResourceEnvironment()
                val expectedQualifiers = assertNotNull(resolveQualifiersFromEnvironment(systemEnv))
                assertEquals(expectedQualifiers, currentSystemDrawableResourceQualifiers())

                val modelKey = DrawableResourceModel(TestRes.drawable.test_raster).toKey()
                val envOnlyKey = DrawableResourceKey(TestRes.drawable.test_raster, systemEnv, null)
                assertEquals(envOnlyKey, modelKey)
                assertContentEquals(digestBytes(envOnlyKey), digestBytes(modelKey))
            }
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun jvmSystemQualifiersShareDiskCacheAcrossModelDirectAndEnvironmentLoads() = runTest {
        val previousLocale = Locale.getDefault()
        val core = createPlatformTestGlideCore()
        core.clearDiskCache()
        core.clearMemory()
        try {
            Locale.setDefault(Locale.FRANCE)
            assertResourceLoadSource(
                core,
                DrawableResourceModel(TestRes.drawable.test_raster),
                CoreDataSource.LOCAL,
            )
            core.clearMemory()
            assertResourceLoadSource(
                core,
                TestRes.drawable.test_raster,
                CoreDataSource.DATA_DISK_CACHE,
            )
            core.clearMemory()
            val envLoad =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(
                        ImageRequest.builder(TestRes.drawable.test_raster, PlatformImage::class)
                            .config {
                                override(CoreTarget.SIZE_ORIGINAL)
                                diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                                option(
                                    ComposeResourceOptions.RESOURCE_ENVIRONMENT,
                                    getSystemResourceEnvironment(),
                                )
                            }
                            .build()
                    )
                )
            try {
                assertEquals(CoreDataSource.DATA_DISK_CACHE, envLoad.dataSource)
            } finally {
                envLoad.release()
            }
        } finally {
            Locale.setDefault(previousLocale)
            core.clearDiskCache()
            core.shutdown()
        }
    }

    private suspend fun assertResourceLoadSource(
        core: com.bumptech.glide.core.GlideCore,
        model: Any,
        expectedSource: CoreDataSource,
    ) {
        val success =
            assertIs<GlideResult.Success<PlatformImage>>(
                core.execute(
                    ImageRequest.builder(model, PlatformImage::class)
                        .config {
                            override(CoreTarget.SIZE_ORIGINAL)
                            diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                        }
                        .build()
                )
            )
        try {
            assertEquals(expectedSource, success.dataSource)
        } finally {
            success.release()
        }
    }

    @Test
    fun jvmUriReaderDecodesMixedPercentSequencesHandlesBracketsAndRejectsUnsafeUris() = runTest {
        val tempRoot = Files.createTempDirectory("glide_jvm_brackets_")
        try {
            val bytes = TestRes.readBytes("drawable/test_raster.png")
            val resourceDir =
                tempRoot.resolve("dir [1]/my app/my sub/composeResources/sample/drawable")
            resourceDir.createDirectories()
            val imageFile = resourceDir.resolve("test_raster.png")
            imageFile.writeBytes(bytes)

            val fakeRemoteDir = tempRoot.resolve("attacker.com/composeResources/sample/drawable")
            fakeRemoteDir.createDirectories()
            fakeRemoteDir.resolve("test_raster.png").writeBytes(bytes)

            val reader = createDefaultComposeResourceUriReader()
            val mixedFileUri =
                "file://${tempRoot.toAbsolutePath()}/dir [1]/my app/my%20sub/" +
                    "composeResources/sample/drawable/test_raster.png"
            val localhostFileUri =
                "file://localhost${tempRoot.toAbsolutePath()}/dir%20%5B1%5D/my%20app/my%20sub/" +
                    "composeResources/sample/drawable/test_raster.png"
            assertContentEquals(bytes, reader.readUriBytes(mixedFileUri))
            assertContentEquals(bytes, reader.readUriBytes(localhostFileUri))

            val jarDir = tempRoot.resolve("jar [1]/my dir").also { it.createDirectories() }
            val jarPath = jarDir.resolve("resources.jar")
            JarOutputStream(Files.newOutputStream(jarPath)).use { jar ->
                jar.putNextEntry(JarEntry("composeResources/my app/drawable/test_raster.png"))
                jar.write(bytes)
                jar.closeEntry()
            }
            val mixedJarUri =
                "jar:file:${jarPath.toAbsolutePath()}!/" +
                    "composeResources/my%20app/drawable/test_raster.png"
            assertContentEquals(bytes, reader.readUriBytes(mixedJarUri))

            val unsafeUris =
                listOf(
                    "file://attacker.com${tempRoot.toAbsolutePath()}/attacker.com/" +
                        "composeResources/sample/drawable/test_raster.png",
                    "file://attacker.com/composeResources/sample/drawable/test_raster.png",
                    "file:////host/share/composeResources/sample/drawable/test_raster.png",
                    "file:///%2fhost/share/composeResources/sample/drawable/test_raster.png",
                    "file://${tempRoot.toAbsolutePath()}/composeResources/../../etc/passwd",
                    "file://${tempRoot.toAbsolutePath()}/composeResources/%2e%2e/etc/passwd",
                    "file://${tempRoot.toAbsolutePath()}/composeResources/a\\b.png",
                    "jar:file://attacker.com/lib.jar!/" +
                        "composeResources/sample/drawable/test_raster.png",
                    "jar:file:${jarPath.toAbsolutePath()}!/composeResources/../../secret.png",
                )
            for (unsafe in unsafeUris) {
                assertFailsWith<IllegalArgumentException>("Expected rejection for $unsafe") {
                    reader.readUriBytes(unsafe)
                }
            }
        } finally {
            tempRoot.toFile().deleteRecursively()
        }
    }

    @Test
    fun jvmXmlVectorPathDecoderSurfacesExceptionDirectlyAndFromDiskCache() = runTest {
        val tempRoot = Files.createTempDirectory("glide_jvm_xml_path_")
        val vectorBytes = TestRes.readBytes("drawable/test_vector.xml")
        val animatedBytes =
            "<animated-vector xmlns:android=\"http://schemas.android.com/apk/res/android\"/>"
                .encodeToByteArray()
        val vectorFile = tempRoot.resolve("vector.xml").apply { writeBytes(vectorBytes) }
        val animatedFile = tempRoot.resolve("animated.xml").apply { writeBytes(animatedBytes) }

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
            verifyXmlVectorPathsAndDiskCache(
                core,
                listOf(vectorFile.toOkioPath(), animatedFile.toOkioPath()),
            )
        } finally {
            core.clearDiskCache()
            core.shutdown()
            tempRoot.toFile().deleteRecursively()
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

    private fun digestBytes(key: DrawableResourceKey): ByteArray =
        Sha256Digest().also { key.updateDiskCacheKey(it) }.digest()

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
