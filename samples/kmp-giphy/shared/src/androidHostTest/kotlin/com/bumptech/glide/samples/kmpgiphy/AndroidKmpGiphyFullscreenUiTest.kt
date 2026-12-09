@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.samples.kmpgiphy

import android.content.Context
import android.graphics.drawable.Animatable
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.compose.AnimatedImagePainter
import com.bumptech.glide.compose.DisplayedImageKey
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.samples.kmpgiphy.data.AndroidGiphyPlatformContext
import com.bumptech.glide.samples.kmpgiphy.data.GiphyApi
import com.bumptech.glide.samples.kmpgiphy.data.GiphyPlatformContext
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Executes [KmpGiphyFullscreenUiTest] under Android Robolectric. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidKmpGiphyFullscreenUiTest : KmpGiphyFullscreenUiTest() {
    override fun createPlatformContext(): GiphyPlatformContext {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cacheId = cacheCounter.incrementAndGet()
        return AndroidGiphyPlatformContext(
            context = context,
            diskCacheDirectoryName = "kmp_giphy_android_fullscreen_test_$cacheId",
        )
    }

    @Test
    fun fullscreenDoesNotStartUnderlyingCoreGifDrawableOnLoadOrResume() = runComposeUiTest {
        mainClock.autoAdvance = false
        val context = createPlatformContext()
        val harness = createGiphyTestHarness(createContext = { context }, cleanupContext = {})
        val lifecycleDriver = GiphyLifecycleTestDriver()
        val item = firstValidGiphyItem(GiphyApi.defaultTrendingCatalog())
        var observedPainter: AnimatedImagePainter? = null
        try {
            setFullscreenContent(
                harness = harness,
                item = item,
                clearOnStopEnabled = false,
                lifecycleDriver = lifecycleDriver,
            ) {
                observedPainter = it
            }

            awaitManualClockReady {
                observedPainter?.isAnimationRunning == true &&
                    nodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS).isNotEmpty()
            }
            val displayedImage =
                nodesWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATED_IMAGE)
                    .single()
                    .config
                    .getOrNull(DisplayedImageKey)
                    ?.value
            val drawableImage = assertIs<AndroidPlatformImage.DrawableImage>(displayedImage)
            val animatable = assertIs<Animatable>(drawableImage.drawable)
            assertFalse(animatable.isRunning)

            lifecycleDriver.stop()
            awaitManualClockReady { observedPainter?.isAnimationRunning == false }
            assertFalse(animatable.isRunning)

            lifecycleDriver.start()
            awaitManualClockReady { observedPainter?.isAnimationRunning == true }
            mainClock.advanceTimeBy(RESUME_ADVANCE_MS)
            waitForIdle()
            assertTrue(assertNotNull(observedPainter).isAnimationRunning)
            assertFalse(animatable.isRunning)
        } finally {
            lifecycleDriver.tearDown()
            harness.shutdown()
        }
    }

    private companion object {
        private const val RESUME_ADVANCE_MS = 160L
        private val cacheCounter = AtomicInteger(0)
    }
}

/** Executes [KmpGiphyFullscreenFallbackUiTest] under Android Robolectric. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidKmpGiphyFullscreenFallbackUiTest : KmpGiphyFullscreenFallbackUiTest() {
    override fun createPlatformContext(): GiphyPlatformContext {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cacheId = cacheCounter.incrementAndGet()
        return AndroidGiphyPlatformContext(
            context = context,
            diskCacheDirectoryName = "kmp_giphy_android_fallback_test_$cacheId",
        )
    }

    private companion object {
        private val cacheCounter = AtomicInteger(0)
    }
}
