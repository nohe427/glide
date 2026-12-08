package com.bumptech.glide.compose.resources

import androidx.compose.runtime.Composable
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.WasmPlatformImage
import com.bumptech.glide.core.withWasmDefaults
import okio.BufferedSource

private val defaultWasmCore: GlideCore by lazy {
    GlideCore.builder().withWasmDefaults().installComposeResources().build()
}

internal actual fun currentSystemDrawableResourceQualifiers(): DrawableResourceQualifiers =
    resolveWasmSystemEnvironmentQualifiers()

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

internal actual fun createDefaultComposeResourceUriReader(): ComposeResourceUriReader =
    WasmComposeResourceUriReader()

internal actual fun supportsHttpComposeResourceFallback(): Boolean = true

private const val INT_BITS = 32

internal actual fun isPlatformSupportedComposeResourceUri(uri: String): Boolean {
    val bounds = ComposeResourceUriPatterns.cleanUriBounds(uri)
    val start = (bounds ushr INT_BITS).toInt()
    val end = bounds.toInt()
    return end - start >= ComposeResourceUriPatterns.ROOT_COMPOSE_RESOURCES_PREFIX.length &&
        uri.startsWith(
            ComposeResourceUriPatterns.ROOT_COMPOSE_RESOURCES_PREFIX,
            startIndex = start,
        ) &&
        isSafeEncodedSlice(uri, start, end, maxLeadingSlashes = 1) >= 0
}

internal actual fun registerXmlVectorSourceDecoder(registry: CoreRegistry) {
    registry.append(
        BufferedSource::class,
        WasmPlatformImage::class,
        XmlVectorBufferedSourceDecoder(),
    )
}

@Composable internal actual fun rememberDefaultGlideResourcesCore(): GlideCore = defaultWasmCore
