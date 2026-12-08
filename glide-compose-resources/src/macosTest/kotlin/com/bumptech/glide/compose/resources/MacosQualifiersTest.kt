package com.bumptech.glide.compose.resources

import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.engine.cache.Sha256Digest
import com.bumptech.glide.core.request.target.CoreTarget
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.getSystemResourceEnvironment
import platform.Foundation.NSUserDefaults

class MacosQualifiersTest {
    @Test
    fun offMainThreadResolvesDarkThemeAndSystemDensityMatchingSystemEnvironment() = runTest {
        val defaults = NSUserDefaults.standardUserDefaults
        val hadPreviousValue = defaults.objectForKey(APPLE_INTERFACE_STYLE_KEY)
        try {
            defaults.setObject(DARK_INTERFACE_STYLE, forKey = APPLE_INTERFACE_STYLE_KEY)
            defaults.synchronize()

            val mainQualifiers = currentSystemDrawableResourceQualifiers()
            assertTrue(mainQualifiers.isDarkTheme)

            withContext(Dispatchers.Default) {
                val backgroundQualifiers = currentSystemDrawableResourceQualifiers()
                val backgroundEnv = getSystemResourceEnvironment()
                val loadData =
                    DrawableResourceModelLoader()
                        .buildLoadData(
                            model = TestRes.drawable.test_raster,
                            width = CoreTarget.SIZE_ORIGINAL,
                            height = CoreTarget.SIZE_ORIGINAL,
                            options = CoreOptions(),
                        )
                val key = assertIs<DrawableResourceKey>(loadData.sourceKey)

                assertTrue(backgroundQualifiers.isDarkTheme)
                assertEquals(mainQualifiers, backgroundQualifiers)
                assertEquals(mainQualifiers, resolveQualifiersFromEnvironment(backgroundEnv))
                assertEquals(mainQualifiers, key.qualifiers)

                val nullQualifiersKey =
                    DrawableResourceKey(
                        resource = TestRes.drawable.test_raster,
                        environment = backgroundEnv,
                        qualifiers = null,
                    )
                assertContentEquals(
                    Sha256Digest().also { key.updateDiskCacheKey(it) }.digest(),
                    Sha256Digest().also { nullQualifiersKey.updateDiskCacheKey(it) }.digest(),
                )
            }
        } finally {
            if (hadPreviousValue != null) {
                defaults.setObject(hadPreviousValue, forKey = APPLE_INTERFACE_STYLE_KEY)
            } else {
                defaults.removeObjectForKey(APPLE_INTERFACE_STYLE_KEY)
            }
            defaults.synchronize()
        }
    }

    private companion object {
        private const val APPLE_INTERFACE_STYLE_KEY = "AppleInterfaceStyle"
        private const val DARK_INTERFACE_STYLE = "Dark"
    }
}
