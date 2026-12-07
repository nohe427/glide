package com.bumptech.glide.compose.resources

import androidx.compose.runtime.Composable
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.withJvmDefaults
import java.awt.GraphicsEnvironment
import java.awt.HeadlessException
import java.net.URI
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
            trimmed.startsWith(COMPOSE_RESOURCES_PREFIX) ||
                trimmed.startsWith(RELATIVE_COMPOSE_RESOURCES_PREFIX) ->
                readComposeResourcePathBytes(trimmed.removePrefix("./"))
            isUrlUri(trimmed) ->
                withContext(Dispatchers.IO) {
                    URI.create(trimmed).toURL().openStream().use { it.readBytes() }
                }
            else -> throw IllegalArgumentException("Unsupported Compose resource URI: $uri")
        }
    }

    private fun isUrlUri(uri: String): Boolean =
        uri.startsWith(FILE_URI_PREFIX, ignoreCase = true) ||
            uri.startsWith(JAR_FILE_URI_PREFIX, ignoreCase = true) ||
            uri.startsWith(HTTP_PREFIX, ignoreCase = true) ||
            uri.startsWith(HTTPS_PREFIX, ignoreCase = true)

    private companion object {
        private const val COMPOSE_RESOURCES_PREFIX = "composeResources/"
        private const val RELATIVE_COMPOSE_RESOURCES_PREFIX = "./composeResources/"
        private const val FILE_URI_PREFIX = "file:/"
        private const val JAR_FILE_URI_PREFIX = "jar:file:"
        private const val HTTP_PREFIX = "http://"
        private const val HTTPS_PREFIX = "https://"
    }
}

internal actual fun createDefaultComposeResourceUriReader(): ComposeResourceUriReader =
    JvmComposeResourceUriReader()

@Composable internal actual fun rememberDefaultGlideResourcesCore(): GlideCore = defaultJvmCore
