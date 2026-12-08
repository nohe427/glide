package com.bumptech.glide.compose.resources

import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.engine.CoreResource
import okio.BufferedSource
import okio.IOException

internal fun interface ComposeResourceUriReader {
    suspend fun readUriBytes(uri: String): ByteArray
}

internal expect fun createDefaultComposeResourceUriReader(): ComposeResourceUriReader

internal expect fun supportsHttpComposeResourceFallback(): Boolean

internal expect fun isPlatformSupportedComposeResourceUri(uri: String): Boolean

internal expect fun registerXmlVectorSourceDecoder(registry: CoreRegistry)

internal object ComposeResourceUriPatterns {
    const val ANDROID_ASSET_PREFIX: String = "file:///android_asset/"
    const val FILE_URI_PREFIX: String = "file:/"
    const val JAR_FILE_URI_PREFIX: String = "jar:file:"
    const val HTTP_PREFIX: String = "http://"
    const val HTTPS_PREFIX: String = "https://"
    const val COMPOSE_RESOURCES_PREFIX: String = "composeResources/"
    const val RELATIVE_COMPOSE_RESOURCES_PREFIX: String = "./composeResources/"
    const val ROOT_COMPOSE_RESOURCES_PREFIX: String = "/composeResources/"
    const val COMPOSE_RESOURCES_PATH_SEGMENT: String = "/composeResources/"

    private const val FILE_LOCALHOST_PREFIX = "file://localhost/"
    private const val FILE_TRIPLE_SLASH_PREFIX = "file:///"
    private const val WINDOWS_DRIVE_MIN_LENGTH = 3

    fun stripQueryAndFragment(uri: String): String = uri.substringBefore('#').substringBefore('?')

    fun isAndroidAssetUri(uri: String): Boolean =
        stripQueryAndFragment(uri.trim()).startsWith(ANDROID_ASSET_PREFIX, ignoreCase = true)

    fun isRelativeComposeResourcePath(uri: String): Boolean {
        val path = stripQueryAndFragment(uri.trim())
        return path.startsWith(COMPOSE_RESOURCES_PREFIX) ||
            path.startsWith(RELATIVE_COMPOSE_RESOURCES_PREFIX)
    }

    fun isComposeFileUri(uri: String): Boolean {
        val path = stripQueryAndFragment(uri.trim())
        return path.startsWith(FILE_URI_PREFIX, ignoreCase = true) &&
            path.contains(COMPOSE_RESOURCES_PATH_SEGMENT)
    }

    fun isComposeJarUri(uri: String): Boolean {
        val path = stripQueryAndFragment(uri.trim())
        return path.startsWith(JAR_FILE_URI_PREFIX, ignoreCase = true) &&
            path.contains(COMPOSE_RESOURCES_PATH_SEGMENT)
    }

    fun isHttpUri(uri: String): Boolean {
        val trimmed = uri.trim()
        return trimmed.startsWith(HTTP_PREFIX, ignoreCase = true) ||
            trimmed.startsWith(HTTPS_PREFIX, ignoreCase = true)
    }

    fun isHttpComposeResourceUri(uri: String): Boolean {
        val path = stripQueryAndFragment(uri.trim())
        return isHttpUri(path) && path.contains(COMPOSE_RESOURCES_PATH_SEGMENT)
    }

    fun extractLocalPathFromFileUri(fileUri: String): String? {
        val path = stripQueryAndFragment(fileUri.trim())
        val rawPath =
            when {
                path.startsWith(FILE_LOCALHOST_PREFIX, ignoreCase = true) ->
                    path.substring(FILE_LOCALHOST_PREFIX.length - 1)
                path.startsWith(FILE_TRIPLE_SLASH_PREFIX, ignoreCase = true) ->
                    path.substring(FILE_TRIPLE_SLASH_PREFIX.length - 1)
                path.startsWith(FILE_URI_PREFIX, ignoreCase = true) ->
                    path.substring(FILE_URI_PREFIX.length - 1)
                else -> null
            }
        return normalizePlatformFilePath(rawPath)
    }

    private fun normalizePlatformFilePath(rawPath: String?): String? {
        if (rawPath.isNullOrEmpty()) {
            return null
        }
        val isWindowsDrive =
            rawPath.length >= WINDOWS_DRIVE_MIN_LENGTH &&
                rawPath[0] == '/' &&
                rawPath[1].isLetter() &&
                rawPath[2] == ':'
        return if (isWindowsDrive) rawPath.substring(1) else rawPath
    }
}

internal class XmlVectorBufferedSourceDecoder<R : Any> : CoreResourceDecoder<BufferedSource, R> {
    override fun handles(source: BufferedSource, options: CoreOptions): Boolean =
        looksLikeXmlVectorSource(source)

    override fun decode(
        source: BufferedSource,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<R>? {
        throw XmlVectorResourceException(
            "Compose XML vector DrawableResource cannot be decoded as a raster image by " +
                "GlideCore. Render it with painterResource(resource) or placeholder(resource) " +
                "instead."
        )
    }

    private fun looksLikeXmlVectorSource(source: BufferedSource): Boolean =
        try {
            val peeked = source.peek()
            if (peeked.exhausted()) {
                false
            } else {
                peeked.request(MAX_VECTOR_PROBE_BYTES)
                val available = minOf(MAX_VECTOR_PROBE_BYTES, peeked.buffer.size)
                ComposeResourceFormatDetector.isXmlVector(peeked.readByteArray(available))
            }
        } catch (_: IOException) {
            false
        }

    private companion object {
        private const val MAX_VECTOR_PROBE_BYTES = 2048L
    }
}
