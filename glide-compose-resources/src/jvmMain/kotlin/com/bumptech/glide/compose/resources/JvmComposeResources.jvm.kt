package com.bumptech.glide.compose.resources

import androidx.compose.runtime.Composable
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.JvmPlatformImage
import com.bumptech.glide.core.withJvmDefaults
import java.awt.GraphicsEnvironment
import java.awt.HeadlessException
import java.io.File
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.BufferedSource

private const val DEFAULT_DENSITY_SCALE = 1.0f

private val defaultJvmCore: GlideCore by lazy {
    GlideCore.builder().withJvmDefaults().installComposeResources().build()
}

internal actual fun currentSystemDrawableResourceQualifiers(): DrawableResourceQualifiers {
    val locale = Locale.getDefault()
    return DrawableResourceQualifiers.fromDensity(
        density = resolveJvmDensityScale(),
        isDarkTheme = false,
        language = locale.language.orEmpty(),
        script = locale.script.orEmpty(),
        region = locale.country.orEmpty(),
    )
}

private fun resolveJvmDensityScale(): Float =
    try {
        if (GraphicsEnvironment.isHeadless()) {
            DEFAULT_DENSITY_SCALE
        } else {
            val transform =
                GraphicsEnvironment.getLocalGraphicsEnvironment()
                    .defaultScreenDevice
                    .defaultConfiguration
                    .defaultTransform
            val scale = transform.scaleX.toFloat()
            if (scale > 0f && scale.isFinite()) scale else DEFAULT_DENSITY_SCALE
        }
    } catch (_: HeadlessException) {
        DEFAULT_DENSITY_SCALE
    }

private class JvmComposeResourceUriReader : ComposeResourceUriReader {
    override suspend fun readUriBytes(uri: String): ByteArray {
        val trimmed = uri.trim()
        return when {
            ComposeResourceUriPatterns.isRelativeComposeResourcePath(trimmed) ->
                readComposeResourcePathBytes(
                    ComposeResourceUriPatterns.stripQueryAndFragment(trimmed).removePrefix("./")
                )
            ComposeResourceUriPatterns.isComposeFileUri(trimmed) ->
                withContext(Dispatchers.IO) { readLocalFileUriBytes(trimmed) }
            ComposeResourceUriPatterns.isComposeJarUri(trimmed) ->
                withContext(Dispatchers.IO) {
                    parseLenientUri(trimmed).toURL().openStream().use { it.readBytes() }
                }
            else -> throw IllegalArgumentException("Unsupported Compose resource URI: $uri")
        }
    }

    private fun readLocalFileUriBytes(trimmed: String): ByteArray {
        val localFile = resolveLocalFile(trimmed)
        return if (localFile != null) {
            localFile.readBytes()
        } else {
            parseLenientUri(trimmed).toURL().openStream().use { it.readBytes() }
        }
    }

    private fun resolveLocalFile(trimmed: String): File? {
        val clean = ComposeResourceUriPatterns.stripQueryAndFragment(trimmed)
        val parsed = tryParseUri(clean) ?: tryParseUri(clean.replace(" ", "%20"))
        val resolvedFromUri =
            if (parsed != null && !parsed.isOpaque) {
                when {
                    parsed.authority.isNullOrEmpty() -> File(parsed)
                    parsed.authority.equals("localhost", ignoreCase = true) &&
                        !parsed.path.isNullOrEmpty() -> File(URI("file", null, parsed.path, null))
                    else -> null
                }
            } else {
                null
            }
        return resolvedFromUri
            ?: ComposeResourceUriPatterns.extractLocalPathFromFileUri(clean)?.let(::File)
    }

    private fun parseLenientUri(trimmed: String): URI {
        val clean = ComposeResourceUriPatterns.stripQueryAndFragment(trimmed)
        return tryParseUri(clean) ?: URI(clean.replace(" ", "%20"))
    }

    @Suppress("SwallowedException")
    private fun tryParseUri(raw: String): URI? =
        try {
            URI(raw)
        } catch (_: URISyntaxException) {
            null
        }
}

internal actual fun createDefaultComposeResourceUriReader(): ComposeResourceUriReader =
    JvmComposeResourceUriReader()

internal actual fun supportsHttpComposeResourceFallback(): Boolean = false

internal actual fun isPlatformSupportedComposeResourceUri(uri: String): Boolean = false

internal actual fun registerXmlVectorSourceDecoder(registry: CoreRegistry) {
    registry.append(
        BufferedSource::class,
        JvmPlatformImage::class,
        XmlVectorBufferedSourceDecoder(),
    )
}

@Composable internal actual fun rememberDefaultGlideResourcesCore(): GlideCore = defaultJvmCore
