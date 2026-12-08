@file:OptIn(ExperimentalResourceApi::class, InternalResourceApi::class, ExperimentalTestApi::class)

package com.bumptech.glide.compose.resources

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.cache.Sha256Digest
import com.bumptech.glide.core.request.target.CoreTarget
import java.lang.reflect.Proxy
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import okio.BufferedSource
import org.jetbrains.compose.resources.DensityQualifier
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.InternalResourceApi
import org.jetbrains.compose.resources.LanguageQualifier
import org.jetbrains.compose.resources.RegionQualifier
import org.jetbrains.compose.resources.ResourceEnvironment
import org.jetbrains.compose.resources.ResourceItem
import org.jetbrains.compose.resources.ScriptQualifier
import org.jetbrains.compose.resources.ThemeQualifier
import org.jetbrains.compose.resources.getSystemResourceEnvironment
import org.jetbrains.compose.resources.rememberResourceEnvironment

class JvmDrawableResourceIdentityAndKeyTest {
    @Test
    fun collidingResourceIdsProduceDistinctKeysDigestsAndDiskCacheEntries() = runTest {
        val env = getSystemResourceEnvironment()
        val qualifiers = assertNotNull(resolveQualifiersFromEnvironment(env))
        val resAa = collidingResource("drawable:colliding_Aa", "drawable/test_raster.png")
        val resBB =
            collidingResource("drawable:colliding_BB", "drawable-xxhdpi/test_density_raster.png")
        assertEquals(resAa.hashCode(), resBB.hashCode())
        assertNotEquals(resAa, resBB)

        val keyAa = DrawableResourceKey(resAa, env, qualifiers)
        val keyBB = DrawableResourceKey(resBB, env, qualifiers)
        assertNotEquals(keyAa, keyBB)
        assertFalse(digestBytes(keyAa).contentEquals(digestBytes(keyBB)))

        val mdpiBytes = TestRes.readBytes("drawable-mdpi/test_density_raster.png")
        val xxhdpiBytes = TestRes.readBytes("drawable-xxhdpi/test_density_raster.png")
        val core = createPlatformTestGlideCore {
            components {
                replace(
                    DrawableResource::class,
                    BufferedSource::class,
                    DrawableResourceModelLoader.Factory(
                        externalLoadScope = null,
                        bytesLoader = { _, resource ->
                            if (resource == resAa) mdpiBytes else xxhdpiBytes
                        },
                    ),
                )
            }
        }
        core.clearDiskCache()
        core.clearMemory()
        try {
            assertLoadResult(core, resAa, MDPI_DIM, CoreDataSource.LOCAL)
            core.clearMemory()
            assertLoadResult(core, resBB, XXHDPI_DIM, CoreDataSource.LOCAL)
            core.clearMemory()
            assertLoadResult(core, resAa, MDPI_DIM, CoreDataSource.DATA_DISK_CACHE)
        } finally {
            core.clearDiskCache()
            core.shutdown()
        }
    }

    @Test
    fun sameResourceIdWithDifferentItemsProducesDistinctKeysAndDigests() {
        val env = getSystemResourceEnvironment()
        val qualifiers = assertNotNull(resolveQualifiersFromEnvironment(env))
        val resLight =
            DrawableResource(
                id = "drawable:shared_id",
                items =
                    setOf(
                        ResourceItem(
                            qualifiers = emptySet(),
                            path = "composeResources/app/drawable/a.png",
                            offset = -1L,
                            size = -1L,
                        )
                    ),
            )
        val resDark =
            DrawableResource(
                id = "drawable:shared_id",
                items =
                    setOf(
                        ResourceItem(
                            qualifiers = setOf(ThemeQualifier.DARK),
                            path = "composeResources/app/drawable-dark/a.png",
                            offset = TEST_ITEM_OFFSET,
                            size = TEST_ITEM_SIZE,
                        )
                    ),
            )
        val keyLight = DrawableResourceKey(resLight, env, qualifiers)
        val keyDark = DrawableResourceKey(resDark, env, qualifiers)
        assertNotEquals(keyLight, keyDark)
        assertFalse(digestBytes(keyLight).contentEquals(digestBytes(keyDark)))
    }

    @Test
    fun nullQualifiersKeyDerivesCanonicalEnvironmentBytesAcrossLocaleAndDensityChanges() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val usEnv = getSystemResourceEnvironment()
            Locale.setDefault(Locale.FRANCE)
            val frEnv = getSystemResourceEnvironment()
            val usNullKey = DrawableResourceKey(TestRes.drawable.test_raster, usEnv, null)
            val frNullKey = DrawableResourceKey(TestRes.drawable.test_raster, frEnv, null)
            assertNotEquals(usNullKey, frNullKey)
            assertFalse(digestBytes(usNullKey).contentEquals(digestBytes(frNullKey)))

            val (resolvedMdpiEnv, resolvedXxhdpiEnv) = captureDensityEnvironments()
            val mdpiKey =
                DrawableResourceKey(TestRes.drawable.test_density_raster, resolvedMdpiEnv, null)
            val xxhdpiKey =
                DrawableResourceKey(TestRes.drawable.test_density_raster, resolvedXxhdpiEnv, null)
            assertNotEquals(mdpiKey, xxhdpiKey)
            assertFalse(digestBytes(mdpiKey).contentEquals(digestBytes(xxhdpiKey)))

            val explicitXxhdpiQualifiers =
                assertNotNull(resolveQualifiersFromEnvironment(resolvedXxhdpiEnv))
            assertEquals(DPI_XXHDPI, explicitXxhdpiQualifiers.densityDpi)
            val explicitXxhdpiKey =
                DrawableResourceKey(
                    TestRes.drawable.test_density_raster,
                    resolvedXxhdpiEnv,
                    explicitXxhdpiQualifiers,
                )
            assertContentEquals(digestBytes(explicitXxhdpiKey), digestBytes(xxhdpiKey))

            val loaderKey =
                loadKeyWithEnvironmentOnly(TestRes.drawable.test_density_raster, resolvedXxhdpiEnv)
            assertEquals(explicitXxhdpiQualifiers, loaderKey.qualifiers)
            assertContentEquals(digestBytes(explicitXxhdpiKey), digestBytes(loaderKey))
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun overriddenLocalComposeEnvironmentAlignsQualifiersForModelAndRequestManager() {
        val localComposeEnvironment = resolveLocalComposeEnvironment()
        val overrideEnv =
            createResourceEnvironment(
                language = "fr",
                region = "FR",
                theme = ThemeQualifier.DARK,
                density = DensityQualifier.XXHDPI,
            )
        val nonMatchingEnv =
            createResourceEnvironment(
                language = "en",
                region = "US",
                theme = ThemeQualifier.LIGHT,
                density = DensityQualifier.MDPI,
            )
        val expectedOverrideQualifiers =
            DrawableResourceQualifiers(
                densityDpi = DPI_XXHDPI,
                isDarkTheme = true,
                language = "fr",
                script = "",
                region = "FR",
            )
        val customComposeEnv = createComposeEnvironmentProxy(overrideEnv)
        val core = createPlatformTestGlideCore()
        var rememberedModel: DrawableResourceModel? = null
        var requestManager: GlideRequestManager? = null
        try {
            runComposeUiTest {
                setContent {
                    CompositionLocalProvider(
                        LocalDensity provides Density(DENSITY_MDPI),
                        localComposeEnvironment provides customComposeEnv,
                    ) {
                        rememberedModel =
                            rememberDrawableResourceModel(TestRes.drawable.test_density_raster)
                        requestManager = rememberGlideResourcesRequestManager(glideCore = core)
                    }
                }
                waitForIdle()
            }
            assertEquals(expectedOverrideQualifiers, assertNotNull(rememberedModel).qualifiers)
            assertManagerOptionsForOverride(
                manager = assertNotNull(requestManager),
                overrideEnv = overrideEnv,
                nonMatchingEnv = nonMatchingEnv,
                expectedQualifiers = expectedOverrideQualifiers,
            )
        } finally {
            core.shutdown()
        }
    }

    private fun createResourceEnvironment(
        language: String,
        region: String,
        theme: ThemeQualifier,
        density: DensityQualifier,
    ): ResourceEnvironment =
        ResourceEnvironment::class
            .java
            .constructors
            .single()
            .newInstance(
                LanguageQualifier(language),
                ScriptQualifier(""),
                RegionQualifier(region),
                theme,
                density,
            ) as ResourceEnvironment

    private fun createComposeEnvironmentProxy(environment: ResourceEnvironment): Any {
        val composeEnvClass = Class.forName("org.jetbrains.compose.resources.ComposeEnvironment")
        return Proxy.newProxyInstance(composeEnvClass.classLoader, arrayOf(composeEnvClass)) {
            proxy,
            method,
            args ->
            when (method.name) {
                "rememberEnvironment" -> environment
                "equals" -> proxy === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "TestComposeEnvironment($environment)"
                else -> error("Unexpected ComposeEnvironment method: ${method.name}")
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun resolveLocalComposeEnvironment(): ProvidableCompositionLocal<Any> =
        Class.forName("org.jetbrains.compose.resources.ResourceEnvironmentKt")
            .getMethod("getLocalComposeEnvironment")
            .invoke(null) as ProvidableCompositionLocal<Any>

    private fun assertManagerOptionsForOverride(
        manager: GlideRequestManager,
        overrideEnv: ResourceEnvironment,
        nonMatchingEnv: ResourceEnvironment,
        expectedQualifiers: DrawableResourceQualifiers,
    ) {
        val directQualifiers =
            manager
                .load(TestRes.drawable.test_density_raster)
                .config
                .options
                .get(ComposeResourceOptions.RESOURCE_QUALIFIERS)
        assertEquals(expectedQualifiers, directQualifiers)

        val matchingModelQualifiers =
            manager
                .load(
                    DrawableResourceModel(
                        TestRes.drawable.test_density_raster,
                        overrideEnv,
                        qualifiers = null,
                    )
                )
                .config
                .options
                .get(ComposeResourceOptions.RESOURCE_QUALIFIERS)
        assertEquals(expectedQualifiers, matchingModelQualifiers)

        val mismatchedModelQualifiers =
            manager
                .load(
                    DrawableResourceModel(
                        TestRes.drawable.test_density_raster,
                        nonMatchingEnv,
                        qualifiers = null,
                    )
                )
                .config
                .options
                .get(ComposeResourceOptions.RESOURCE_QUALIFIERS)
        assertNull(mismatchedModelQualifiers)
    }

    private fun collidingResource(id: String, relativePath: String): DrawableResource =
        DrawableResource(
            id = id,
            items =
                setOf(
                    ResourceItem(
                        qualifiers = emptySet(),
                        path = "composeResources/glide_test_resources/$relativePath",
                        offset = -1L,
                        size = -1L,
                    )
                ),
        )

    private fun captureDensityEnvironments(): Pair<ResourceEnvironment, ResourceEnvironment> {
        var mdpiEnv: ResourceEnvironment? = null
        var xxhdpiEnv: ResourceEnvironment? = null
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(DENSITY_MDPI)) {
                    mdpiEnv = rememberResourceEnvironment()
                }
                CompositionLocalProvider(LocalDensity provides Density(DENSITY_XXHDPI)) {
                    xxhdpiEnv = rememberResourceEnvironment()
                }
            }
            waitForIdle()
        }
        return assertNotNull(mdpiEnv) to assertNotNull(xxhdpiEnv)
    }

    private fun loadKeyWithEnvironmentOnly(
        resource: DrawableResource,
        environment: ResourceEnvironment,
    ): DrawableResourceKey {
        val options = CoreOptions().set(ComposeResourceOptions.RESOURCE_ENVIRONMENT, environment)
        val loadData =
            DrawableResourceModelLoader()
                .buildLoadData(
                    model = resource,
                    width = CoreTarget.SIZE_ORIGINAL,
                    height = CoreTarget.SIZE_ORIGINAL,
                    options = options,
                )
        return assertIs(loadData.sourceKey)
    }

    private suspend fun assertLoadResult(
        core: GlideCore,
        resource: DrawableResource,
        expectedWidth: Int,
        expectedSource: CoreDataSource,
    ) {
        val result =
            core.execute(
                ImageRequest.builder(resource, PlatformImage::class)
                    .config {
                        override(CoreTarget.SIZE_ORIGINAL)
                        diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                    }
                    .build()
            )
        val success = assertIs<GlideResult.Success<PlatformImage>>(result)
        try {
            assertEquals(expectedWidth, success.value.width)
            assertEquals(expectedSource, success.dataSource)
        } finally {
            success.release()
        }
    }

    private fun digestBytes(key: DrawableResourceKey): ByteArray =
        Sha256Digest().also { key.updateDiskCacheKey(it) }.digest()

    private companion object {
        private const val DENSITY_MDPI = 1.0f
        private const val DENSITY_XXHDPI = 3.0f
        private const val DPI_XXHDPI = 480
        private const val MDPI_DIM = 2
        private const val XXHDPI_DIM = 4
        private const val TEST_ITEM_OFFSET = 10L
        private const val TEST_ITEM_SIZE = 20L
    }
}
