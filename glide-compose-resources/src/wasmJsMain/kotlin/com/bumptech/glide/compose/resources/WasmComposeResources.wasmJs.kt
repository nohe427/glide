@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.compose.resources

import androidx.compose.runtime.Composable
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.WasmPlatformImage
import com.bumptech.glide.core.withWasmDefaults
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js
import okio.BufferedSource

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
            ComposeResourceUriPatterns.isRelativeComposeResourcePath(trimmed) ->
                readComposeResourcePathBytes(
                    ComposeResourceUriPatterns.stripQueryAndFragment(trimmed).removePrefix("./")
                )
            isFetchableComposeUri(trimmed) -> fetchWasmResourceUriBytes(trimmed)
            else ->
                throw IllegalArgumentException("Unsupported Compose resource URI on WasmJs: $uri")
        }
    }

    private fun isFetchableComposeUri(uri: String): Boolean =
        isPlatformSupportedComposeResourceUri(uri) ||
            ComposeResourceUriPatterns.isHttpComposeResourceUri(uri)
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

internal actual fun supportsHttpComposeResourceFallback(): Boolean = true

internal actual fun isPlatformSupportedComposeResourceUri(uri: String): Boolean =
    ComposeResourceUriPatterns.stripQueryAndFragment(uri.trim())
        .startsWith(ComposeResourceUriPatterns.ROOT_COMPOSE_RESOURCES_PREFIX)

internal actual fun registerXmlVectorSourceDecoder(registry: CoreRegistry) {
    registry.append(
        BufferedSource::class,
        WasmPlatformImage::class,
        XmlVectorBufferedSourceDecoder(),
    )
}

@Composable internal actual fun rememberDefaultGlideResourcesCore(): GlideCore = defaultWasmCore
