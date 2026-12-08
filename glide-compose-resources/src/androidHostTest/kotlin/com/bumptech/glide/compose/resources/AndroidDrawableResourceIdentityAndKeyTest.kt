@file:OptIn(ExperimentalResourceApi::class, InternalResourceApi::class)

package com.bumptech.glide.compose.resources

import android.content.res.Configuration
import android.content.res.Resources
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.cache.Sha256Digest
import com.bumptech.glide.core.request.target.CoreTarget
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.test.runTest
import okio.BufferedSource
import org.jetbrains.compose.resources.DensityQualifier
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.InternalResourceApi
import org.jetbrains.compose.resources.LanguageQualifier
import org.jetbrains.compose.resources.Qualifier
import org.jetbrains.compose.resources.RegionQualifier
import org.jetbrains.compose.resources.ResourceEnvironment
import org.jetbrains.compose.resources.ResourceItem
import org.jetbrains.compose.resources.ScriptQualifier
import org.jetbrains.compose.resources.ThemeQualifier
import org.jetbrains.compose.resources.getSystemResourceEnvironment
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ANDROID_ROBOLECTRIC_SDK])
class AndroidDrawableResourceIdentityAndKeyTest {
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
    fun nullQualifiersKeyDerivesCanonicalEnvironmentBytesAcrossThemeDensityAndLocale() {
        val systemResources = Resources.getSystem()
        val originalConfig = Configuration(systemResources.configuration)
        val originalLocale = Locale.getDefault()
        try {
            val lightMdpiEnv =
                captureConfiguredEnv(systemResources, originalConfig, false, DPI_MDPI, Locale.US)
            val darkXxhdpiEnv =
                captureConfiguredEnv(
                    systemResources,
                    originalConfig,
                    true,
                    DPI_XXHDPI,
                    Locale.FRANCE,
                )

            val lightKey = DrawableResourceKey(TestRes.drawable.test_raster, lightMdpiEnv, null)
            val darkKey = DrawableResourceKey(TestRes.drawable.test_raster, darkXxhdpiEnv, null)
            assertNotEquals(lightKey, darkKey)
            assertFalse(digestBytes(lightKey).contentEquals(digestBytes(darkKey)))

            val expectedDarkQualifiers =
                DrawableResourceQualifiers(
                    densityDpi = DPI_XXHDPI,
                    isDarkTheme = true,
                    language = Locale.FRANCE.language,
                    script = Locale.FRANCE.script,
                    region = Locale.FRANCE.country,
                )
            assertEquals(expectedDarkQualifiers, resolveQualifiersFromEnvironment(darkXxhdpiEnv))

            val explicitDarkKey =
                DrawableResourceKey(
                    TestRes.drawable.test_raster,
                    darkXxhdpiEnv,
                    expectedDarkQualifiers,
                )
            assertContentEquals(digestBytes(explicitDarkKey), digestBytes(darkKey))

            val loaderKey = loadKeyWithEnvironmentOnly(TestRes.drawable.test_raster, darkXxhdpiEnv)
            assertEquals(expectedDarkQualifiers, loaderKey.qualifiers)
            assertContentEquals(digestBytes(explicitDarkKey), digestBytes(loaderKey))
        } finally {
            systemResources.configuration.setTo(originalConfig)
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun resolveDrawableResourceIdentityPreservesDefaultEmptySetAndMinusOneMetadata() {
        val defaultRes =
            DrawableResource(
                id = "drawable:default_item",
                items =
                    setOf(
                        ResourceItem(
                            qualifiers = emptySet(),
                            path = "composeResources/app/drawable/default.png",
                            offset = -1L,
                            size = -1L,
                        )
                    ),
            )
        val defaultIdentity = assertNotNull(resolveDrawableResourceIdentity(defaultRes))
        assertEquals("drawable:default_item", defaultIdentity.id)
        assertEquals(
            listOf(
                "path=composeResources/app/drawable/default.png;offset=-1;size=-1;qualifiers=[]"
            ),
            defaultIdentity.itemsCanonical,
        )
    }

    @Test
    fun resolveDrawableResourceIdentityDistinguishesSwappedOffsetAndSize() {
        val qualifiers =
            setOf(
                LanguageQualifier("zh"),
                ScriptQualifier("Hans"),
                RegionQualifier("TW"),
                ThemeQualifier.DARK,
                DensityQualifier.XXHDPI,
            )
        val offsetFirstRes = packedResource(qualifiers, TEST_ITEM_OFFSET, TEST_ITEM_SIZE)
        val swappedRes = packedResource(qualifiers, TEST_ITEM_SIZE, TEST_ITEM_OFFSET)

        val identityA = assertNotNull(resolveDrawableResourceIdentity(offsetFirstRes))
        val identityB = assertNotNull(resolveDrawableResourceIdentity(swappedRes))
        assertNotEquals(identityA, identityB)
        assertEquals(
            listOf(
                "path=composeResources/app/drawable/packed.bin;offset=10;size=20;" +
                    "qualifiers=[dpi=480,lang=zh,region=TW,script=Hans,theme=dark]"
            ),
            identityA.itemsCanonical,
        )
        assertEquals(
            listOf(
                "path=composeResources/app/drawable/packed.bin;offset=20;size=10;" +
                    "qualifiers=[dpi=480,lang=zh,region=TW,script=Hans,theme=dark]"
            ),
            identityB.itemsCanonical,
        )

        val env = getSystemResourceEnvironment()
        val keyA = DrawableResourceKey(offsetFirstRes, env, null)
        val keyB = DrawableResourceKey(swappedRes, env, null)
        assertNotEquals(keyA, keyB)
        assertFalse(digestBytes(keyA).contentEquals(digestBytes(keyB)))
    }

    @Test
    fun resolveQualifiersFromEnvironmentReadsExplicitLocaleScriptRegionThemeAndDensity() {
        val systemResources = Resources.getSystem()
        val originalConfig = Configuration(systemResources.configuration)
        val originalLocale = Locale.getDefault()
        try {
            val zhHansTw =
                Locale.Builder().setLanguage("zh").setScript("Hans").setRegion("TW").build()
            val enLatnUs =
                Locale.Builder().setLanguage("en").setScript("Latn").setRegion("US").build()
            val lightMdpiEnv =
                captureConfiguredEnv(systemResources, originalConfig, false, DPI_MDPI, zhHansTw)
            val darkXxhdpiEnv =
                captureConfiguredEnv(systemResources, originalConfig, true, DPI_XXXHDPI, enLatnUs)

            assertEquals(
                DrawableResourceQualifiers(DPI_MDPI, false, "zh", "Hans", "TW"),
                resolveQualifiersFromEnvironment(lightMdpiEnv),
            )
            val expectedDark = DrawableResourceQualifiers(DPI_XXXHDPI, true, "en", "Latn", "US")
            assertEquals(expectedDark, resolveQualifiersFromEnvironment(darkXxhdpiEnv))

            val modelKey =
                DrawableResourceModel(TestRes.drawable.test_raster, darkXxhdpiEnv).toKey()
            val explicitKey =
                DrawableResourceKey(TestRes.drawable.test_raster, darkXxhdpiEnv, expectedDark)
            assertEquals(explicitKey, modelKey)
            assertContentEquals(digestBytes(explicitKey), digestBytes(modelKey))
        } finally {
            systemResources.configuration.setTo(originalConfig)
            Locale.setDefault(originalLocale)
        }
    }

    private companion object {
        private const val DPI_MDPI = 160
        private const val DPI_XXHDPI = 480
        private const val DPI_XXXHDPI = 640
        private const val MDPI_DIM = 2
        private const val XXHDPI_DIM = 4
        private const val TEST_ITEM_OFFSET = 10L
        private const val TEST_ITEM_SIZE = 20L
    }
}

private fun packedResource(qualifiers: Set<Qualifier>, offset: Long, size: Long): DrawableResource =
    DrawableResource(
        id = "drawable:packed",
        items =
            setOf(
                ResourceItem(
                    qualifiers = qualifiers,
                    path = "composeResources/app/drawable/packed.bin",
                    offset = offset,
                    size = size,
                )
            ),
    )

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

private fun captureConfiguredEnv(
    systemResources: Resources,
    baseConfig: Configuration,
    isDark: Boolean,
    targetDpi: Int,
    locale: Locale,
): ResourceEnvironment {
    val nightFlag = if (isDark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
    val updatedConfig =
        Configuration(baseConfig).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or nightFlag
            densityDpi = targetDpi
        }
    systemResources.configuration.setTo(updatedConfig)
    Locale.setDefault(locale)
    return getSystemResourceEnvironment()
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

private const val ANDROID_ROBOLECTRIC_SDK = 35
