package com.bumptech.glide.compose.resources

import com.bumptech.glide.core.load.engine.cache.Sha256Digest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.resources.getSystemResourceEnvironment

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
        assertTrue(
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
        assertTrue(
            ComposeResourceUriModelLoader.isSupportedResourceUri(
                "http://localhost/composeResources/sample/drawable/icon.png"
            )
        )
        assertFalse(
            ComposeResourceUriModelLoader.isSupportedResourceUri("https://example.com/icon.png")
        )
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
