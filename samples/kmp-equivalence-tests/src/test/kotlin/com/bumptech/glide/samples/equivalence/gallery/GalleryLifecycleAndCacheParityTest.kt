@file:OptIn(ExperimentalTestApi::class, ExperimentalGlideComposeApi::class)

package com.bumptech.glide.samples.equivalence.gallery

import android.content.ComponentCallbacks2
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.testing.TestLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.Glide
import com.bumptech.glide.compose.DisplayedImageKey
import com.bumptech.glide.compose.GlideImage as KmpGlideImage
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.GlideRequestStateKey
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.MemoryPressure
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage as LegacyGlideImage
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.cache.LruResourceCache
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import com.bumptech.glide.samples.equivalence.EquivalenceColors
import com.bumptech.glide.samples.equivalence.EquivalenceFixtures
import com.bumptech.glide.samples.equivalence.EquivalenceGlide
import com.bumptech.glide.samples.equivalence.EquivalencePixels
import com.bumptech.glide.samples.equivalence.EquivalencePixels.toPixelBuffer
import com.bumptech.glide.samples.equivalence.HttpFixtureResponse
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Side-by-side Robolectric parity tests for `clearOnStop` lifecycle clearing/reloading and
 * `trimMemory` / `clearMemory` cache eviction between `:library` + `:integration:compose` and
 * `:glide-core` + `:glide-compose`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GalleryLifecycleAndCacheParityTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @AfterTest
    fun tearDown() {
        EquivalenceGlide.tearDownLegacyGlide(context)
    }

    @Test
    fun clearOnStopEnabled_clearsOnStopAndReloadsOnStartIdenticallyAcrossComposeModules() =
        runComposeUiTest {
            EquivalenceGlide.initLegacyGlide(context) {
                it.experimentalSetClearGlidePainterOnStop(true)
            }
            val targetPng =
                EquivalenceFixtures.createSolidPngBytes(BOX_DP, BOX_DP, EquivalenceColors.BLUE)
            val kmpCore =
                EquivalenceGlide.createKmpGlideCore(
                    context,
                    EquivalenceGlide.createKmpHttpClient(emptyMap()),
                )
            val kmpManager = GlideRequestManager(kmpCore)
            val lifecycleOwner =
                TestLifecycleOwner(Lifecycle.State.RESUMED, Dispatchers.Main.immediate)
            val legacySuccesses = AtomicInteger(0)
            var kmpSuccesses by mutableIntStateOf(0)

            try {
                setContent {
                    SideBySideLifecycleHost(
                        targetPng = targetPng,
                        clearOnStop = true,
                        lifecycleOwner = lifecycleOwner,
                        kmpManager = kmpManager,
                        legacySuccesses = legacySuccesses,
                        onKmpSuccess = { kmpSuccesses++ },
                    )
                }
                waitUntil(timeoutMillis = GALLERY_WAIT_TIMEOUT_MS) {
                    EquivalenceGlide.drainMainLooper()
                    legacySuccesses.get() == 1 && kmpSuccesses == 1
                }
                assertNodeSolidColor(TAG_LEGACY, EquivalenceColors.BLUE, "legacy started")
                assertNodeSolidColor(TAG_KMP, EquivalenceColors.BLUE, "kmp started")

                verifyStopClearsAndStartReloads(
                    lifecycleOwner = lifecycleOwner,
                    legacySuccesses = legacySuccesses,
                    kmpSuccesses = { kmpSuccesses },
                )
            } finally {
                kmpCore.shutdownAndClearDiskCache()
            }
        }

    private fun androidx.compose.ui.test.ComposeUiTest.verifyStopClearsAndStartReloads(
        lifecycleOwner: TestLifecycleOwner,
        legacySuccesses: AtomicInteger,
        kmpSuccesses: () -> Int,
    ) {
        runOnIdle { lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_STOP) }
        waitUntil(timeoutMillis = GALLERY_WAIT_TIMEOUT_MS) {
            EquivalenceGlide.drainMainLooper()
            val semanticsConfig = onNodeWithTag(TAG_KMP).fetchSemanticsNode().config
            val kmpImage = semanticsConfig.getOrNull(DisplayedImageKey)?.value
            val kmpState = semanticsConfig.getOrNull(GlideRequestStateKey)?.value
            val legacyBgCleared =
                EquivalencePixels.sampleNormalized(
                    onNodeWithTag(TAG_LEGACY).captureToImage().toPixelBuffer(),
                    NORM_CENTER,
                    NORM_CENTER,
                ) == EquivalenceColors.WHITE
            kmpImage == null && kmpState is RequestState.Loading && legacyBgCleared
        }
        assertNodeSolidColor(TAG_KMP, EquivalenceColors.WHITE, "kmp cleared on stop")

        runOnIdle { lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_START) }
        waitUntil(timeoutMillis = GALLERY_WAIT_TIMEOUT_MS) {
            EquivalenceGlide.drainMainLooper()
            legacySuccesses.get() >= 2 && kmpSuccesses() >= 2
        }
        assertNodeSolidColor(TAG_LEGACY, EquivalenceColors.BLUE, "legacy restarted")
        assertNodeSolidColor(TAG_KMP, EquivalenceColors.BLUE, "kmp restarted")
    }

    @Test
    fun clearOnStopDisabled_retainsDisplayedImageWhenLifecycleStops() = runComposeUiTest {
        EquivalenceGlide.initLegacyGlide(context) {
            it.experimentalSetClearGlidePainterOnStop(false)
        }
        val targetPng =
            EquivalenceFixtures.createSolidPngBytes(BOX_DP, BOX_DP, EquivalenceColors.GREEN)
        val kmpCore =
            EquivalenceGlide.createKmpGlideCore(
                context,
                EquivalenceGlide.createKmpHttpClient(emptyMap()),
            )
        val kmpManager = GlideRequestManager(kmpCore)
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.RESUMED, Dispatchers.Main.immediate)
        val legacySuccesses = AtomicInteger(0)
        var kmpSuccesses by mutableIntStateOf(0)

        try {
            setContent {
                SideBySideLifecycleHost(
                    targetPng = targetPng,
                    clearOnStop = false,
                    lifecycleOwner = lifecycleOwner,
                    kmpManager = kmpManager,
                    legacySuccesses = legacySuccesses,
                    onKmpSuccess = { kmpSuccesses++ },
                )
            }
            waitUntil(timeoutMillis = GALLERY_WAIT_TIMEOUT_MS) {
                EquivalenceGlide.drainMainLooper()
                legacySuccesses.get() == 1 && kmpSuccesses == 1
            }
            runOnIdle { lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_STOP) }
            waitForIdle()
            EquivalenceGlide.drainMainLooper()

            assertNodeSolidColor(TAG_LEGACY, EquivalenceColors.GREEN, "legacy retains when stopped")
            assertNodeSolidColor(TAG_KMP, EquivalenceColors.GREEN, "kmp retains when stopped")
        } finally {
            kmpCore.shutdownAndClearDiskCache()
        }
    }

    @Test
    fun trimMemoryAndClearMemory_evictIdenticallyAcrossLegacyAndKmpCaches() = runBlocking {
        val legacyCache = LruResourceCache(BOUNDED_CACHE_BYTES)
        val kmpCache = LruCoreMemoryCache(BOUNDED_CACHE_BYTES)
        val pngA =
            EquivalenceFixtures.createSolidPngBytes(
                CACHE_IMG_PX,
                CACHE_IMG_PX,
                EquivalenceColors.RED,
            )
        val pngB =
            EquivalenceFixtures.createSolidPngBytes(
                CACHE_IMG_PX,
                CACHE_IMG_PX,
                EquivalenceColors.BLUE,
            )
        val server =
            startRouteMockServer(
                mapOf(
                    "/cache-a.png" to (pngA to "image/png"),
                    "/cache-b.png" to (pngB to "image/png"),
                )
            )
        val urls =
            listOf(server.url("/cache-a.png").toString(), server.url("/cache-b.png").toString())
        val glide = EquivalenceGlide.initLegacyGlide(context) { it.setMemoryCache(legacyCache) }
        val kmpCore =
            EquivalenceGlide.createKmpGlideCore(
                context,
                EquivalenceGlide.createKmpHttpClient(
                    mapOf(
                        "/cache-a.png" to HttpFixtureResponse(pngA, "image/png"),
                        "/cache-b.png" to HttpFixtureResponse(pngB, "image/png"),
                    )
                ),
            ) {
                it.memoryCache(kmpCache)
            }
        val kmpManager = GlideRequestManager(kmpCore)

        try {
            assertTrimAndClearBehavior(glide, legacyCache, kmpCore, kmpCache, kmpManager, urls)
        } finally {
            server.shutdown()
            kmpCore.shutdownAndClearDiskCache()
        }
    }

    @Suppress("LongParameterList")
    private suspend fun assertTrimAndClearBehavior(
        glide: Glide,
        legacyCache: LruResourceCache,
        kmpCore: GlideCore,
        kmpCache: LruCoreMemoryCache,
        kmpManager: GlideRequestManager,
        urls: List<String>,
    ) {
        populateBothCaches(glide, kmpCore, kmpManager, urls)
        assertTrue(legacyCache.currentSize > BOUNDED_CACHE_BYTES / 2)
        assertTrue(kmpCache.currentSize > BOUNDED_CACHE_BYTES / 2)

        glide.trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        kmpCore.trimMemory(MemoryPressure.UI_HIDDEN)
        assertTrue(legacyCache.currentSize <= BOUNDED_CACHE_BYTES / 2)
        assertTrue(kmpCache.currentSize <= BOUNDED_CACHE_BYTES / 2)

        populateBothCaches(glide, kmpCore, kmpManager, urls)
        glide.trimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        kmpCore.trimMemory(MemoryPressure.BACKGROUND)
        assertEquals(0L, legacyCache.currentSize)
        assertEquals(0L, kmpCache.currentSize)

        populateBothCaches(glide, kmpCore, kmpManager, urls)
        glide.clearMemory()
        kmpCore.clearMemory()
        assertEquals(0L, legacyCache.currentSize)
        assertEquals(0L, kmpCache.currentSize)
        assertBothCachesMiss(kmpCore, kmpManager, urls.first())
    }

    @Composable
    @Suppress("LongParameterList")
    private fun SideBySideLifecycleHost(
        targetPng: ByteArray,
        clearOnStop: Boolean,
        lifecycleOwner: TestLifecycleOwner,
        kmpManager: GlideRequestManager,
        legacySuccesses: AtomicInteger,
        onKmpSuccess: () -> Unit,
    ) {
        CompositionLocalProvider(
            LocalDensity provides Density(GALLERY_DENSITY_ONE),
            LocalContext provides context,
            LocalLifecycleOwner provides lifecycleOwner,
        ) {
            Column {
                Box(modifier = Modifier.size(BOX_DP.dp).background(Color.White)) {
                    LegacyGlideImage(
                        model = targetPng,
                        contentDescription = "legacy clearOnStop",
                        modifier = Modifier.matchParentSize().testTag(TAG_LEGACY),
                    ) { builder ->
                        builder.addListener(legacyOutcomeListener(successCount = legacySuccesses))
                    }
                }
                Box(modifier = Modifier.size(BOX_DP.dp).background(Color.White)) {
                    KmpGlideImage(
                        model = targetPng,
                        contentDescription = "kmp clearOnStop",
                        modifier = Modifier.matchParentSize().testTag(TAG_KMP),
                        requestManager = kmpManager,
                        requestBuilderTransform = { it.clearOnStop(clearOnStop) },
                        onSuccess = { onKmpSuccess() },
                    )
                }
            }
        }
    }

    private suspend fun populateBothCaches(
        glide: Glide,
        kmpCore: GlideCore,
        kmpManager: GlideRequestManager,
        urls: List<String>,
    ) {
        for (url in urls) {
            var done = false
            val target =
                object : CustomTarget<android.graphics.Bitmap>() {
                    override fun onResourceReady(
                        resource: android.graphics.Bitmap,
                        transition: Transition<in android.graphics.Bitmap>?,
                    ) {
                        done = true
                    }

                    override fun onLoadFailed(errorDrawable: android.graphics.drawable.Drawable?) {
                        done = true
                    }

                    override fun onLoadCleared(placeholder: android.graphics.drawable.Drawable?) =
                        Unit
                }
            Glide.with(context)
                .asBitmap()
                .load(url)
                .diskCacheStrategy(DiskCacheStrategy.NONE)
                .into(target)
            EquivalenceGlide.awaitCondition(failureMessage = "Legacy cache populate timed out") {
                done
            }
            Glide.with(context).clear(target)
            EquivalenceGlide.drainMainLooper()

            val kmpResult =
                kmpCore.execute(
                    kmpManager
                        .load(url)
                        .diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                        .buildImageRequest()
                )
            assertIs<GlideResult.Success<PlatformImage>>(kmpResult).release()
        }
        EquivalenceGlide.awaitCondition(failureMessage = "Caches were not populated") {
            kmpCore.memoryCache.currentSize > 0L
        }
        assertTrue(glide.bitmapPool.maxSize >= 0L)
    }

    private suspend fun assertBothCachesMiss(
        kmpCore: GlideCore,
        kmpManager: GlideRequestManager,
        url: String,
    ) {
        val legacyMiss =
            EquivalenceGlide.awaitLegacyLoad(
                Glide.with(context)
                    .asBitmap()
                    .load(url)
                    .diskCacheStrategy(DiskCacheStrategy.NONE)
                    .onlyRetrieveFromCache(true)
            )
        assertTrue(!legacyMiss.isSuccess, "Expected legacy cache miss after clearMemory()")

        val kmpMiss =
            kmpCore.execute(
                kmpManager
                    .load(url)
                    .diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                    .onlyRetrieveFromCache(true)
                    .buildImageRequest()
            )
        assertIs<GlideResult.Failure>(kmpMiss)
    }

    private companion object {
        private const val BOX_DP = 32
        private const val CACHE_IMG_PX = 64
        // 2 * 64*64*4 = 32_768 bytes fit in 36_000 bytes; half (18_000) holds only 1 image.
        private const val BOUNDED_CACHE_BYTES = 36_000L
        private const val NORM_CENTER = 0.5f
        private const val TAG_LEGACY = "legacy_lifecycle"
        private const val TAG_KMP = "kmp_lifecycle"
    }
}
