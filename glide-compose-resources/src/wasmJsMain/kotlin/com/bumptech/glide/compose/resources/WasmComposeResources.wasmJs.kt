@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.compose.resources

import androidx.compose.runtime.Composable
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.withWasmDefaults
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js

private const val DEFAULT_WASM_DENSITY = 1.0f

private val defaultWasmCore: GlideCore by lazy {
    GlideCore.builder().withWasmDefaults().installComposeResources().build()
}

internal actual fun currentSystemDrawableResourceQualifiers(): DrawableResourceQualifiers {
    val rawDensity = jsWindowDevicePixelRatio()
    val density =
        if (rawDensity > 0.0 && rawDensity.isFinite()) {
            rawDensity.toFloat()
        } else {
            DEFAULT_WASM_DENSITY
        }
    return DrawableResourceQualifiers.fromBcp47Tag(
        tag = jsWindowLanguageTag(),
        density = density,
        isDarkTheme = jsWindowPrefersDarkTheme(),
    )
}

private class WasmComposeResourceUriReader : ComposeResourceUriReader {
    override suspend fun readUriBytes(uri: String): ByteArray {
        val trimmed = uri.trim()
        return when {
            isComposePathUri(trimmed) -> readComposeResourcePathBytes(trimmed.removePrefix("./"))
            isFetchableUri(trimmed) -> fetchWasmResourceUriBytes(trimmed)
            else ->
                throw IllegalArgumentException("Unsupported Compose resource URI on WasmJs: $uri")
        }
    }

    private fun isComposePathUri(uri: String): Boolean =
        uri.startsWith(COMPOSE_RESOURCES_PREFIX) ||
            uri.startsWith(RELATIVE_COMPOSE_RESOURCES_PREFIX)

    private fun isFetchableUri(uri: String): Boolean =
        uri.startsWith(HTTP_PREFIX, ignoreCase = true) ||
            uri.startsWith(HTTPS_PREFIX, ignoreCase = true) ||
            uri.startsWith("/") ||
            uri.startsWith("./")

    private companion object {
        private const val COMPOSE_RESOURCES_PREFIX = "composeResources/"
        private const val RELATIVE_COMPOSE_RESOURCES_PREFIX = "./composeResources/"
        private const val HTTP_PREFIX = "http://"
        private const val HTTPS_PREFIX = "https://"
    }
}

private fun jsWindowDevicePixelRatio(): Double =
    js(
        "typeof window !== 'undefined' && typeof window.devicePixelRatio === 'number' ? " +
            "window.devicePixelRatio : 1.0"
    )

private fun jsWindowPrefersDarkTheme(): Boolean =
    js(
        "typeof window !== 'undefined' && typeof window.matchMedia === 'function' ? " +
            "Boolean(window.matchMedia('(prefers-color-scheme: dark)').matches) : false"
    )

private fun jsWindowLanguageTag(): String =
    js(
        "typeof window !== 'undefined' && window.navigator && " +
            "typeof window.navigator.language === 'string' ? window.navigator.language : 'en'"
    )

internal actual fun createDefaultComposeResourceUriReader(): ComposeResourceUriReader =
    WasmComposeResourceUriReader()

@Composable internal actual fun rememberDefaultGlideResourcesCore(): GlideCore = defaultWasmCore
