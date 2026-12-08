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
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.lang.ref.WeakReference
import java.net.URL
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.FileSystem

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
        val clean = ComposeResourceUriPatterns.stripQueryAndFragment(uri.trim())
        val relativePath =
            ComposeResourceUriPatterns.extractAndroidAssetPath(clean)
                ?: if (ComposeResourceUriPatterns.isRelativeComposeResourcePath(clean)) {
                    clean.removePrefix("./")
                } else {
                    null
                }
        val isStreamUri =
            relativePath == null &&
                (ComposeResourceUriPatterns.isComposeFileUri(clean) ||
                    ComposeResourceUriPatterns.isComposeJarUri(clean))
        if (relativePath == null && !isStreamUri) {
            throw IllegalArgumentException("Unsupported Compose resource URI: $uri")
        }
        if (relativePath != null && context == null) {
            return readComposeResourcePathBytes(relativePath)
        }
        val ioBytes =
            withContext(Dispatchers.IO) {
                readBlockingUriBytes(cleanUri = clean, relativePath = relativePath)
            }
        return ioBytes ?: readComposeResourcePathBytes(checkNotNull(relativePath))
    }

    @Suppress("SwallowedException")
    private fun readBlockingUriBytes(cleanUri: String, relativePath: String?): ByteArray? =
        if (relativePath != null) {
            try {
                context?.assets?.open(relativePath)?.let(::readAndCloseStream)
            } catch (_: IOException) {
                null
            }
        } else {
            val localFilePath = ComposeResourceUriPatterns.extractLocalPathFromFileUri(cleanUri)
            readAndCloseStream(
                if (localFilePath != null) {
                    FileInputStream(localFilePath)
                } else {
                    URL(cleanUri).openStream()
                }
            )
        }

    private fun readAndCloseStream(stream: InputStream): ByteArray = stream.use { it.readBytes() }
}

internal actual fun createDefaultComposeResourceUriReader(): ComposeResourceUriReader =
    AndroidComposeResourceUriReader()

internal actual fun supportsHttpComposeResourceFallback(): Boolean = false

internal actual fun isPlatformSupportedComposeResourceUri(uri: String): Boolean = false

internal actual fun registerXmlVectorSourceDecoder(registry: CoreRegistry) {
    registerXmlVectorDecoders(registry, AndroidPlatformImage::class, FileSystem.SYSTEM)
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
