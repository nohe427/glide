@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.compose.resources

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.ResourceEnvironment
import org.jetbrains.compose.resources.getSystemResourceEnvironment

private const val CSS_DPI_PER_PIXEL_RATIO = 96

internal actual fun resolveDrawableResourceIdentity(
    resource: DrawableResource
): DrawableResourceIdentity? = null

internal actual fun resolveQualifiersFromEnvironment(
    environment: ResourceEnvironment
): DrawableResourceQualifiers? =
    if (environment == getSystemResourceEnvironment()) {
        resolveWasmSystemEnvironmentQualifiers()
    } else {
        findRememberedEnvironmentQualifiers(environment)
    }

private fun resolveWasmSystemEnvironmentQualifiers(): DrawableResourceQualifiers {
    val rawDensity = jsSystemDevicePixelRatio()
    val dpi =
        if (rawDensity > 0.0 && rawDensity.isFinite()) {
            (rawDensity * CSS_DPI_PER_PIXEL_RATIO).toInt()
        } else {
            CSS_DPI_PER_PIXEL_RATIO
        }
    val parsed =
        DrawableResourceQualifiers.fromBcp47Tag(
            tag = jsSystemLanguageTag(),
            density = 1.0f,
            isDarkTheme = jsSystemPrefersDarkTheme(),
        )
    return DrawableResourceQualifiers.fromDpi(
        dpi = dpi,
        isDarkTheme = parsed.isDarkTheme,
        language = jsIntlLocaleLanguage().ifEmpty { parsed.language },
        script = jsIntlLocaleScript().ifEmpty { parsed.script },
        region = jsIntlLocaleRegion().ifEmpty { parsed.region },
    )
}

private fun jsSystemDevicePixelRatio(): Double =
    js(
        "typeof window !== 'undefined' && typeof window.devicePixelRatio === 'number' ? " +
            "window.devicePixelRatio : 1.0"
    )

private fun jsSystemPrefersDarkTheme(): Boolean =
    js(
        "typeof window !== 'undefined' && typeof window.matchMedia === 'function' ? " +
            "Boolean(window.matchMedia('(prefers-color-scheme: dark)').matches) : false"
    )

private fun jsSystemLanguageTag(): String =
    js(
        "typeof window !== 'undefined' && window.navigator && " +
            "typeof window.navigator.language === 'string' ? window.navigator.language : 'en'"
    )

private fun jsIntlLocaleLanguage(): String =
    js(
        "(() => { try { const tag = typeof window !== 'undefined' && window.navigator && " +
            "window.navigator.language; return tag && typeof Intl !== 'undefined' && " +
            "typeof Intl.Locale === 'function' ? (new Intl.Locale(tag).language || '') : ''; " +
            "} catch (_) { return ''; } })()"
    )

private fun jsIntlLocaleScript(): String =
    js(
        "(() => { try { const tag = typeof window !== 'undefined' && window.navigator && " +
            "window.navigator.language; return tag && typeof Intl !== 'undefined' && " +
            "typeof Intl.Locale === 'function' ? (new Intl.Locale(tag).script || '') : ''; " +
            "} catch (_) { return ''; } })()"
    )

private fun jsIntlLocaleRegion(): String =
    js(
        "(() => { try { const tag = typeof window !== 'undefined' && window.navigator && " +
            "window.navigator.language; return tag && typeof Intl !== 'undefined' && " +
            "typeof Intl.Locale === 'function' ? (new Intl.Locale(tag).region || '') : ''; " +
            "} catch (_) { return ''; } })()"
    )
