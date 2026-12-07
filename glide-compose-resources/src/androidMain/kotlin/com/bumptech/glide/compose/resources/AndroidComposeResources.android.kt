package com.bumptech.glide.compose.resources

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.withAndroidDefaults
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.URI
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
            trimmed.startsWith(ANDROID_ASSET_PREFIX, ignoreCase = true) ->
                readAssetOrResourceBytes(trimmed.substring(ANDROID_ASSET_PREFIX.length))
            trimmed.startsWith(COMPOSE_RESOURCES_PREFIX) ||
                trimmed.startsWith(RELATIVE_COMPOSE_RESOURCES_PREFIX) ->
                readAssetOrResourceBytes(trimmed.removePrefix("./"))
            isRemoteOrFileUrl(trimmed) ->
                withContext(Dispatchers.IO) {
                    URI.create(trimmed).toURL().openStream().use { it.readBytes() }
                }
            else -> throw IllegalArgumentException("Unsupported Compose resource URI: $uri")
        }
    }

    private fun isRemoteOrFileUrl(uri: String): Boolean =
        uri.startsWith(FILE_URI_PREFIX, ignoreCase = true) ||
            uri.startsWith(JAR_FILE_URI_PREFIX, ignoreCase = true) ||
            uri.startsWith(HTTP_PREFIX, ignoreCase = true) ||
            uri.startsWith(HTTPS_PREFIX, ignoreCase = true)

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

    private companion object {
        private const val ANDROID_ASSET_PREFIX = "file:///android_asset/"
        private const val COMPOSE_RESOURCES_PREFIX = "composeResources/"
        private const val RELATIVE_COMPOSE_RESOURCES_PREFIX = "./composeResources/"
        private const val FILE_URI_PREFIX = "file:/"
        private const val JAR_FILE_URI_PREFIX = "jar:file:"
        private const val HTTP_PREFIX = "http://"
        private const val HTTPS_PREFIX = "https://"
    }
}

internal actual fun createDefaultComposeResourceUriReader(): ComposeResourceUriReader =
    AndroidComposeResourceUriReader()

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
