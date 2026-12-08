package com.bumptech.glide.compose.resources

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.withAndroidDefaults
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.BufferedSource

private val defaultCoreLock = ReentrantLock()
private var cachedContextRef: WeakReference<Context>? = null
private var cachedAndroidCore: GlideCore? = null

internal actual fun currentSystemDrawableResourceQualifiers(): DrawableResourceQualifiers {
    val resources = Resources.getSystem()
    val config = resources.configuration
    val isDarkTheme =
        (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    val locale = resolveSystemLocale(config)
    return DrawableResourceQualifiers.fromDpi(
        dpi = resources.displayMetrics.densityDpi,
        isDarkTheme = isDarkTheme,
        language = locale.language.orEmpty(),
        script = locale.script.orEmpty(),
        region = locale.country.orEmpty(),
    )
}

private fun resolveSystemLocale(config: Configuration): Locale {
    val resolved =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            if (!config.locales.isEmpty) config.locales[0] else null
        } else {
            @Suppress("DEPRECATION") config.locale
        }
    return resolved ?: Locale.getDefault()
}

internal class AndroidComposeResourceUriReader(private val context: Context? = null) :
    ComposeResourceUriReader {
    override suspend fun readUriBytes(uri: String): ByteArray {
        val trimmed = uri.trim()
        return when {
            ComposeResourceUriPatterns.isAndroidAssetUri(trimmed) -> {
                val assetPath =
                    ComposeResourceUriPatterns.stripQueryAndFragment(trimmed)
                        .substring(ComposeResourceUriPatterns.ANDROID_ASSET_PREFIX.length)
                readAssetOrResourceBytes(assetPath)
            }
            ComposeResourceUriPatterns.isRelativeComposeResourcePath(trimmed) ->
                readAssetOrResourceBytes(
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

    private suspend fun readAssetOrResourceBytes(relativePath: String): ByteArray {
        val appContext = context
        if (appContext != null) {
            val assetBytes =
                withContext(Dispatchers.IO) {
                    try {
                        appContext.assets.open(relativePath).use { it.readBytes() }
                    } catch (_: IOException) {
                        null
                    }
                }
            if (assetBytes != null) {
                return assetBytes
            }
        }
        return readComposeResourcePathBytes(relativePath)
    }
}

internal actual fun createDefaultComposeResourceUriReader(): ComposeResourceUriReader =
    AndroidComposeResourceUriReader()

internal actual fun supportsHttpComposeResourceFallback(): Boolean = false

internal actual fun isPlatformSupportedComposeResourceUri(uri: String): Boolean = false

internal actual fun registerXmlVectorSourceDecoder(registry: CoreRegistry) {
    registry.append(
        BufferedSource::class,
        AndroidPlatformImage::class,
        XmlVectorBufferedSourceDecoder(),
    )
}

/**
 * Creates a [ComposeResourcesGlideModule] backed by [context]'s APK assets and Compose Resources
 * classpath fallback.
 */
public fun ComposeResourcesGlideModule(context: Context): ComposeResourcesGlideModule =
    ComposeResourcesGlideModule(
        uriReader = AndroidComposeResourceUriReader(context.applicationContext ?: context)
    )

/**
 * Installs JetBrains Compose Multiplatform Resources support using [context] for APK asset lookups
 * and Compose resource classpath fallback.
 */
public fun GlideCore.Builder.installComposeResources(context: Context): GlideCore.Builder =
    registerModule(ComposeResourcesGlideModule(context))

@Composable
internal actual fun rememberDefaultGlideResourcesCore(): GlideCore {
    val context = LocalContext.current
    val appContext = context.applicationContext ?: context
    return remember(appContext) {
        defaultCoreLock.withLock {
            val existing = cachedAndroidCore
            if (existing != null && cachedContextRef?.get() === appContext) {
                existing
            } else {
                val created =
                    GlideCore.builder()
                        .withAndroidDefaults(appContext)
                        .installComposeResources(appContext)
                        .build()
                cachedContextRef = WeakReference(appContext)
                cachedAndroidCore = created
                created
            }
        }
    }
}
