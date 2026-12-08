@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.compose.resources

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.engine.cache.Sha256Digest
import com.bumptech.glide.core.request.target.CoreTarget
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.resources.ResourceEnvironment
import org.jetbrains.compose.resources.getSystemResourceEnvironment
import org.jetbrains.compose.resources.rememberResourceEnvironment

abstract class DrawableResourceKeyAndFormatTest {
    @Test
    fun qualifierDpiBucketingAndBcp47ParsingNormalizeExpectedValues() {
        assertEquals(DPI_LDPI, DrawableResourceQualifiers.bucketDpiFromDensity(DENSITY_LDPI))
        assertEquals(DPI_MDPI, DrawableResourceQualifiers.bucketDpiFromDensity(DENSITY_MDPI))
        assertEquals(DPI_HDPI, DrawableResourceQualifiers.bucketDpiFromDensity(DENSITY_HDPI))
        assertEquals(DPI_XHDPI, DrawableResourceQualifiers.bucketDpiFromDensity(DENSITY_XHDPI))
        assertEquals(DPI_XXHDPI, DrawableResourceQualifiers.bucketDpiFromDensity(DENSITY_XXHDPI))
        assertEquals(DPI_XXXHDPI, DrawableResourceQualifiers.bucketDpiFromDensity(DENSITY_XXXHDPI))

        assertEquals(DPI_MDPI, DrawableResourceQualifiers.bucketDpiFromValue(DPI_MDPI))
        assertEquals(DPI_XXHDPI, DrawableResourceQualifiers.bucketDpiFromValue(DPI_XXHDPI))

        val zhHansTw =
            DrawableResourceQualifiers.fromBcp47Tag(
                tag = "zh_hans-tw@numbers=hant",
                density = DENSITY_XHDPI,
                isDarkTheme = true,
            )
        assertEquals(DPI_XHDPI, zhHansTw.densityDpi)
        assertTrue(zhHansTw.isDarkTheme)
        assertEquals("zh", zhHansTw.language)
        assertEquals("Hans", zhHansTw.script)
        assertEquals("TW", zhHansTw.region)
    }

    @Test
    fun fromBcp47TagStopsAtSingletonExtensionSubtagsAndIgnoresNumericVariants() {
        val frExtension =
            DrawableResourceQualifiers.fromBcp47Tag(
                tag = "fr-u-ca-gregory",
                density = DENSITY_MDPI,
                isDarkTheme = false,
            )
        assertEquals("fr", frExtension.language)
        assertEquals("", frExtension.script)
        assertEquals("", frExtension.region)

        val zhExtension =
            DrawableResourceQualifiers.fromBcp47Tag(
                tag = "zh-u-nu-hant",
                density = DENSITY_MDPI,
                isDarkTheme = false,
            )
        assertEquals("zh", zhExtension.language)
        assertEquals("", zhExtension.script)
        assertEquals("", zhExtension.region)

        val transformedExtension =
            DrawableResourceQualifiers.fromBcp47Tag(
                tag = "en-Latn-t-fr-CA",
                density = DENSITY_XHDPI,
                isDarkTheme = true,
            )
        assertEquals("en", transformedExtension.language)
        assertEquals("Latn", transformedExtension.script)
        assertEquals("", transformedExtension.region)

        val privateUseExtension =
            DrawableResourceQualifiers.fromBcp47Tag(
                tag = "de-CH-x-private-ab",
                density = DENSITY_MDPI,
                isDarkTheme = false,
            )
        assertEquals("de", privateUseExtension.language)
        assertEquals("", privateUseExtension.script)
        assertEquals("CH", privateUseExtension.region)

        val unRegionWithExtension =
            DrawableResourceQualifiers.fromBcp47Tag(
                tag = "es-419-u-nu-latn",
                density = DENSITY_MDPI,
                isDarkTheme = false,
            )
        assertEquals("es", unRegionWithExtension.language)
        assertEquals("", unRegionWithExtension.script)
        assertEquals("419", unRegionWithExtension.region)

        val numericVariant =
            DrawableResourceQualifiers.fromBcp47Tag(
                tag = "de-CH-1996",
                density = DENSITY_MDPI,
                isDarkTheme = false,
            )
        assertEquals("de", numericVariant.language)
        assertEquals("", numericVariant.script)
        assertEquals("CH", numericVariant.region)
    }

    @Test
    fun drawableResourceKeyInvalidatesEqualityAndDiskDigestAcrossAllQualifiers() = runTest {
        withTestComposeResourcesEnvironment {
            val env = getSystemResourceEnvironment()
            val baseQualifiers =
                DrawableResourceQualifiers(
                    densityDpi = DPI_MDPI,
                    isDarkTheme = false,
                    language = "en",
                    script = "Latn",
                    region = "US",
                )
            val baseKey = DrawableResourceKey(TestRes.drawable.test_raster, env, baseQualifiers)
            val duplicateKey =
                DrawableResourceKey(
                    TestRes.drawable.test_raster,
                    env,
                    DrawableResourceQualifiers(
                        densityDpi = DPI_MDPI,
                        isDarkTheme = false,
                        language = "en",
                        script = "Latn",
                        region = "US",
                    ),
                )
            assertEquals(baseKey, duplicateKey)
            assertEquals(baseKey.hashCode(), duplicateKey.hashCode())
            assertContentEquals(digestBytes(baseKey), digestBytes(duplicateKey))

            val variants =
                listOf(
                    DrawableResourceKey(
                        TestRes.drawable.test_raster,
                        env,
                        DrawableResourceQualifiers(DPI_MDPI, true, "en", "Latn", "US"),
                    ),
                    DrawableResourceKey(
                        TestRes.drawable.test_raster,
                        env,
                        DrawableResourceQualifiers(DPI_XXHDPI, false, "en", "Latn", "US"),
                    ),
                    DrawableResourceKey(
                        TestRes.drawable.test_raster,
                        env,
                        DrawableResourceQualifiers(DPI_MDPI, false, "fr", "Latn", "US"),
                    ),
                    DrawableResourceKey(
                        TestRes.drawable.test_raster,
                        env,
                        DrawableResourceQualifiers(DPI_MDPI, false, "en", "Latn", "CA"),
                    ),
                )
            val baseDigest = digestBytes(baseKey)
            for (variant in variants) {
                assertNotEquals(baseKey, variant)
                assertFalse(baseDigest.contentEquals(digestBytes(variant)))
            }
        }
    }

    @Test
    fun xmlVectorDetectorIdentifiesAnimatedVectorWithBomAndComment() {
        val bomAnimatedVector =
            byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
                "<?xml version=\"1.0\"?><!-- note --><animated-vector/>".encodeToByteArray()
        assertTrue(ComposeResourceFormatDetector.isXmlVector(bomAnimatedVector))
        assertFalse(ComposeResourceFormatDetector.isXmlVector(byteArrayOf(1, 2, 3, 4)))
    }

    @Test
    fun supportedResourceUriMatcherRecognizesAllComposeResourceSchemes() {
        assertTrue(
            ComposeResourceUriModelLoader.isSupportedResourceUri(
                "file:///android_asset/composeResources/sample/drawable/icon.png"
            )
        )
        assertFalse(
            ComposeResourceUriModelLoader.isSupportedResourceUri("file:/tmp/compose/icon.png")
        )
        assertTrue(
            ComposeResourceUriModelLoader.isSupportedResourceUri(
                "jar:file:/app/lib.jar!/composeResources/sample/drawable/icon.png"
            )
        )
        assertTrue(
            ComposeResourceUriModelLoader.isSupportedResourceUri(
                "composeResources/sample/drawable/icon.png"
            )
        )
        assertTrue(
            ComposeResourceUriModelLoader.isSupportedResourceUri(
                "./composeResources/sample/drawable/icon.png"
            )
        )
        assertFalse(
            ComposeResourceUriModelLoader.isSupportedResourceUri(
                "http://localhost/composeResources/sample/drawable/icon.png"
            )
        )
        assertFalse(
            ComposeResourceUriModelLoader.isSupportedResourceUri("https://example.com/icon.png")
        )
    }

    @Test
    fun nullQualifiersKeyAndModelDeriveCanonicalDigestWithoutEnumHashCode() = runTest {
        withTestComposeResourcesEnvironment {
            val env = getSystemResourceEnvironment()
            val resolvedQualifiers = assertNotNull(resolveQualifiersFromEnvironment(env))
            val keyNullA = DrawableResourceKey(TestRes.drawable.test_raster, env, qualifiers = null)
            val keyNullB = DrawableResourceKey(TestRes.drawable.test_raster, env, qualifiers = null)
            val keyExplicit =
                DrawableResourceKey(TestRes.drawable.test_raster, env, resolvedQualifiers)
            val modelNull = DrawableResourceModel(TestRes.drawable.test_raster, env)

            assertEquals(keyNullA, keyNullB)
            assertEquals(keyNullA.hashCode(), keyNullB.hashCode())
            assertContentEquals(digestBytes(keyNullA), digestBytes(keyNullB))

            assertEquals(keyExplicit, keyNullA)
            assertEquals(keyExplicit.hashCode(), keyNullA.hashCode())
            assertContentEquals(digestBytes(keyExplicit), digestBytes(keyNullA))
            assertContentEquals(digestBytes(modelNull.toKey()), digestBytes(keyNullA))

            val flippedTheme =
                DrawableResourceQualifiers(
                    densityDpi = resolvedQualifiers.densityDpi,
                    isDarkTheme = !resolvedQualifiers.isDarkTheme,
                    language = resolvedQualifiers.language,
                    script = resolvedQualifiers.script,
                    region = resolvedQualifiers.region,
                )
            val differentKey = DrawableResourceKey(TestRes.drawable.test_raster, env, flippedTheme)
            assertNotEquals(keyNullA, differentKey)
            assertFalse(digestBytes(keyNullA).contentEquals(digestBytes(differentKey)))
        }
    }

    @Test
    fun modelLoaderWithResourceEnvironmentOptionAndNullQualifiersDerivesCanonicalKey() = runTest {
        withTestComposeResourcesEnvironment {
            val env = getSystemResourceEnvironment()
            val expectedQualifiers = assertNotNull(resolveQualifiersFromEnvironment(env))
            val loader = DrawableResourceModelLoader()

            val envOnlyOptions = CoreOptions().set(ComposeResourceOptions.RESOURCE_ENVIRONMENT, env)
            val directLoadData =
                loader.buildLoadData(
                    model = TestRes.drawable.test_raster,
                    width = CoreTarget.SIZE_ORIGINAL,
                    height = CoreTarget.SIZE_ORIGINAL,
                    options = envOnlyOptions,
                )
            val directKey = assertIs<DrawableResourceKey>(directLoadData.sourceKey)
            assertEquals(expectedQualifiers, directKey.qualifiers)
            assertContentEquals(
                digestBytes(DrawableResourceKey(TestRes.drawable.test_raster, env, null)),
                digestBytes(directKey),
            )

            val modelLoadData =
                loader.buildLoadData(
                    model = DrawableResourceModel(TestRes.drawable.test_raster, env),
                    width = CoreTarget.SIZE_ORIGINAL,
                    height = CoreTarget.SIZE_ORIGINAL,
                    options = CoreOptions(),
                )
            val modelKey = assertIs<DrawableResourceKey>(modelLoadData.sourceKey)
            assertEquals(expectedQualifiers, modelKey.qualifiers)
            assertContentEquals(digestBytes(directKey), digestBytes(modelKey))
        }
    }

    @Test
    fun rememberedEnvironmentQualifiersSupportNullQualifierKeysAcrossComposeDensityChanges() {
        val syncToken = installSyncTestEnvironment()
        try {
            runComposeUiTest {
                withTestComposeResourcesEnvironment {
                    var mdpiModel: DrawableResourceModel? = null
                    var xxhdpiModel: DrawableResourceModel? = null
                    setContent {
                        CompositionLocalProvider(LocalDensity provides Density(DENSITY_MDPI)) {
                            mdpiModel =
                                rememberDrawableResourceModel(TestRes.drawable.test_density_raster)
                        }
                        CompositionLocalProvider(LocalDensity provides Density(DENSITY_XXHDPI)) {
                            xxhdpiModel =
                                rememberDrawableResourceModel(TestRes.drawable.test_density_raster)
                        }
                    }
                    waitForIdle()
                    val firstModel = assertNotNull(mdpiModel)
                    val secondModel = assertNotNull(xxhdpiModel)
                    val firstNullKey =
                        DrawableResourceKey(
                            resource = firstModel.resource,
                            environment = firstModel.environment,
                            qualifiers = null,
                        )
                    val secondNullKey =
                        DrawableResourceKey(
                            resource = secondModel.resource,
                            environment = secondModel.environment,
                            qualifiers = null,
                        )

                    assertEquals(firstModel.toKey(), firstNullKey)
                    assertEquals(firstModel.toKey().hashCode(), firstNullKey.hashCode())
                    assertContentEquals(digestBytes(firstModel.toKey()), digestBytes(firstNullKey))

                    assertEquals(secondModel.toKey(), secondNullKey)
                    assertEquals(secondModel.toKey().hashCode(), secondNullKey.hashCode())
                    assertContentEquals(
                        digestBytes(secondModel.toKey()),
                        digestBytes(secondNullKey),
                    )

                    assertNotEquals(firstNullKey, secondNullKey)
                    assertFalse(digestBytes(firstNullKey).contentEquals(digestBytes(secondNullKey)))
                }
            }
        } finally {
            teardownSyncTestEnvironment(syncToken)
        }
    }

    @Test
    fun explicitQualifiersKeyAndModelHashCodesRemainInvariantWhenEnvironmentIsCachedLater() {
        val syncToken = installSyncTestEnvironment()
        try {
            runComposeUiTest {
                withTestComposeResourcesEnvironment {
                    var uncachedEnv: ResourceEnvironment? = null
                    var explicitQualifiers: DrawableResourceQualifiers? = null
                    setContent {
                        CompositionLocalProvider(LocalDensity provides Density(DENSITY_LDPI)) {
                            uncachedEnv = rememberResourceEnvironment()
                            explicitQualifiers = rememberCurrentDrawableResourceQualifiers()
                        }
                    }
                    waitForIdle()
                    val env = assertNotNull(uncachedEnv)
                    val qualifiers = assertNotNull(explicitQualifiers)

                    val keyBeforeCache =
                        DrawableResourceKey(TestRes.drawable.test_raster, env, qualifiers)
                    val modelBeforeCache =
                        DrawableResourceModel(TestRes.drawable.test_raster, env, qualifiers)

                    recordRememberedEnvironmentQualifiers(env, qualifiers)

                    val keyAfterCache =
                        DrawableResourceKey(TestRes.drawable.test_raster, env, qualifiers)
                    val modelAfterCache =
                        DrawableResourceModel(TestRes.drawable.test_raster, env, qualifiers)

                    assertEquals(keyBeforeCache, keyAfterCache)
                    assertEquals(keyBeforeCache.hashCode(), keyAfterCache.hashCode())
                    assertContentEquals(digestBytes(keyBeforeCache), digestBytes(keyAfterCache))

                    assertEquals(modelBeforeCache, modelAfterCache)
                    assertEquals(modelBeforeCache.hashCode(), modelAfterCache.hashCode())
                }
            }
        } finally {
            teardownSyncTestEnvironment(syncToken)
        }
    }

    private fun digestBytes(key: DrawableResourceKey): ByteArray =
        Sha256Digest().also { key.updateDiskCacheKey(it) }.digest()

    private companion object {
        private const val DENSITY_LDPI = 0.75f
        private const val DENSITY_MDPI = 1.0f
        private const val DENSITY_HDPI = 1.5f
        private const val DENSITY_XHDPI = 2.0f
        private const val DENSITY_XXHDPI = 3.0f
        private const val DENSITY_XXXHDPI = 4.0f
        private const val DPI_LDPI = 120
        private const val DPI_MDPI = 160
        private const val DPI_HDPI = 240
        private const val DPI_XHDPI = 320
        private const val DPI_XXHDPI = 480
        private const val DPI_XXXHDPI = 640
    }
}
