package com.bumptech.glide.compose.resources

import androidx.compose.runtime.Composable
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.JvmPlatformImage
import com.bumptech.glide.core.withJvmDefaults
import java.awt.GraphicsEnvironment
import java.awt.HeadlessException
import java.io.File
import java.io.FileNotFoundException
import java.util.Locale
import java.util.jar.JarFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.FileSystem
import org.jetbrains.compose.resources.getSystemResourceEnvironment

private const val DEFAULT_DENSITY_SCALE = 1.0f
private const val SYSTEM_ENV_REFRESH_INTERVAL_NANOS = 1_000_000_000L
private const val JAR_ENTRY_SEPARATOR = "!/"
private const val JAR_PREFIX_LENGTH = "jar:".length

private class CachedJvmSystemQualifiers(
    val locale: Locale,
    val qualifiers: DrawableResourceQualifiers,
    val refreshedAtNanos: Long,
)

@Volatile private var cachedJvmSystemQualifiers: CachedJvmSystemQualifiers? = null

private val defaultJvmCore: GlideCore by lazy {
    GlideCore.builder().withJvmDefaults().installComposeResources().build()
}

internal actual fun currentSystemDrawableResourceQualifiers(): DrawableResourceQualifiers {
    val locale = Locale.getDefault()
    val nowNanos = System.nanoTime()
    val cached = cachedJvmSystemQualifiers
    val sameLocale = cached != null && (cached.locale === locale || cached.locale == locale)
    if (
        sameLocale &&
            (nowNanos - cached.refreshedAtNanos) in 0L until SYSTEM_ENV_REFRESH_INTERVAL_NANOS
    ) {
        return cached.qualifiers
    }
    val resolved =
        resolveQualifiersFromEnvironment(getSystemResourceEnvironment())
            ?: fallbackSystemDrawableResourceQualifiers(locale)
    cachedJvmSystemQualifiers =
        CachedJvmSystemQualifiers(
            locale = locale,
            qualifiers = resolved,
            refreshedAtNanos = nowNanos,
        )
    return resolved
}

private fun fallbackSystemDrawableResourceQualifiers(locale: Locale): DrawableResourceQualifiers =
    DrawableResourceQualifiers.fromDensity(
        density = resolveJvmDensityScale(),
        isDarkTheme = false,
        language = locale.language.orEmpty(),
        script = locale.script.orEmpty(),
        region = locale.country.orEmpty(),
    )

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
        val isJarUri =
            relativePath == null &&
                localFilePath == null &&
                ComposeResourceUriPatterns.isComposeJarUri(clean)
        if (relativePath == null && localFilePath == null && !isJarUri) {
            throw IllegalArgumentException("Unsupported Compose resource URI: $uri")
        }
        return if (relativePath != null) {
            readComposeResourcePathBytes(relativePath)
        } else {
            withContext(Dispatchers.IO) {
                if (localFilePath != null) {
                    File(localFilePath).readBytes()
                } else {
                    readJarUriBytes(clean)
                }
            }
        }
    }

    private fun readJarUriBytes(cleanJarUri: String): ByteArray {
        val sepIndex = cleanJarUri.indexOf(JAR_ENTRY_SEPARATOR)
        val jarFilePath =
            checkNotNull(
                ComposeResourceUriPatterns.extractLocalPathFromFileUri(
                    cleanJarUri.substring(JAR_PREFIX_LENGTH, sepIndex)
                )
            )
        val entryPath =
            decodePercentEncodedSlice(
                cleanJarUri,
                sepIndex + JAR_ENTRY_SEPARATOR.length,
                cleanJarUri.length,
            )
        return JarFile(jarFilePath).use { jar ->
            val entry =
                jar.getJarEntry(entryPath)
                    ?: throw FileNotFoundException(
                        "Missing Compose resource JAR entry '$entryPath' in $jarFilePath"
                    )
            jar.getInputStream(entry).use { it.readBytes() }
        }
    }
}

internal actual fun createDefaultComposeResourceUriReader(): ComposeResourceUriReader =
    JvmComposeResourceUriReader()

internal actual fun supportsHttpComposeResourceFallback(): Boolean = false

internal actual fun isPlatformSupportedComposeResourceUri(uri: String): Boolean = false

internal actual fun registerXmlVectorSourceDecoder(registry: CoreRegistry) {
    registerXmlVectorDecoders(registry, JvmPlatformImage::class, FileSystem.SYSTEM)
}

@Composable internal actual fun rememberDefaultGlideResourcesCore(): GlideCore = defaultJvmCore
