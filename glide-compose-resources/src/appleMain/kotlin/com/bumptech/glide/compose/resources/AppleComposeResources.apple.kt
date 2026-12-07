@file:OptIn(ExperimentalForeignApi::class)

package com.bumptech.glide.compose.resources

import androidx.compose.runtime.Composable
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.withAppleDefaults
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSLocale
import platform.Foundation.NSURL
import platform.Foundation.currentLocale
import platform.Foundation.dataWithContentsOfURL
import platform.Foundation.localeIdentifier
import platform.Foundation.preferredLanguages
import platform.posix.memcpy

private val defaultAppleCore: GlideCore by lazy {
    GlideCore.builder().withAppleDefaults().installComposeResources().build()
}

internal fun resolveAppleQualifiers(
    density: Float,
    isDarkTheme: Boolean,
): DrawableResourceQualifiers {
    val preferredTag = NSLocale.preferredLanguages.firstOrNull() as? String
    val tag = preferredTag?.takeIf { it.isNotBlank() } ?: NSLocale.currentLocale.localeIdentifier
    return DrawableResourceQualifiers.fromBcp47Tag(
        tag = tag,
        density = density,
        isDarkTheme = isDarkTheme,
    )
}

private class AppleComposeResourceUriReader : ComposeResourceUriReader {
    override suspend fun readUriBytes(uri: String): ByteArray {
        val trimmed = uri.trim()
        return when {
            trimmed.startsWith(COMPOSE_RESOURCES_PREFIX) ||
                trimmed.startsWith(RELATIVE_COMPOSE_RESOURCES_PREFIX) ->
                readComposeResourcePathBytes(trimmed.removePrefix("./"))
            trimmed.startsWith(FILE_URI_PREFIX, ignoreCase = true) -> readFileUriBytes(trimmed, uri)
            else -> throw IllegalArgumentException("Unsupported Compose resource URI: $uri")
        }
    }

    private fun readFileUriBytes(trimmed: String, originalUri: String): ByteArray {
        val url =
            NSURL.URLWithString(trimmed)
                ?: throw IllegalArgumentException("Invalid file URL: $originalUri")
        val data =
            NSData.dataWithContentsOfURL(url)
                ?: throw IllegalArgumentException("Failed to read Compose resource at $originalUri")
        return data.toByteArray()
    }

    private companion object {
        private const val COMPOSE_RESOURCES_PREFIX = "composeResources/"
        private const val RELATIVE_COMPOSE_RESOURCES_PREFIX = "./composeResources/"
        private const val FILE_URI_PREFIX = "file:"
    }
}

private fun NSData.toByteArray(): ByteArray {
    val byteLength = length.toInt()
    val sourceBytes = if (byteLength > 0) bytes else null
    return if (sourceBytes == null) {
        ByteArray(0)
    } else {
        ByteArray(byteLength).also { result ->
            result.usePinned { pinned -> memcpy(pinned.addressOf(0), sourceBytes, length) }
        }
    }
}

internal actual fun createDefaultComposeResourceUriReader(): ComposeResourceUriReader =
    AppleComposeResourceUriReader()

@Composable internal actual fun rememberDefaultGlideResourcesCore(): GlideCore = defaultAppleCore
