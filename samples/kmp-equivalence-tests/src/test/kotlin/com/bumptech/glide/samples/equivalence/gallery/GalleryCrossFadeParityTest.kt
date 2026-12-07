@file:OptIn(ExperimentalTestApi::class, ExperimentalGlideComposeApi::class)

package com.bumptech.glide.samples.equivalence.gallery

import android.content.Context
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import com.bumptech.glide.compose.CrossFade
import com.bumptech.glide.compose.GlideImage as KmpGlideImage
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.placeholder as kmpPlaceholder
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage as LegacyGlideImage
import com.bumptech.glide.integration.compose.placeholder as legacyPlaceholder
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
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Side-by-side Robolectric parity tests for `CrossFade` memory-cache instant snap vs uncached
 * transition animation behavior.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GalleryCrossFadeParityTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @AfterTest
    fun tearDown() {
        EquivalenceGlide.tearDownLegacyGlide(context)
    }

    @Test
    fun crossFade_onMemoryCacheHit_snapsImmediatelyOnFrameZeroMatchingLegacy() = runComposeUiTest {
        EquivalenceGlide.initLegacyGlide(context)
        val targetPng =
            EquivalenceFixtures.createSolidPngBytes(BOX_DP, BOX_DP, EquivalenceColors.BLUE)
        val server = startRouteMockServer(mapOf(PATH_IMAGE to (targetPng to "image/png")))
        val modelUrl = server.url(PATH_IMAGE).toString()
        val kmpClient =
            EquivalenceGlide.createKmpHttpClient(
                routes = mapOf(PATH_IMAGE to HttpFixtureResponse(targetPng, "image/png"))
            )
        val kmpCore = EquivalenceGlide.createKmpGlideCore(context, kmpClient)
        val kmpManager = GlideRequestManager(kmpCore)

        try {
            warmBothMemoryCaches(modelUrl, kmpCore, kmpManager)
            mainClock.autoAdvance = false
            val legacyReady = AtomicInteger(0)
            var kmpDataSource: CoreDataSource? = null

            setContent {
                SideBySideCrossFadeHost(
                    modelUrl = modelUrl,
                    fadeMillis = LONG_FADE_MS,
                    kmpManager = kmpManager,
                    legacyReady = legacyReady,
                    onKmpSuccess = { kmpDataSource = it },
                )
            }
            mainClock.advanceTimeByFrame()
            waitUntil(timeoutMillis = GALLERY_WAIT_TIMEOUT_MS) {
                EquivalenceGlide.drainMainLooper()
                legacyReady.get() == 1 && kmpDataSource != null
            }
            assertEquals(CoreDataSource.MEMORY_CACHE, kmpDataSource)
            assertNodeSolidColor(TAG_LEGACY, EquivalenceColors.BLUE, "legacy memory snap")
            assertNodeSolidColor(TAG_KMP, EquivalenceColors.BLUE, "kmp CrossFade snap")
        } finally {
            server.shutdown()
            kmpCore.shutdownAndClearDiskCache()
        }
    }

    @Test
    fun crossFade_onRemoteLoad_blendsDuringFadeThenMatchesLegacySolidPixels() = runComposeUiTest {
        EquivalenceGlide.initLegacyGlide(context)
        val targetPng =
            EquivalenceFixtures.createSolidPngBytes(BOX_DP, BOX_DP, EquivalenceColors.BLUE)
        val server = startRouteMockServer(mapOf(PATH_IMAGE to (targetPng to "image/png")))
        val modelUrl = server.url(PATH_IMAGE).toString()
        val kmpClient =
            EquivalenceGlide.createKmpHttpClient(
                routes = mapOf(PATH_IMAGE to HttpFixtureResponse(targetPng, "image/png"))
            )
        val kmpCore = EquivalenceGlide.createKmpGlideCore(context, kmpClient)
        val kmpManager = GlideRequestManager(kmpCore)
        val legacyReady = AtomicInteger(0)
        var kmpSource by mutableStateOf<CoreDataSource?>(null)

        try {
            mainClock.autoAdvance = false
            setContent {
                SideBySideCrossFadeHost(
                    modelUrl = modelUrl,
                    fadeMillis = REMOTE_FADE_MS,
                    kmpManager = kmpManager,
                    legacyReady = legacyReady,
                    onKmpSuccess = { kmpSource = it },
                )
            }
            awaitFramesUntil(failureMessage = "Remote CrossFade loads did not complete") {
                legacyReady.get() == 1 && kmpSource != null
            }
            mainClock.advanceTimeByFrame()
            waitForIdle()
            assertEquals(CoreDataSource.REMOTE, kmpSource)

            mainClock.advanceTimeBy(REMOTE_FADE_HALF_MS)
            waitForIdle()
            val midPixel =
                EquivalencePixels.sampleNormalized(
                    onNodeWithTag(TAG_KMP).captureToImage().toPixelBuffer(),
                    NORM_CENTER,
                    NORM_CENTER,
                )
            val midRed = (midPixel ushr SHIFT_RED) and BYTE_MASK
            val midBlue = midPixel and BYTE_MASK
            assertTrue(
                midRed > BLEND_MIN_CHANNEL && midBlue > BLEND_MIN_CHANNEL,
                "Expected blended mid-fade pixel, got ARGB=$midPixel",
            )

            mainClock.advanceTimeBy(REMOTE_FADE_REMAINDER_MS)
            waitForIdle()
            EquivalencePixels.assertBitmapParity(
                expected = onNodeWithTag(TAG_LEGACY).captureToImage().toPixelBuffer(),
                actual = onNodeWithTag(TAG_KMP).captureToImage().toPixelBuffer(),
                maxChannelDiff = GALLERY_PIXEL_TOLERANCE,
                label = "post-CrossFade final parity",
            )
        } finally {
            server.shutdown()
            kmpCore.shutdownAndClearDiskCache()
        }
    }

    private fun androidx.compose.ui.test.ComposeUiTest.awaitFramesUntil(
        failureMessage: String,
        condition: () -> Boolean,
    ) {
        val deadlineNanos = System.nanoTime() + GALLERY_WAIT_TIMEOUT_MS * NANOS_PER_MS
        while (System.nanoTime() < deadlineNanos) {
            mainClock.advanceTimeByFrame()
            EquivalenceGlide.drainMainLooper()
            if (condition()) {
                return
            }
            Thread.sleep(POLL_SLEEP_MS)
        }
        assertTrue(condition(), failureMessage)
    }

    @Composable
    private fun SideBySideCrossFadeHost(
        modelUrl: String,
        fadeMillis: Int,
        kmpManager: GlideRequestManager,
        legacyReady: AtomicInteger,
        onKmpSuccess: (CoreDataSource) -> Unit,
    ) {
        CompositionLocalProvider(LocalDensity provides Density(GALLERY_DENSITY_ONE)) {
            Column {
                Box(modifier = Modifier.size(BOX_DP.dp).background(Color.Black)) {
                    LegacyGlideImage(
                        model = modelUrl,
                        contentDescription = "legacy crossfade",
                        loading = legacyPlaceholder(ColorDrawable(AndroidColor.RED)),
                        modifier = Modifier.matchParentSize().testTag(TAG_LEGACY),
                    ) { builder ->
                        builder.addListener(legacyOutcomeListener(successCount = legacyReady))
                    }
                }
                Box(modifier = Modifier.size(BOX_DP.dp).background(Color.Black)) {
                    KmpGlideImage(
                        model = modelUrl,
                        contentDescription = "kmp crossfade",
                        loading = kmpPlaceholder(Color.Red),
                        transition =
                            CrossFade(
                                durationMillis = fadeMillis,
                                animationSpec = tween(fadeMillis, easing = LinearEasing),
                            ),
                        modifier = Modifier.matchParentSize().testTag(TAG_KMP),
                        requestManager = kmpManager,
                        onSuccess = { onKmpSuccess(it.dataSource) },
                    )
                }
            }
        }
    }

    private fun warmBothMemoryCaches(
        url: String,
        kmpCore: com.bumptech.glide.core.GlideCore,
        kmpManager: GlideRequestManager,
    ) {
        var done = false
        val target =
            object : CustomTarget<Drawable>(BOX_DP, BOX_DP) {
                override fun onResourceReady(
                    resource: Drawable,
                    transition: Transition<in Drawable>?,
                ) {
                    done = true
                }

                override fun onLoadFailed(errorDrawable: Drawable?) {
                    done = true
                }

                override fun onLoadCleared(placeholder: Drawable?) = Unit
            }
        Glide.with(context)
            .asDrawable()
            .load(url)
            .optionalCenterInside()
            .override(BOX_DP, BOX_DP)
            .into(target)
        EquivalenceGlide.awaitCondition(failureMessage = "Legacy warmup timed out") { done }
        Glide.with(context).clear(target)
        EquivalenceGlide.drainMainLooper()

        runBlocking {
            val warmResult =
                kmpCore.execute(
                    kmpManager.load(url).centerInside().override(BOX_DP, BOX_DP).buildImageRequest()
                )
            assertIs<GlideResult.Success<PlatformImage>>(warmResult).release()
            EquivalenceGlide.awaitCondition(failureMessage = "KMP cache did not populate") {
                kmpCore.memoryCache.currentSize > 0L
            }
        }
    }

    private companion object {
        private const val BOX_DP = 32
        private const val LONG_FADE_MS = 500
        private const val REMOTE_FADE_MS = 2_000
        private const val REMOTE_FADE_HALF_MS = 1_000L
        private const val REMOTE_FADE_REMAINDER_MS = 1_500L
        private const val POLL_SLEEP_MS = 10L
        private const val NANOS_PER_MS = 1_000_000L
        private const val BLEND_MIN_CHANNEL = 20
        private const val NORM_CENTER = 0.5f
        private const val SHIFT_RED = 16
        private const val BYTE_MASK = 0xFF
        private const val PATH_IMAGE = "/crossfade.png"
        private const val TAG_LEGACY = "legacy_crossfade"
        private const val TAG_KMP = "kmp_crossfade"
    }
}
