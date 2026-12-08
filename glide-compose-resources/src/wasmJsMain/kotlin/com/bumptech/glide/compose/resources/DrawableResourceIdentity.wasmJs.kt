@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.compose.resources

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.ResourceEnvironment
import org.jetbrains.compose.resources.getSystemResourceEnvironment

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

internal fun resolveWasmSystemEnvironmentQualifiers(): DrawableResourceQualifiers {
    val snapshot = jsSystemEnvironmentSnapshot()
    val dpi = snapshot.dpi
    val isDarkTheme = snapshot.isDark
    return if (snapshot.hasIntl) {
        DrawableResourceQualifiers.fromDpi(
            dpi = dpi,
            isDarkTheme = isDarkTheme,
            language = snapshot.language,
            script = snapshot.script,
            region = snapshot.region,
        )
    } else {
        DrawableResourceQualifiers.fromBcp47TagWithDpi(
            tag = snapshot.tag,
            dpi = dpi,
            isDarkTheme = isDarkTheme,
        )
    }
}

private external interface WasmSystemEnvironmentSnapshot : JsAny {
    val dpi: Int
    val isDark: Boolean
    val hasIntl: Boolean
    val tag: String
    val language: String
    val script: String
    val region: String
}

private fun jsSystemEnvironmentSnapshot(): WasmSystemEnvironmentSnapshot =
    js(
        """(() => {
            const hasWin = typeof window !== 'undefined';
            const raw = hasWin && typeof window.devicePixelRatio === 'number'
                ? window.devicePixelRatio : 1.0;
            const dpi = raw > 0 && Number.isFinite(raw)
                ? Math.min(Math.trunc(raw * 96), 640) : 96;
            const isDark = hasWin && typeof window.matchMedia === 'function'
                ? Boolean(window.matchMedia('(prefers-color-scheme: dark)').matches) : false;
            const tag = hasWin && window.navigator && typeof window.navigator.language === 'string'
                ? window.navigator.language : 'en';
            let language = '';
            let script = '';
            let region = '';
            let hasIntl = false;
            try {
                if (tag && typeof Intl !== 'undefined' && typeof Intl.Locale === 'function') {
                    const loc = new Intl.Locale(tag);
                    language = loc.language || '';
                    script = loc.script || '';
                    region = loc.region || '';
                    hasIntl = language.length > 0;
                }
            } catch (_) {}
            return { dpi, isDark, hasIntl, tag, language, script, region };
        })()"""
    )
