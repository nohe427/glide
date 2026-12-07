@file:Suppress("TooManyFunctions")

package com.bumptech.glide.compose

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.bumptech.glide.core.AndroidMemoryPressureBridge
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.CoreMemoryPoolCleaner
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.engine.cache.CoreDiskCache
import com.bumptech.glide.core.load.engine.cache.CoreMemoryCache
import com.bumptech.glide.core.load.engine.cache.DEFAULT_ANDROID_DISK_CACHE_SIZE
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.withAndroidDefaults

/**
 * Default disk cache directory name under [Context.getCacheDir] used by Android coexistence helpers
 * in `:glide-compose` so an independent [GlideCore] instance does not contend with legacy
 * `:library`'s `"image_manager_disk_cache"` directory.
 */
public const val DEFAULT_GLIDE_COMPOSE_DISK_CACHE_DIR: String = "glide_compose_disk_cache"

/**
 * Wraps this [GlideCore] instance in a Compose [GlideRequestManager] using [defaultConfig].
 *
 * Host applications migrating incrementally from `:library` / `:integration:compose` can pass a
 * single shared [GlideCore] (for example `Glide.get(context).glideCore` obtained in app code) to
 * `asRequestManager()` and provide it via [LocalGlideRequestManager] without adding `:library` as a
 * dependency of `:glide-compose`.
 */
public fun GlideCore.asRequestManager(
    defaultConfig: RequestConfig = RequestConfig.DEFAULT
): GlideRequestManager = GlideRequestManager(glideCore = this, defaultConfig = defaultConfig)

/**
 * Remembers a [GlideRequestManager] wrapping [glideCore] with [defaultConfig] for use with
 * [LocalGlideRequestManager] or [GlideImage].
 */
@Composable
public fun rememberGlideRequestManager(
    glideCore: GlideCore,
    defaultConfig: RequestConfig = RequestConfig.DEFAULT,
): GlideRequestManager =
    remember(glideCore, defaultConfig) {
        GlideRequestManager(glideCore = glideCore, defaultConfig = defaultConfig)
    }

/**
 * Configures this [GlideCore.Builder] with Android defaults while isolating its default disk cache
 * under [diskCacheDirectoryName] (defaulting to [DEFAULT_GLIDE_COMPOSE_DISK_CACHE_DIR]) so two
 * `DiskLruCache` instances do not collide on `"image_manager_disk_cache"` during side-by-side
 * coexistence with legacy `:library`.
 */
public fun GlideCore.Builder.withAndroidCoexistenceDefaults(
    context: Context,
    diskCacheDirectoryName: String = DEFAULT_GLIDE_COMPOSE_DISK_CACHE_DIR,
    diskCacheMaxSize: Long = DEFAULT_ANDROID_DISK_CACHE_SIZE,
    registerMemoryPressureBridge: Boolean = true,
): GlideCore.Builder =
    withAndroidDefaults(
        context = context,
        diskCacheDirectoryName = diskCacheDirectoryName,
        diskCacheMaxSize = diskCacheMaxSize,
        registerMemoryPressureBridge = registerMemoryPressureBridge,
    )

/**
 * Builds an Android-configured [GlideCore] capable of sharing an injected [memoryCache],
 * [diskCache], [arrayPool], and [poolCleaners] with other image loading owners in the same process.
 *
 * When [diskCache] is `null`, configures an Android filesystem disk cache in
 * [diskCacheDirectoryName] (defaulting to [DEFAULT_GLIDE_COMPOSE_DISK_CACHE_DIR]) rather than
 * `"image_manager_disk_cache"`, avoiding lock/journal contention with legacy `:library`.
 */
@Suppress("LongParameterList")
public fun createAndroidGlideCore(
    context: Context,
    memoryCache: CoreMemoryCache? = null,
    diskCache: CoreDiskCache? = null,
    arrayPool: CoreLruArrayPool? = null,
    diskCacheDirectoryName: String = DEFAULT_GLIDE_COMPOSE_DISK_CACHE_DIR,
    diskCacheMaxSize: Long = DEFAULT_ANDROID_DISK_CACHE_SIZE,
    registerMemoryPressureBridge: Boolean = true,
    defaultRequestConfig: RequestConfig = RequestConfig.DEFAULT,
    poolCleaners: List<CoreMemoryPoolCleaner> = emptyList(),
    configure: GlideCore.Builder.() -> Unit = {},
): GlideCore {
    val appContext = context.applicationContext ?: context
    return GlideCore.builder()
        .withAndroidDefaults(
            context = appContext,
            diskCacheDirectoryName = diskCacheDirectoryName,
            diskCacheMaxSize = diskCacheMaxSize,
            registerMemoryPressureBridge = registerMemoryPressureBridge,
        )
        .apply {
            if (memoryCache != null) {
                memoryCache(memoryCache)
            }
            if (diskCache != null) {
                diskCache(diskCache)
            }
            if (arrayPool != null) {
                arrayPool(arrayPool)
            }
            if (defaultRequestConfig !== RequestConfig.DEFAULT) {
                defaultRequestConfig(defaultRequestConfig)
            }
            for (cleaner in poolCleaners) {
                registerPoolCleaner(cleaner)
            }
            configure()
        }
        .build()
}

/**
 * Builds an Android-configured [GlideRequestManager] backed by [createAndroidGlideCore], ready for
 * providing via [LocalGlideRequestManager] or passing directly to [GlideImage].
 */
@Suppress("LongParameterList")
public fun createAndroidGlideRequestManager(
    context: Context,
    memoryCache: CoreMemoryCache? = null,
    diskCache: CoreDiskCache? = null,
    arrayPool: CoreLruArrayPool? = null,
    diskCacheDirectoryName: String = DEFAULT_GLIDE_COMPOSE_DISK_CACHE_DIR,
    diskCacheMaxSize: Long = DEFAULT_ANDROID_DISK_CACHE_SIZE,
    registerMemoryPressureBridge: Boolean = true,
    defaultConfig: RequestConfig = RequestConfig.DEFAULT,
    poolCleaners: List<CoreMemoryPoolCleaner> = emptyList(),
    configure: GlideCore.Builder.() -> Unit = {},
): GlideRequestManager =
    createAndroidGlideCore(
            context = context,
            memoryCache = memoryCache,
            diskCache = diskCache,
            arrayPool = arrayPool,
            diskCacheDirectoryName = diskCacheDirectoryName,
            diskCacheMaxSize = diskCacheMaxSize,
            registerMemoryPressureBridge = registerMemoryPressureBridge,
            defaultRequestConfig = defaultConfig,
            poolCleaners = poolCleaners,
            configure = configure,
        )
        .asRequestManager(defaultConfig = defaultConfig)

/**
 * Registers an [AndroidMemoryPressureBridge] on `(context.applicationContext ?: context)` to
 * forward Android [ComponentCallbacks2] memory trim and low-memory signals into this [GlideCore]
 * (preserving `#687` `memoryCache`-before-pools cleanup order), and automatically unregisters it
 * when [GlideCore.shutdown] runs.
 */
public fun GlideCore.registerMemoryTrimCallbacks(context: Context): AndroidMemoryPressureBridge {
    val appContext = context.applicationContext ?: context
    val bridge = AndroidMemoryPressureBridge.attach(appContext, this)
    registerShutdownHook { bridge.unregister(appContext) }
    return bridge
}

/**
 * Registers an [AndroidMemoryPressureBridge] on `(context.applicationContext ?: context)` for this
 * [GlideRequestManager]'s underlying [GlideCore], automatically unregistering on shutdown.
 */
public fun GlideRequestManager.registerMemoryTrimCallbacks(
    context: Context
): AndroidMemoryPressureBridge = glideCore.registerMemoryTrimCallbacks(context)

/**
 * Forwards an Android [ComponentCallbacks2] trim [level] to [GlideCore.trimMemory] when the level
 * maps to a [com.bumptech.glide.core.MemoryPressure] threshold (`TRIM_MEMORY_RUNNING_CRITICAL`,
 * `TRIM_MEMORY_UI_HIDDEN`, or `TRIM_MEMORY_BACKGROUND` and higher).
 */
public fun GlideCore.onTrimMemory(level: Int) {
    val pressure = AndroidMemoryPressureBridge.mapTrimMemoryLevel(level) ?: return
    trimMemory(pressure)
}

/**
 * Forwards an Android [ComponentCallbacks2] trim [level] to this [GlideRequestManager]'s underlying
 * [GlideCore] in strict `#687` cleanup order.
 */
public fun GlideRequestManager.onTrimMemory(level: Int) {
    glideCore.onTrimMemory(level)
}

/** Evicts all memory caches and pools held by this [GlideRequestManager]'s [GlideCore]. */
public fun GlideRequestManager.clearMemory() {
    glideCore.clearMemory()
}

/** Wraps this Android [Bitmap] as an [AndroidPlatformImage.BitmapImage]. */
public fun Bitmap.toPlatformImage(): AndroidPlatformImage.BitmapImage =
    AndroidPlatformImage.BitmapImage(this)

/** Wraps this Android [Drawable] as an [AndroidPlatformImage.DrawableImage]. */
public fun Drawable.toPlatformImage(): AndroidPlatformImage.DrawableImage =
    AndroidPlatformImage.DrawableImage(this)

/**
 * Extracts the underlying Android [Bitmap] from this [PlatformImage] when it is an
 * [AndroidPlatformImage.BitmapImage] or a [BitmapDrawable]-backed
 * [AndroidPlatformImage.DrawableImage], or returns `null` otherwise.
 */
public fun PlatformImage.asBitmapOrNull(): Bitmap? =
    when (this) {
        is AndroidPlatformImage.BitmapImage -> bitmap
        is AndroidPlatformImage.DrawableImage -> (drawable as? BitmapDrawable)?.bitmap
        else -> null
    }

/**
 * Extracts or adapts this [PlatformImage] as an Android [Drawable]:
 * - Returns the wrapped [Drawable] for [AndroidPlatformImage.DrawableImage].
 * - Wraps a non-recycled [AndroidPlatformImage.BitmapImage] in a [BitmapDrawable] when [resources]
 *   is provided.
 * - Returns `null` otherwise.
 */
public fun PlatformImage.asDrawableOrNull(resources: Resources? = null): Drawable? =
    when (this) {
        is AndroidPlatformImage.DrawableImage -> drawable
        is AndroidPlatformImage.BitmapImage ->
            if (resources != null && !bitmap.isRecycled) {
                BitmapDrawable(resources, bitmap)
            } else {
                null
            }
        else -> null
    }
