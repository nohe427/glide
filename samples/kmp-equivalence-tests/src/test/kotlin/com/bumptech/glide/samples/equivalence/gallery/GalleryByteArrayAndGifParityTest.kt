@file:OptIn(ExperimentalTestApi::class, ExperimentalGlideComposeApi::class)

package com.bumptech.glide.samples.equivalence.gallery

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.Glide
import com.bumptech.glide.compose.GlideImage as KmpGlideImage
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.withAndroidDefaults
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage as LegacyGlideImage
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.load.engine.cache.LruResourceCache
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.target.Target
import com.bumptech.glide.request.transition.Transition
import com.bumptech.glide.samples.equivalence.EquivalenceColors
import com.bumptech.glide.samples.equivalence.EquivalenceFixtures
import com.bumptech.glide.samples.equivalence.EquivalenceGlide
import com.bumptech.glide.samples.equivalence.EquivalencePixels
import com.bumptech.glide.samples.equivalence.EquivalencePixels.toPixelBuffer
import com.bumptech.glide.samples.kmpgiphy.data.GiphyGifBytes
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Side-by-side Robolectric parity tests verifying issues #142 and #145:
 * - `withAndroidDefaults()` natively handles `ByteArray` models and animated GIFs without requiring
 *   `installComposeResources()`.
 * - `ByteArray` loads default to `DiskCacheStrategy.NONE` + `skipMemoryCache(true)` matching legacy
 *   Glide, while explicit `.diskCacheStrategy(...)` and `.skipMemoryCache(false)` populate caches
 *   identically across both pipelines.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GalleryByteArrayAndGifParityTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @AfterTest
    fun tearDown() {
        EquivalenceGlide.tearDownLegacyGlide(context)
    }

    @Test
    fun byteArrayDefaults_skipMemoryAndDiskCachesWithoutInstallComposeResources() = runBlocking {
        val legacyCache = LruResourceCache(CACHE_BYTES)
        val kmpCache = LruCoreMemoryCache(CACHE_BYTES)
        EquivalenceGlide.initLegacyGlide(context) { it.setMemoryCache(legacyCache) }
        val diskDirName = "equiv_bytes_default_${System.nanoTime()}"
        val kmpCore =
            GlideCore.Builder()
                .withAndroidDefaults(
                    context = context,
                    diskCacheDirectoryName = diskDirName,
                    registerMemoryPressureBridge = false,
                )
                .memoryCache(kmpCache)
                .build()
        val kmpManager = GlideRequestManager(kmpCore)
        val payload =
            EquivalenceFixtures.createSolidPngBytes(IMG_PX, IMG_PX, EquivalenceColors.BLUE)
        try {
            val defaultBuilder = kmpManager.load(payload)
            assertEquals(CoreDiskCacheStrategy.NONE, defaultBuilder.config.diskCacheStrategy)
            assertFalse(defaultBuilder.config.isMemoryCacheable)

            val legacyFirst =
                EquivalenceGlide.awaitLegacyLoad(Glide.with(context).asBitmap().load(payload))
            assertTrue(legacyFirst.isSuccess)
            assertEquals(DataSource.LOCAL, legacyFirst.dataSource)

            val kmpFirst =
                assertIs<GlideResult.Success<PlatformImage>>(
                    kmpCore.execute(defaultBuilder.buildImageRequest())
                )
            assertEquals(CoreDataSource.LOCAL, kmpFirst.dataSource)
            kmpFirst.release()

            assertEquals(0L, legacyCache.currentSize)
            assertEquals(0L, kmpCache.currentSize)

            val legacyMiss =
                EquivalenceGlide.awaitLegacyLoad(
                    Glide.with(context).asBitmap().load(payload).onlyRetrieveFromCache(true)
                )
            assertFalse(legacyMiss.isSuccess)

            val kmpMiss =
                kmpCore.execute(defaultBuilder.onlyRetrieveFromCache(true).buildImageRequest())
            assertIs<GlideResult.Failure>(kmpMiss)
            assertEquals(
                0,
                File(context.cacheDir, diskDirName).walkTopDown().count {
                    it.isFile && it.name != "journal"
                },
            )
        } finally {
            kmpCore.shutdownAndClearDiskCache()
        }
    }

    @Test
    fun byteArrayExplicitOverrides_populateMemoryAndDiskCachesIdentically() = runBlocking {
        val legacyCache = LruResourceCache(CACHE_BYTES)
        val kmpCache = LruCoreMemoryCache(CACHE_BYTES)
        val glide = EquivalenceGlide.initLegacyGlide(context) { it.setMemoryCache(legacyCache) }
        val kmpCore = createKmpCoreWithMemoryCache(kmpCache, "equiv_bytes_override")
        val payload =
            EquivalenceFixtures.createSolidPngBytes(IMG_PX, IMG_PX, EquivalenceColors.GREEN)
        try {
            verifyExplicitCacheParity(glide, legacyCache, kmpCore, kmpCache, payload)
        } finally {
            kmpCore.shutdownAndClearDiskCache()
        }
    }

    private suspend fun verifyExplicitCacheParity(
        glide: Glide,
        legacyCache: LruResourceCache,
        kmpCore: GlideCore,
        kmpCache: LruCoreMemoryCache,
        payload: ByteArray,
    ) {
        val kmpCachedBuilder =
            GlideRequestManager(kmpCore)
                .load(payload)
                .diskCacheStrategy(CoreDiskCacheStrategy.ALL)
                .skipMemoryCache(false)
        loadLegacyAndClearTarget(
            Glide.with(context)
                .asBitmap()
                .load(payload)
                .diskCacheStrategy(DiskCacheStrategy.ALL)
                .skipMemoryCache(false)
        )
        assertIs<GlideResult.Success<PlatformImage>>(
                kmpCore.execute(kmpCachedBuilder.buildImageRequest())
            )
            .release()

        EquivalenceGlide.awaitCondition(failureMessage = "Caches did not populate") {
            legacyCache.currentSize > 0L && kmpCache.currentSize > 0L
        }
        assertSourceMatches(kmpCore, kmpCachedBuilder, payload, isMemoryHit = true)

        glide.clearMemory()
        kmpCore.clearMemory()
        assertSourceMatches(kmpCore, kmpCachedBuilder, payload, isMemoryHit = false)
    }

    private fun loadLegacyAndClearTarget(
        requestBuilder: com.bumptech.glide.RequestBuilder<Bitmap>
    ): DataSource? {
        var done = false
        var loadedSource: DataSource? = null
        val listener =
            object : RequestListener<Bitmap> {
                override fun onLoadFailed(
                    e: GlideException?,
                    model: Any?,
                    target: Target<Bitmap>,
                    isFirstResource: Boolean,
                ): Boolean {
                    done = true
                    return false
                }

                override fun onResourceReady(
                    resource: Bitmap,
                    model: Any,
                    target: Target<Bitmap>,
                    dataSource: DataSource,
                    isFirstResource: Boolean,
                ): Boolean {
                    loadedSource = dataSource
                    done = true
                    return false
                }
            }
        val target =
            object : CustomTarget<Bitmap>() {
                override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
                    done = true
                }

                override fun onLoadFailed(errorDrawable: Drawable?) {
                    done = true
                }

                override fun onLoadCleared(placeholder: Drawable?) = Unit
            }
        requestBuilder.addListener(listener).into(target)
        EquivalenceGlide.awaitCondition(failureMessage = "Legacy ByteArray request timed out") {
            done
        }
        Glide.with(context).clear(target)
        EquivalenceGlide.drainMainLooper()
        return loadedSource
    }

    private suspend fun assertSourceMatches(
        kmpCore: GlideCore,
        kmpCachedBuilder: com.bumptech.glide.compose.GlideRequestBuilder,
        payload: ByteArray,
        isMemoryHit: Boolean,
    ) {
        val legacySource =
            loadLegacyAndClearTarget(
                Glide.with(context)
                    .asBitmap()
                    .load(payload)
                    .diskCacheStrategy(DiskCacheStrategy.ALL)
                    .skipMemoryCache(false)
                    .onlyRetrieveFromCache(true)
            )
        val expectedLegacySource =
            if (isMemoryHit) DataSource.MEMORY_CACHE else DataSource.RESOURCE_DISK_CACHE
        val expectedKmpSource =
            if (isMemoryHit) CoreDataSource.MEMORY_CACHE else CoreDataSource.RESOURCE_DISK_CACHE
        assertEquals(expectedLegacySource, legacySource)

        val kmpOutcome =
            assertIs<GlideResult.Success<PlatformImage>>(
                kmpCore.execute(kmpCachedBuilder.onlyRetrieveFromCache(true).buildImageRequest())
            )
        assertEquals(expectedKmpSource, kmpOutcome.dataSource)
        kmpOutcome.release()
    }

    @Test
    fun composeByteArrayAndGif_renderWithParityAndSkipMemoryCacheWithoutInstallComposeResources() =
        runComposeUiTest {
            val legacyCache = LruResourceCache(CACHE_BYTES)
            val kmpCache = LruCoreMemoryCache(CACHE_BYTES)
            EquivalenceGlide.initLegacyGlide(context) { it.setMemoryCache(legacyCache) }
            val kmpCore = createKmpCoreWithMemoryCache(kmpCache, "equiv_compose_gif")
            val kmpManager = GlideRequestManager(kmpCore)
            val gifBytes =
                assertNotNull(GiphyGifBytes.payloadForUrlPath("/gifs/neon-pulse/original.gif"))
                    .first
            val legacySuccesses = AtomicInteger(0)
            var kmpSuccesses by mutableIntStateOf(0)

            try {
                setContent {
                    SideBySideGifHost(
                        gifBytes = gifBytes,
                        kmpManager = kmpManager,
                        legacySuccesses = legacySuccesses,
                        onKmpSuccess = { kmpSuccesses++ },
                    )
                }
                waitUntil(timeoutMillis = GALLERY_WAIT_TIMEOUT_MS) {
                    EquivalenceGlide.drainMainLooper()
                    legacySuccesses.get() == 1 && kmpSuccesses == 1
                }
                waitForIdle()

                EquivalencePixels.assertBitmapParity(
                    expected = onNodeWithTag(TAG_LEGACY).captureToImage().toPixelBuffer(),
                    actual = onNodeWithTag(TAG_KMP).captureToImage().toPixelBuffer(),
                    maxChannelDiff = GALLERY_PIXEL_TOLERANCE,
                    label = "Compose ByteArray animated GIF parity",
                )
                assertEquals(0L, legacyCache.currentSize)
                assertEquals(0L, kmpCache.currentSize)
            } finally {
                kmpCore.shutdownAndClearDiskCache()
            }
        }

    @androidx.compose.runtime.Composable
    private fun SideBySideGifHost(
        gifBytes: ByteArray,
        kmpManager: GlideRequestManager,
        legacySuccesses: AtomicInteger,
        onKmpSuccess: () -> Unit,
    ) {
        CompositionLocalProvider(
            LocalDensity provides Density(GALLERY_DENSITY_ONE),
            LocalContext provides context,
        ) {
            Column {
                Box(modifier = Modifier.size(BOX_DP.dp).background(Color.Black)) {
                    LegacyGlideImage(
                        model = gifBytes,
                        contentDescription = "legacy gif bytes",
                        modifier = Modifier.matchParentSize().testTag(TAG_LEGACY),
                    ) { builder ->
                        builder.addListener(legacyOutcomeListener(successCount = legacySuccesses))
                    }
                }
                Box(modifier = Modifier.size(BOX_DP.dp).background(Color.Black)) {
                    KmpGlideImage(
                        model = gifBytes,
                        contentDescription = "kmp gif bytes",
                        modifier = Modifier.matchParentSize().testTag(TAG_KMP),
                        requestManager = kmpManager,
                        onSuccess = { onKmpSuccess() },
                    )
                }
            }
        }
    }

    private fun createKmpCoreWithMemoryCache(
        kmpCache: LruCoreMemoryCache,
        dirPrefix: String,
    ): GlideCore =
        GlideCore.Builder()
            .withAndroidDefaults(
                context = context,
                diskCacheDirectoryName = "${dirPrefix}_${System.nanoTime()}",
                registerMemoryPressureBridge = false,
            )
            .memoryCache(kmpCache)
            .build()

    private companion object {
        private const val BOX_DP = 40
        private const val IMG_PX = 32
        private const val CACHE_BYTES = 512L * 1024L
        private const val TAG_LEGACY = "legacy_bytearray_gif"
        private const val TAG_KMP = "kmp_bytearray_gif"
    }
}
