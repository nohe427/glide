@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.compose.resources

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.jetbrains.compose.resources.getSystemResourceEnvironment

class WasmDrawableResourceKeyAndFormatTest : DrawableResourceKeyAndFormatTest()

class WasmDrawableResourceIntegrationTest : DrawableResourceIntegrationTest()

class WasmDrawableResourceUiTest : BaseDrawableResourceUiIntegrationTest()

class WasmQualifiersTest {
    @Test
    fun resolveWasmSystemEnvironmentQualifiersUses96DpiBucketingAndExtensionSafeLocale() {
        jsEnsureTestWindowAndDocument()
        val saved = jsSaveWasmEnvState()
        try {
            jsSetWasmEnvState(dpr = 1.0, language = "en-US", isDark = false)
            val at1x = resolveWasmSystemEnvironmentQualifiers()
            assertEquals(DPI_LDPI, at1x.densityDpi)
            assertFalse(at1x.isDarkTheme)
            assertEquals("en", at1x.language)
            assertEquals("US", at1x.region)
            assertEquals(at1x, resolveQualifiersFromEnvironment(getSystemResourceEnvironment()))

            jsSetWasmEnvState(dpr = 2.0, language = "fr-u-ca-gregory", isDark = true)
            val at2x = resolveWasmSystemEnvironmentQualifiers()
            assertEquals(DPI_HDPI, at2x.densityDpi)
            assertTrue(at2x.isDarkTheme)
            assertEquals("fr", at2x.language)
            assertEquals("", at2x.script)
            assertEquals("", at2x.region)
            assertEquals(at2x, resolveQualifiersFromEnvironment(getSystemResourceEnvironment()))

            jsSetWasmEnvState(dpr = 3.0, language = "zh-u-nu-hant", isDark = false)
            val at3x = resolveWasmSystemEnvironmentQualifiers()
            assertEquals(DPI_XHDPI, at3x.densityDpi)
            assertFalse(at3x.isDarkTheme)
            assertEquals("zh", at3x.language)
            assertEquals("", at3x.script)
            assertEquals("", at3x.region)

            jsSetWasmEnvState(dpr = 0.0, language = "zh-Hans-TW-u-nu-latn", isDark = false)
            val invalidDpr = resolveWasmSystemEnvironmentQualifiers()
            assertEquals(DPI_LDPI, invalidDpr.densityDpi)
            assertEquals("zh", invalidDpr.language)
            assertEquals("Hans", invalidDpr.script)
            assertEquals("TW", invalidDpr.region)

            jsSetWasmEnvState(dpr = HUGE_DPR, language = "fr-u-ca-gregory", isDark = false)
            jsDisableIntl()
            val noIntlFallback = resolveWasmSystemEnvironmentQualifiers()
            assertEquals(DPI_XXXHDPI, noIntlFallback.densityDpi)
            assertEquals("fr", noIntlFallback.language)
            assertEquals("", noIntlFallback.script)
            assertEquals("", noIntlFallback.region)
        } finally {
            jsRestoreWasmEnvState(saved)
        }
    }

    private companion object {
        private const val DPI_LDPI = 120
        private const val DPI_HDPI = 240
        private const val DPI_XHDPI = 320
        private const val DPI_XXXHDPI = 640
        private const val HUGE_DPR = 1_000_000_000_000.0
    }
}

private fun jsSaveWasmEnvState(): JsAny =
    js(
        """({
            dpr: window.devicePixelRatio,
            language: window.navigator.language,
            matchMedia: window.matchMedia,
            intl: globalThis.Intl
        })"""
    )

private fun jsSetWasmEnvState(dpr: Double, language: String, isDark: Boolean): Unit =
    js(
        """{
            window.devicePixelRatio = dpr;
            window.navigator.language = language;
            window.matchMedia = (q) => ({
                matches: isDark,
                media: q,
                addListener: () => {},
                removeListener: () => {},
                addEventListener: () => {},
                removeEventListener: () => {}
            });
        }"""
    )

private fun jsDisableIntl(): Unit = js("{ globalThis.Intl = undefined; }")

private fun jsRestoreWasmEnvState(saved: JsAny): Unit =
    js(
        """{
            window.devicePixelRatio = saved.dpr;
            window.navigator.language = saved.language;
            window.matchMedia = saved.matchMedia;
            globalThis.Intl = saved.intl;
        }"""
    )
