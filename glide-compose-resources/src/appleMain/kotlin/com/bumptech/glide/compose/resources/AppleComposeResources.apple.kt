@file:OptIn(ExperimentalForeignApi::class)

package com.bumptech.glide.compose.resources

import androidx.compose.runtime.Composable
import com.bumptech.glide.core.ApplePlatformImage
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.withAppleDefaults
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import okio.FileSystem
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
        val clean = ComposeResourceUriPatterns.stripQueryAndFragment(uri.trim())
        val relativePath =
            if (ComposeResourceUriPatterns.isRelativeComposeResourcePath(clean)) {
                clean.removePrefix("./")
            } else {
                null
            }
        val localFilePath =
            if (relativePath == null) {
                ComposeResourceUriPatterns.extractLocalPathFromFileUri(clean)?.takeIf {
                    it.contains(ComposeResourceUriPatterns.COMPOSE_RESOURCES_PATH_SEGMENT)
                }
            } else {
                null
            }
        return when {
            relativePath != null -> readComposeResourcePathBytes(relativePath)
            localFilePath != null -> readFilePathBytes(localFilePath, uri)
            else -> throw IllegalArgumentException("Unsupported Compose resource URI: $uri")
        }
    }

    private fun readFilePathBytes(localPath: String, originalUri: String): ByteArray {
        val url = NSURL.fileURLWithPath(localPath)
        val data =
            NSData.dataWithContentsOfURL(url)
                ?: throw IllegalArgumentException("Failed to read Compose resource at $originalUri")
        return data.toByteArray()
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

internal actual fun supportsHttpComposeResourceFallback(): Boolean = false

internal actual fun isPlatformSupportedComposeResourceUri(uri: String): Boolean = false

internal actual fun registerXmlVectorSourceDecoder(registry: CoreRegistry) {
    registerXmlVectorDecoders(registry, ApplePlatformImage::class, FileSystem.SYSTEM)
}

@Composable internal actual fun rememberDefaultGlideResourcesCore(): GlideCore = defaultAppleCore
