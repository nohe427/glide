package com.bumptech.glide.compose

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.CoreMemoryPoolCleaner
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.MemoryPressure
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.engine.cache.CoreMemoryCache
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.engine.cache.createAndroidDiskCache
import com.bumptech.glide.core.request.RequestConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidGlideInteropTest {
    @Test
    fun createAndroidGlideCoreUsesIsolatedDiskCacheDirAndSharesInjectedCaches() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sharedMemoryCache = AwaitingCoreMemoryCache(LruCoreMemoryCache(SHARED_CACHE_BYTES))
        val sharedArrayPool = CoreLruArrayPool(SHARED_ARRAY_POOL_BYTES)
        val distinctDirName = "glide_compose_coexist_test_${System.nanoTime()}"
        val sharedDiskCache = createAndroidDiskCache(context, distinctDirName, SHARED_CACHE_BYTES)
        val config =
            RequestConfig.builder()
                .skipMemoryCache(false)
                .override(SAMPLE_WIDTH_A, SAMPLE_HEIGHT_A)
                .build()
        val coreA =
            createSharedCore(context, sharedMemoryCache, sharedDiskCache, sharedArrayPool, config)
        val coreB =
            createSharedCore(context, sharedMemoryCache, sharedDiskCache, sharedArrayPool, config)
        try {
            assertSharedCacheInstances(
                coreA,
                coreB,
                sharedMemoryCache,
                sharedDiskCache,
                sharedArrayPool,
            )
            assertSharedCacheMemoryHit(coreA, coreB, sharedMemoryCache, config)
        } finally {
            coreA.clearDiskCache()
            coreA.shutdown()
            coreB.shutdown()
            File(context.cacheDir, distinctDirName).deleteRecursively()
        }
    }

    private suspend fun assertSharedCacheMemoryHit(
        coreA: com.bumptech.glide.core.GlideCore,
        coreB: com.bumptech.glide.core.GlideCore,
        sharedMemoryCache: AwaitingCoreMemoryCache,
        config: RequestConfig,
    ) {
        val managerA = coreA.asRequestManager(config)
        val managerB = coreB.asRequestManager(config)
        assertSame(coreA, managerA.glideCore)
        assertSame(coreB, managerB.glideCore)

        val dataUrl = createPngDataUrl(SAMPLE_WIDTH_A, SAMPLE_HEIGHT_A, AndroidColor.CYAN)
        val firstSuccess =
            assertIs<GlideResult.Success<PlatformImage>>(
                coreA.execute(managerA.load(dataUrl).buildImageRequest())
            )
        firstSuccess.release()
        // Wait for coreA's background CoreEngineJob to drop its pending-callback hold and move the
        // released resource into the shared memory cache before querying from coreB.
        sharedMemoryCache.awaitFirstPut()

        val secondSuccess =
            assertIs<GlideResult.Success<PlatformImage>>(
                coreB.execute(managerB.load(dataUrl).buildImageRequest())
            )
        assertEquals(CoreDataSource.MEMORY_CACHE, secondSuccess.dataSource)
        assertIs<BitmapPainter>(secondSuccess.value.toPainter())
        secondSuccess.release()
    }

    private fun createSharedCore(
        context: Context,
        memoryCache: CoreMemoryCache,
        diskCache: com.bumptech.glide.core.load.engine.cache.CoreDiskCache,
        arrayPool: CoreLruArrayPool,
        config: RequestConfig,
    ): com.bumptech.glide.core.GlideCore =
        createAndroidGlideCore(
            context = context,
            memoryCache = memoryCache,
            diskCache = diskCache,
            arrayPool = arrayPool,
            registerMemoryPressureBridge = false,
            defaultRequestConfig = config,
        )

    private fun assertSharedCacheInstances(
        coreA: com.bumptech.glide.core.GlideCore,
        coreB: com.bumptech.glide.core.GlideCore,
        sharedMemoryCache: CoreMemoryCache,
        sharedDiskCache: com.bumptech.glide.core.load.engine.cache.CoreDiskCache,
        sharedArrayPool: CoreLruArrayPool,
    ) {
        assertNotEquals("image_manager_disk_cache", DEFAULT_GLIDE_COMPOSE_DISK_CACHE_DIR)
        assertSame(sharedMemoryCache, coreA.memoryCache)
        assertSame(sharedDiskCache, coreA.diskCache)
        assertSame(sharedArrayPool, coreA.arrayPool)
        assertSame(coreA.memoryCache, coreB.memoryCache)
        assertSame(coreA.diskCache, coreB.diskCache)
        assertSame(coreA.arrayPool, coreB.arrayPool)
    }

    @Test
    fun createAndroidGlideRequestManagerUsesNonCollidingDefaultCacheDirectory() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager =
            createAndroidGlideRequestManager(
                context = context,
                registerMemoryPressureBridge = false,
            )
        try {
            val dataUrl =
                createPngDataUrl(
                    width = SAMPLE_WIDTH_B,
                    height = SAMPLE_HEIGHT_B,
                    color = AndroidColor.MAGENTA,
                )
            val request: ImageRequest<PlatformImage> = manager.load(dataUrl).buildImageRequest()
            val result = manager.glideCore.execute(request)
            val success = assertIs<GlideResult.Success<PlatformImage>>(result)
            try {
                val painter = success.value.toPainter()
                assertIs<BitmapPainter>(painter)
                assertEquals(
                    Size(SAMPLE_WIDTH_B.toFloat(), SAMPLE_HEIGHT_B.toFloat()),
                    painter.intrinsicSize,
                )
            } finally {
                success.release()
            }

            val composeCacheDir = File(context.cacheDir, DEFAULT_GLIDE_COMPOSE_DISK_CACHE_DIR)
            assertTrue(composeCacheDir.exists(), "Expected $composeCacheDir to be created")
            val legacyCacheDir = File(context.cacheDir, "image_manager_disk_cache")
            assertFalse(
                legacyCacheDir.exists(),
                "Default coexistence directory must not write into image_manager_disk_cache",
            )
        } finally {
            manager.glideCore.clearDiskCache()
            manager.glideCore.shutdown()
            File(context.cacheDir, DEFAULT_GLIDE_COMPOSE_DISK_CACHE_DIR).deleteRecursively()
        }
    }

    @Test
    @Suppress("DEPRECATION")
    fun registerMemoryTrimCallbacksAndHelpersHonor687OrderAndUnregisterOnShutdown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val events = ArrayList<String>()
        val recordingMemoryCache = RecordingCoreMemoryCache(events)
        val sharedArrayPool = CoreLruArrayPool(SHARED_ARRAY_POOL_BYTES)
        sharedArrayPool.put(ByteArray(SAMPLE_ARRAY_BYTES))
        val poolCleaner =
            object : CoreMemoryPoolCleaner {
                override fun clearMemory() {
                    events.add("pool.clearMemory")
                }

                override fun trimMemory(pressure: MemoryPressure) {
                    events.add("pool.trimMemory:$pressure")
                }
            }

        val core =
            createAndroidGlideCore(
                context = context,
                memoryCache = recordingMemoryCache,
                arrayPool = sharedArrayPool,
                registerMemoryPressureBridge = false,
                poolCleaners = listOf(poolCleaner),
            )
        val manager = core.asRequestManager()
        val bridge = manager.registerMemoryTrimCallbacks(context)
        val application = context as Application
        try {
            assertTrue(bridge.isRegistered)

            // Direct helper forwarding ignores non-actionable foreground levels.
            manager.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE)
            assertTrue(events.isEmpty())

            // Application ComponentCallbacks2 forwarding respects strict #687 order.
            application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
            application.onLowMemory()

            assertEquals(
                listOf(
                    "memoryCache.trimMemory:UI_HIDDEN",
                    "pool.trimMemory:UI_HIDDEN",
                    "memoryCache.trimMemory:RUNNING_CRITICAL",
                    "pool.trimMemory:RUNNING_CRITICAL",
                    "memoryCache.clearMemory",
                    "pool.clearMemory",
                ),
                events,
            )
            assertEquals(0, sharedArrayPool.currentSize)

            // Direct manager.onTrimMemory(BACKGROUND) and clearMemory() preserve #687 order too.
            events.clear()
            manager.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
            manager.clearMemory()
            assertEquals(
                listOf(
                    "memoryCache.trimMemory:BACKGROUND",
                    "pool.trimMemory:BACKGROUND",
                    "memoryCache.clearMemory",
                    "pool.clearMemory",
                ),
                events,
            )
        } finally {
            core.shutdown()
        }

        assertFalse(bridge.isRegistered)
        events.clear()
        application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertTrue(events.isEmpty())
    }

    @Test
    fun bitmapAndDrawablePlatformImageInteropHelpersRoundTripSafely() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bitmap =
            Bitmap.createBitmap(INTEROP_BMP_WIDTH, INTEROP_BMP_HEIGHT, Bitmap.Config.ARGB_8888)
        val bitmapImage = bitmap.toPlatformImage()
        assertIs<AndroidPlatformImage.BitmapImage>(bitmapImage)
        assertSame(bitmap, bitmapImage.asBitmapOrNull())
        assertNull(bitmapImage.asDrawableOrNull())
        val convertedDrawable =
            assertIs<BitmapDrawable>(bitmapImage.asDrawableOrNull(context.resources))
        assertSame(bitmap, convertedDrawable.bitmap)

        val bitmapDrawable = BitmapDrawable(context.resources, bitmap)
        val drawableImage = bitmapDrawable.toPlatformImage()
        assertIs<AndroidPlatformImage.DrawableImage>(drawableImage)
        assertSame(bitmapDrawable, drawableImage.asDrawableOrNull())
        assertSame(bitmap, drawableImage.asBitmapOrNull())

        val colorDrawable = ColorDrawable(AndroidColor.RED)
        val colorImage = colorDrawable.toPlatformImage()
        assertSame(colorDrawable, colorImage.asDrawableOrNull())
        assertNull(colorImage.asBitmapOrNull())

        bitmap.recycle()
        assertNull(bitmapImage.asDrawableOrNull(context.resources))
    }

    @Test
    fun androidCoexistenceHasDistinctNamespaceResourceIdsAndNoLegacyClasses() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // Distinct package namespace vs legacy :integration:compose.
        assertEquals("com.bumptech.glide.compose", GlideRequestManager::class.java.packageName)
        assertNotEquals(
            "com.bumptech.glide.integration.compose",
            GlideRequestManager::class.java.packageName,
        )

        // :library's glide_custom_view_target_tag id resource must not be duplicated.
        val legacyTagId =
            context.resources.getIdentifier(
                "glide_custom_view_target_tag",
                "id",
                context.packageName,
            )
        assertEquals(0, legacyTagId)

        // Legacy :library and :integration:compose classes must remain absent from :glide-compose.
        val classLoader = AndroidGlideInteropTest::class.java.classLoader
        assertFailsWith<ClassNotFoundException> {
            Class.forName("com.bumptech.glide.Glide", false, classLoader)
        }
        assertFailsWith<ClassNotFoundException> {
            Class.forName("com.bumptech.glide.integration.compose.GlideImageKt", false, classLoader)
        }
    }

    @Test
    fun createAndroidGlideCoreWithDefaultRequestConfigPropagatesThroughAsRequestManager() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val loadingPainter = ColorPainter(Color.Gray)
        val errorPainter = ColorPainter(Color.Red)
        val fallbackPainter = ColorPainter(Color.Yellow)
        val defaultConfig =
            RequestConfig.builder()
                .override(SAMPLE_WIDTH_A, SAMPLE_HEIGHT_A)
                .priority(CorePriority.HIGH)
                .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                .skipMemoryCache(true)
                .placeholder(loadingPainter)
                .error(errorPainter)
                .fallback(fallbackPainter)
                .build()
        val core =
            createAndroidGlideCore(
                context = context,
                registerMemoryPressureBridge = false,
                defaultRequestConfig = defaultConfig,
            )
        try {
            val manager = core.asRequestManager()
            val builder =
                manager.load("https://example.com/a.png").applyContentScale(ContentScale.Fit)
            assertEquals(GlideSize(SAMPLE_WIDTH_A, SAMPLE_HEIGHT_A), builder.overrideSize())
            assertEquals(CorePriority.HIGH, builder.config.priority)
            assertEquals(CoreDiskCacheStrategy.DATA, builder.config.diskCacheStrategy)
            assertFalse(builder.config.isMemoryCacheable)
            assertSame(loadingPainter, builder.config.placeholderToken)
            assertSame(errorPainter, builder.config.errorToken)
            assertSame(fallbackPainter, builder.config.fallbackToken)
        } finally {
            core.shutdown()
        }
    }

    private fun createPngDataUrl(width: Int, height: Int, color: Int): String {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, out)
        bitmap.recycle()
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(out.toByteArray())
    }

    private class AwaitingCoreMemoryCache(private val delegate: CoreMemoryCache) :
        CoreMemoryCache by delegate {
        private val firstPut = CompletableDeferred<Unit>()

        override fun put(key: CoreKey, resource: CoreResource<*>?): CoreResource<*>? {
            val previous = delegate.put(key, resource)
            if (resource != null) {
                firstPut.complete(Unit)
            }
            return previous
        }

        suspend fun awaitFirstPut() {
            withTimeout(CACHE_WAIT_TIMEOUT_MS) { firstPut.await() }
        }
    }

    private class RecordingCoreMemoryCache(private val events: MutableList<String>) :
        CoreMemoryCache {
        override val currentSize: Long = 0L
        override val maxSize: Long = SHARED_CACHE_BYTES

        override fun setSizeMultiplier(multiplier: Float) {
            events.add("memoryCache.setSizeMultiplier:$multiplier")
        }

        override fun remove(key: CoreKey): CoreResource<*>? = null

        override fun put(key: CoreKey, resource: CoreResource<*>?): CoreResource<*>? = null

        override fun setResourceRemovedListener(
            listener: CoreMemoryCache.ResourceRemovedListener?
        ) = Unit

        override fun clearMemory() {
            events.add("memoryCache.clearMemory")
        }

        override fun trimMemory(pressure: MemoryPressure) {
            events.add("memoryCache.trimMemory:$pressure")
        }
    }

    private companion object {
        private const val SHARED_CACHE_BYTES = 1024L * 1024L
        private const val CACHE_WAIT_TIMEOUT_MS = 5_000L
        private const val SHARED_ARRAY_POOL_BYTES = 256 * 1024
        private const val SAMPLE_ARRAY_BYTES = 256
        private const val SAMPLE_WIDTH_A = 16
        private const val SAMPLE_HEIGHT_A = 12
        private const val SAMPLE_WIDTH_B = 8
        private const val SAMPLE_HEIGHT_B = 6
        private const val INTEROP_BMP_WIDTH = 20
        private const val INTEROP_BMP_HEIGHT = 10
        private const val PNG_QUALITY = 100
    }
}
