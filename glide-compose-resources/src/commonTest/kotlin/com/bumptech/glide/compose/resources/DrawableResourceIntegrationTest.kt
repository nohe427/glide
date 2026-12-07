package com.bumptech.glide.compose.resources

import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreImageType
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.load.resource.bitmap.CoreDefaultImageHeaderParser
import com.bumptech.glide.core.request.target.CoreTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import okio.BufferedSource
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.ResourceEnvironment
import org.jetbrains.compose.resources.getSystemResourceEnvironment

abstract class DrawableResourceIntegrationTest {
    @Test
    fun glideCoreLoadsDirectDrawableResourceAndWrapperModel() = runTest {
        withTestComposeResourcesEnvironment {
            val core = createPlatformTestGlideCore()
            try {
                val directResult =
                    core.execute(
                        ImageRequest.builder(TestRes.drawable.test_raster, PlatformImage::class)
                            .config { override(CoreTarget.SIZE_ORIGINAL) }
                            .build()
                    )
                val success = assertIs<GlideResult.Success<PlatformImage>>(directResult)
                try {
                    assertTrue(success.value.width > 0)
                    assertTrue(success.value.height > 0)
                } finally {
                    success.release()
                }

                val env = getSystemResourceEnvironment()
                val wrapper =
                    DrawableResourceModel(
                        resource = TestRes.drawable.test_raster,
                        environment = env,
                        qualifiers =
                            DrawableResourceQualifiers(
                                densityDpi = DPI_XXHDPI,
                                isDarkTheme = false,
                                language = "en",
                            ),
                    )
                val wrappedResult =
                    core.execute(
                        ImageRequest.builder(wrapper, PlatformImage::class)
                            .config { override(CoreTarget.SIZE_ORIGINAL) }
                            .build()
                    )
                val wrappedSuccess = assertIs<GlideResult.Success<PlatformImage>>(wrappedResult)
                try {
                    assertTrue(wrappedSuccess.value.width > 0)
                } finally {
                    wrappedSuccess.release()
                }
            } finally {
                core.clearDiskCache()
                core.shutdown()
            }
        }
    }

    @Test
    fun glideCoreLoadsResReadBytesAndResGetUri() = runTest {
        withTestComposeResourcesEnvironment {
            val core = createPlatformTestGlideCore()
            try {
                val bytes = TestRes.readBytes("drawable/test_raster.png")
                val imageType = CoreDefaultImageHeaderParser().getType(bytes)
                assertTrue(imageType == CoreImageType.PNG || imageType == CoreImageType.PNG_A)
                assertFalse(ComposeResourceFormatDetector.isXmlVector(bytes))

                val bytesResult =
                    core.execute(
                        ImageRequest.builder(bytes, PlatformImage::class)
                            .config { override(CoreTarget.SIZE_ORIGINAL) }
                            .build()
                    )
                val bytesSuccess = assertIs<GlideResult.Success<PlatformImage>>(bytesResult)
                try {
                    assertEquals(RASTER_DEFAULT_DIM, bytesSuccess.value.width)
                    assertEquals(RASTER_DEFAULT_DIM, bytesSuccess.value.height)
                } finally {
                    bytesSuccess.release()
                }

                val uri = TestRes.getUri("drawable/test_raster.png")
                val uriResult =
                    core.execute(
                        ImageRequest.builder(uri, PlatformImage::class)
                            .config { override(CoreTarget.SIZE_ORIGINAL) }
                            .build()
                    )
                val uriSuccess = assertIs<GlideResult.Success<PlatformImage>>(uriResult)
                try {
                    assertEquals(RASTER_DEFAULT_DIM, uriSuccess.value.width)
                    assertEquals(RASTER_DEFAULT_DIM, uriSuccess.value.height)
                } finally {
                    uriSuccess.release()
                }
            } finally {
                core.clearDiskCache()
                core.shutdown()
            }
        }
    }

    @Test
    fun composeResourceUriLoaderSupportsAndroidAssetAndCustomReader() = runTest {
        withTestComposeResourcesEnvironment {
            val bytes = TestRes.readBytes("drawable/test_raster.png")
            val recordedUris = mutableListOf<String>()
            val fakeModuleCore = createPlatformTestGlideCore {
                components {
                    replace(
                        String::class,
                        BufferedSource::class,
                        ComposeResourceUriModelLoader.Factory(
                            uriReader =
                                ComposeResourceUriReader { requested ->
                                    recordedUris += requested
                                    bytes
                                },
                            externalLoadScope = null,
                        ),
                    )
                }
            }
            try {
                val assetUri =
                    "file:///android_asset/composeResources/sample/drawable/test_raster.png"
                val assetResult =
                    fakeModuleCore.execute(
                        ImageRequest.builder(assetUri, PlatformImage::class)
                            .config { override(CoreTarget.SIZE_ORIGINAL) }
                            .build()
                    )
                val assetSuccess = assertIs<GlideResult.Success<PlatformImage>>(assetResult)
                assetSuccess.release()
                assertEquals(listOf(assetUri), recordedUris)
            } finally {
                fakeModuleCore.shutdown()
            }
        }
    }

    @Test
    fun memoryAndDiskCachesInvalidateAcrossDarkThemeDensityAndLocaleChanges() = runTest {
        withTestComposeResourcesEnvironment {
            val core = createPlatformTestGlideCore()
            core.clearDiskCache()
            core.clearMemory()
            try {
                val env = getSystemResourceEnvironment()
                val mdpiLightEn =
                    DrawableResourceQualifiers(DPI_MDPI, isDarkTheme = false, language = "en")
                val mdpiDarkEn =
                    DrawableResourceQualifiers(DPI_MDPI, isDarkTheme = true, language = "en")
                val xxhdpiLightEn =
                    DrawableResourceQualifiers(DPI_XXHDPI, isDarkTheme = false, language = "en")
                val mdpiLightFr =
                    DrawableResourceQualifiers(DPI_MDPI, isDarkTheme = false, language = "fr")

                val first = loadWithQualifiers(core, TestRes.drawable.test_raster, env, mdpiLightEn)
                assertEquals(CoreDataSource.LOCAL, first.dataSource)
                assertEquals(RASTER_DEFAULT_DIM, first.width)

                val memoryHit =
                    loadWithQualifiers(core, TestRes.drawable.test_raster, env, mdpiLightEn)
                assertEquals(CoreDataSource.MEMORY_CACHE, memoryHit.dataSource)

                core.clearMemory()
                val diskHit =
                    loadWithQualifiers(core, TestRes.drawable.test_raster, env, mdpiLightEn)
                assertEquals(CoreDataSource.DATA_DISK_CACHE, diskHit.dataSource)

                val darkMiss =
                    loadWithQualifiers(core, TestRes.drawable.test_raster, env, mdpiDarkEn)
                assertEquals(CoreDataSource.LOCAL, darkMiss.dataSource)

                val xxhdpiMiss =
                    loadWithQualifiers(core, TestRes.drawable.test_raster, env, xxhdpiLightEn)
                assertEquals(CoreDataSource.LOCAL, xxhdpiMiss.dataSource)

                val frenchMiss =
                    loadWithQualifiers(core, TestRes.drawable.test_raster, env, mdpiLightFr)
                assertEquals(CoreDataSource.LOCAL, frenchMiss.dataSource)
            } finally {
                core.clearDiskCache()
                core.shutdown()
            }
        }
    }

    @Test
    fun xmlVectorDrawableModelFailsWithInformativeXmlVectorExceptionRootCause() = runTest {
        withTestComposeResourcesEnvironment {
            val core = createPlatformTestGlideCore()
            try {
                val vectorBytes = TestRes.readBytes("drawable/test_vector.xml")
                assertTrue(ComposeResourceFormatDetector.isXmlVector(vectorBytes))

                val vectorResult =
                    core.execute(
                        ImageRequest.builder(TestRes.drawable.test_vector, PlatformImage::class)
                            .config { override(CoreTarget.SIZE_ORIGINAL) }
                            .build()
                    )
                val vectorFailure = assertIs<GlideResult.Failure>(vectorResult)
                assertXmlVectorRootCause(vectorFailure.exception)

                val bytesResult =
                    core.execute(
                        ImageRequest.builder(vectorBytes, PlatformImage::class)
                            .config { override(CoreTarget.SIZE_ORIGINAL) }
                            .build()
                    )
                val bytesFailure = assertIs<GlideResult.Failure>(bytesResult)
                assertXmlVectorRootCause(bytesFailure.exception)

                val vectorUri = TestRes.getUri("drawable/test_vector.xml")
                val uriResult =
                    core.execute(
                        ImageRequest.builder(vectorUri, PlatformImage::class)
                            .config { override(CoreTarget.SIZE_ORIGINAL) }
                            .build()
                    )
                val uriFailure = assertIs<GlideResult.Failure>(uriResult)
                assertXmlVectorRootCause(uriFailure.exception)
            } finally {
                core.clearDiskCache()
                core.shutdown()
            }
        }
    }

    @Test
    fun moduleRegistersDrawableResourceKeySubtypeInTypeHierarchyWithoutQualifiedName() = runTest {
        withTestComposeResourcesEnvironment {
            val core = createPlatformTestGlideCore()
            try {
                val hierarchy = core.registry.typeHierarchy
                assertTrue(hierarchy.isAssignableFrom(CoreKey::class, DrawableResourceKey::class))
                assertTrue(
                    core.registry.getModelLoaders(TestRes.drawable.test_raster).any {
                        it is DrawableResourceModelLoader
                    }
                )
            } finally {
                core.clearDiskCache()
                core.shutdown()
            }
        }
    }

    @Test
    fun directModelLoaderFallsBackToSystemQualifiersWhenOptionsAbsent() = runTest {
        withTestComposeResourcesEnvironment {
            val loader = DrawableResourceModelLoader()
            val loadData =
                loader.buildLoadData(
                    model = TestRes.drawable.test_raster,
                    width = CoreTarget.SIZE_ORIGINAL,
                    height = CoreTarget.SIZE_ORIGINAL,
                    options = CoreOptions(),
                )
            val key = assertIs<DrawableResourceKey>(loadData.sourceKey)
            assertEquals(currentSystemDrawableResourceQualifiers(), key.qualifiers)
        }
    }

    private suspend fun loadWithQualifiers(
        core: GlideCore,
        resource: DrawableResource,
        environment: ResourceEnvironment,
        qualifiers: DrawableResourceQualifiers,
    ): LoadedMetrics {
        val result =
            core.execute(
                ImageRequest.builder(resource, PlatformImage::class)
                    .config {
                        override(CoreTarget.SIZE_ORIGINAL)
                        diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                        option(ComposeResourceOptions.RESOURCE_ENVIRONMENT, environment)
                        option(ComposeResourceOptions.RESOURCE_QUALIFIERS, qualifiers)
                    }
                    .build()
            )
        val success = assertIs<GlideResult.Success<PlatformImage>>(result)
        return try {
            LoadedMetrics(
                width = success.value.width,
                height = success.value.height,
                dataSource = success.dataSource,
            )
        } finally {
            success.release()
        }
    }

    private fun assertXmlVectorRootCause(exception: CoreGlideException) {
        val xmlCauses = exception.getRootCauses().filterIsInstance<XmlVectorResourceException>()
        assertTrue(xmlCauses.isNotEmpty(), "Expected XmlVectorResourceException in $exception")
        val message = xmlCauses.first().message.orEmpty()
        assertTrue(message.contains("XML vector"))
        assertTrue(message.contains("painterResource") || message.contains("placeholder"))
    }

    private data class LoadedMetrics(
        val width: Int,
        val height: Int,
        val dataSource: CoreDataSource,
    )

    private companion object {
        private const val DPI_MDPI = 160
        private const val DPI_XXHDPI = 480
        private const val RASTER_DEFAULT_DIM = 2
    }
}
